package local.mocks;

import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.camel.Exchange;
import org.apache.camel.Message;
import org.apache.camel.util.json.JsonArray;
import org.apache.camel.util.json.JsonObject;
import org.apache.camel.util.json.Jsoner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bean "jdbcMock": answers requests from the mock JDBC driver (jdbc:mock:http://...).
 *
 * Request body (JSON, sent by the driver): {"sql": "...", "params": [...], "kind": "query|update|execute|call"}
 * Kind "ping" is the driver's connection check: answered with {"ok":true}, without matching.
 *
 * Mock definitions: every *.json file in MockDir (relative to mocks.dir, default "jdbc") holds one
 * definition or an array of them:
 *   {
 *     "sql":      "SELECT ID, NAME FROM CUSTOMER WHERE ID = ?",   exact match, ignoring case/whitespace
 *     "sqlRegex": "SELECT .* FROM CUSTOMER .*",                  or: Java regex (case-insensitive)
 *     "params":   [42],                                         optional; "*" matches any value
 *     "columns":  [{"name": "ID", "type": "INTEGER"}, "NAME"],  type defaults to VARCHAR
 *     "rows":     [[42, "John"]]  or  [{"ID": 42, "NAME": "John"}],
 *     "csv":      "customers.csv",                              or rows (and columns) from a CSV file
 *     "updateCount": 1,                                          for INSERT/UPDATE/DELETE
 *     "outParams": {"2": "OK"},                                  OUT parameters of a procedure call
 *     "error": {"message": "...", "sqlState": "23000", "errorCode": 1}   makes the driver throw
 *     "delayMs":  30000                                          wait before answering (a slow database:
 *   }                                                            longer than the query timeout, BW times out)
 * Definitions with "params" are tried before those without; otherwise files are tried in name order.
 * No match: an error naming the SQL and parameters is returned (the driver throws SQLException).
 */
public class JdbcMockResponder {

    private static final Logger LOG = LoggerFactory.getLogger(JdbcMockResponder.class);
    private final MockSettings settings;

    public JdbcMockResponder(MockSettings settings) {
        this.settings = settings;
    }

    public void respond(Exchange exchange) throws Exception {
        Message in = exchange.getMessage();
        String dirHeader = in.getHeader("MockDir", String.class);
        Path dir = MockSettings.resolve(settings.mocksDir, dirHeader != null ? dirHeader : "jdbc");

        JsonObject request = (JsonObject) Jsoner.deserialize(in.getBody(String.class));
        if ("ping".equals(request.get("kind"))) {
            // connection check by the driver (getConnection, isValid): no SQL to match
            in.setBody("{\"ok\":true}");
            if (in.getHeader(Exchange.HTTP_METHOD) != null) {
                MockFiles.clearRequestHeaders(in);
                in.setHeader(Exchange.HTTP_RESPONSE_CODE, 200);
            }
            in.setHeader(Exchange.CONTENT_TYPE, "application/json; charset=UTF-8");
            return;
        }
        String sql = String.valueOf(request.get("sql"));
        @SuppressWarnings("unchecked")
        List<Object> params = request.get("params") instanceof List ? (List<Object>) request.get("params") : new ArrayList<>();

        JsonObject response;
        Match match = find(dir, sql, params);
        if (match == null) {
            String msg = "No JDBC mock for SQL [" + normalize(sql) + "] with parameters " + Jsoner.serialize(params) + " in " + dir;
            LOG.warn(msg);
            JsonObject err = new JsonObject();
            err.put("message", msg);
            err.put("sqlState", "HY000");
            response = new JsonObject();
            response.put("error", err);
            in.setHeader("MockFound", false);
        } else {
            response = toResponse(match.definition, match.file.getParent());
            in.setHeader("MockFound", true);
            in.setHeader("MockFile", settings.mocksDir.toAbsolutePath().relativize(match.file.toAbsolutePath()).toString());
            delay(match, sql);
        }
        in.setBody(response.toJson());
        if (in.getHeader(Exchange.HTTP_METHOD) != null) {
            MockFiles.clearRequestHeaders(in);
            in.setHeader(Exchange.HTTP_RESPONSE_CODE, 200);
        }
        in.setHeader(Exchange.CONTENT_TYPE, "application/json; charset=UTF-8");
    }

    /** Waits the definition's delayMs, as a slow database would. */
    private static void delay(Match match, String sql) throws InterruptedException {
        Object value = match.definition.get("delayMs");
        if (value == null) {
            return;
        }
        long ms;
        try {
            ms = Long.parseLong(value.toString().trim());
        } catch (NumberFormatException e) {
            LOG.warn("Ignoring delayMs '{}' in {}: not a number of milliseconds", value, match.file.getFileName());
            return;
        }
        if (ms > 0) {
            LOG.info("JDBC mock {}: answering [{}] after {} ms", match.file.getFileName(), normalize(sql), ms);
            Thread.sleep(ms);
        }
    }

    private static final class Match {
        final Path file;
        final JsonObject definition;

        Match(Path file, JsonObject definition) {
            this.file = file;
            this.definition = definition;
        }
    }

    private static Match find(Path dir, String sql, List<Object> params) throws Exception {
        if (!Files.isDirectory(dir)) {
            return null;
        }
        List<Match> withParams = new ArrayList<>(), withoutParams = new ArrayList<>();
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".json")).sorted().collect(Collectors.toList());
        }
        for (Path f : files) {
            Object parsed;
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                parsed = Jsoner.deserialize(r);
            } catch (Exception e) {
                LOG.warn("Skipping invalid JDBC mock file {}: {}", f, e.getMessage());
                continue;
            }
            List<Object> defs = parsed instanceof JsonArray ? (JsonArray) parsed : List.of(parsed);
            for (Object d : defs) {
                if (d instanceof JsonObject def) {
                    (def.containsKey("params") ? withParams : withoutParams).add(new Match(f, def));
                }
            }
        }
        String normalized = normalize(sql);
        for (List<Match> group : List.of(withParams, withoutParams)) {
            for (Match m : group) {
                if (sqlMatches(m.definition, normalized) && paramsMatch(m.definition.get("params"), params)) {
                    return m;
                }
            }
        }
        return null;
    }

    private static String normalize(String sql) {
        String s = sql.trim().replaceAll("\\s+", " ");
        while (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s.replaceAll(" ?([(),=<>]) ?", "$1");
    }

    private static boolean sqlMatches(JsonObject def, String normalizedSql) {
        Object exact = def.get("sql");
        if (exact != null) {
            return normalize(exact.toString()).equalsIgnoreCase(normalizedSql);
        }
        Object regex = def.get("sqlRegex");
        if (regex != null) {
            return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(normalizedSql).matches();
        }
        return false;
    }

    private static boolean paramsMatch(Object expected, List<Object> actual) {
        if (expected == null) {
            return true;
        }
        if (!(expected instanceof List<?> exp) || exp.size() != actual.size()) {
            return false;
        }
        for (int i = 0; i < exp.size(); i++) {
            Object e = exp.get(i), a = actual.get(i);
            if ("*".equals(e)) {
                continue;
            }
            if (e == null || a == null) {
                if (e != a) {
                    return false;
                }
                continue;
            }
            if (!valueEquals(e, a)) {
                return false;
            }
        }
        return true;
    }

    private static boolean valueEquals(Object e, Object a) {
        String es = e.toString(), as = a.toString();
        if (es.equals(as)) {
            return true;
        }
        try {
            return new BigDecimal(es).compareTo(new BigDecimal(as)) == 0;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    /** The definition without its matching fields; "csv" is expanded into columns and rows. */
    private static JsonObject toResponse(JsonObject def, Path dir) throws IOException {
        JsonObject r = new JsonObject();
        for (Map.Entry<String, Object> e : def.entrySet()) {
            String k = e.getKey();
            if (!k.equals("sql") && !k.equals("sqlRegex") && !k.equals("params") && !k.equals("csv") && !k.equals("description")
                    && !k.equals("delayMs")) {
                r.put(k, e.getValue());
            }
        }
        Object csv = def.get("csv");
        if (csv != null) {
            List<List<String>> lines = Csv.parse(new String(Files.readAllBytes(dir.resolve(csv.toString())), StandardCharsets.UTF_8));
            if (!lines.isEmpty()) {
                if (!r.containsKey("columns")) {
                    r.put("columns", new JsonArray(lines.get(0)));
                }
                JsonArray rows = new JsonArray();
                for (List<String> line : lines.subList(1, lines.size())) {
                    JsonArray row = new JsonArray();
                    for (String v : line) {
                        row.add(v.isEmpty() ? null : v);
                    }
                    rows.add(row);
                }
                r.put("rows", rows);
            }
        }
        return r;
    }

    /** Minimal RFC 4180 CSV reader: comma separated, double-quoted fields with "" escapes. */
    private static final class Csv {
        static List<List<String>> parse(String text) {
            List<List<String>> out = new ArrayList<>();
            List<String> row = new ArrayList<>();
            StringBuilder f = new StringBuilder();
            boolean quoted = false, any = false;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (quoted) {
                    if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        f.append('"');
                        i++;
                    } else if (c == '"') {
                        quoted = false;
                    } else {
                        f.append(c);
                    }
                } else if (c == '"') {
                    quoted = true;
                    any = true;
                } else if (c == ',') {
                    row.add(f.toString());
                    f.setLength(0);
                    any = true;
                } else if (c == '\n' || c == '\r') {
                    if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                        i++;
                    }
                    if (any || f.length() > 0) {
                        row.add(f.toString());
                        out.add(row);
                    }
                    row = new ArrayList<>();
                    f.setLength(0);
                    any = false;
                } else {
                    f.append(c);
                    any = true;
                }
            }
            if (any || f.length() > 0) {
                row.add(f.toString());
                out.add(row);
            }
            return out;
        }
    }
}
