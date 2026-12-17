package local.jdbcmock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Sends one statement to the mock server and returns its JSON answer (throws SQLException for "error"). */
final class MockServerClient {

    private final URL url;
    private final int connectTimeoutMs;

    MockServerClient(String httpUrl, int connectTimeoutMs) throws SQLException {
        try {
            this.url = new URL(httpUrl);
        } catch (IOException e) {
            throw new SQLException("Invalid mock server URL: " + httpUrl, "08001", e);
        }
        this.connectTimeoutMs = connectTimeoutMs;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> call(String kind, String sql, List<Object> params, int queryTimeoutSeconds) throws SQLException {
        Map<String, Object> request = new LinkedHashMap<String, Object>();
        request.put("kind", kind);
        request.put("sql", sql);
        request.put("params", params);
        byte[] payload = Json.write(request).getBytes(StandardCharsets.UTF_8);

        String text;
        int status;
        int readTimeoutMs = queryTimeoutSeconds > 0 ? queryTimeoutSeconds * 1000 : 60000;
        boolean sent = false;
        try {
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(connectTimeoutMs);
            c.setReadTimeout(readTimeoutMs);
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            c.setRequestProperty("Accept", "application/json");
            OutputStream out = c.getOutputStream();
            try {
                out.write(payload);
            } finally {
                out.close();
            }
            sent = true;
            status = c.getResponseCode();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            text = in == null ? "" : read(in);
        } catch (SocketTimeoutException e) {
            if (!sent) {
                throw new SQLException("Cannot reach JDBC mock server " + url + ": " + e, "08001", e);
            }
            // no answer within the query timeout (a mock with delayMs): what a real driver reports
            throw new SQLTimeoutException("Query timed out after " + readTimeoutMs / 1000 + " s: JDBC mock server "
                    + url + " did not answer" + (queryTimeoutSeconds > 0 ? "" : " (no query timeout set: 60 s default)"),
                    "HYT00", e);
        } catch (IOException e) {
            throw new SQLException("Cannot reach JDBC mock server " + url + ": " + e, "08001", e);
        }
        if (status != 200) {
            throw new SQLException("JDBC mock server " + url + " answered HTTP " + status + ": " + text, "08001");
        }
        Object parsed;
        try {
            parsed = Json.parse(text);
        } catch (IllegalArgumentException e) {
            throw new SQLException(e.getMessage() + ": " + text, "08001", e);
        }
        if (!(parsed instanceof Map)) {
            throw new SQLException("JDBC mock server answered with something other than a JSON object: " + text, "08001");
        }
        Map<String, Object> response = (Map<String, Object>) parsed;
        Object error = response.get("error");
        if (error != null) {
            if (error instanceof Map) {
                Map<String, Object> e = (Map<String, Object>) error;
                Object code = e.get("errorCode");
                throw new SQLException(String.valueOf(e.get("message")),
                        e.get("sqlState") != null ? e.get("sqlState").toString() : "HY000",
                        code instanceof Number ? ((Number) code).intValue() : 0);
            }
            throw new SQLException(error.toString(), "HY000");
        }
        return response;
    }

    /** Request header marking a connection check: the server answers it without SQL matching, and it is not recorded. */
    static final String PING_HEADER = "X-Jdbc-Mock-Ping";

    /**
     * Checks that the mock server answers at the URL: Equinox is running and the jdbc-mock route is deployed.
     * Any HTTP 200 JSON answer counts (an older server answers the check with a "no mock" error, which is fine).
     */
    void ping(int timeoutMs) throws SQLException {
        byte[] payload = "{\"kind\":\"ping\",\"sql\":\"\",\"params\":[]}".getBytes(StandardCharsets.UTF_8);
        int status;
        String text;
        try {
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(timeoutMs);
            c.setReadTimeout(timeoutMs);
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty(PING_HEADER, "true");
            OutputStream out = c.getOutputStream();
            try {
                out.write(payload);
            } finally {
                out.close();
            }
            status = c.getResponseCode();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            text = in == null ? "" : read(in);
        } catch (IOException e) {
            throw new SQLException("Cannot reach JDBC mock server " + url + " (is Equinox running?): " + e, "08001", e);
        }
        if (status != 200) {
            throw new SQLException("JDBC mock server " + url + " answered HTTP " + status
                    + " (is the jdbc-mock route deployed, and is the URL path right?): " + text.trim(), "08001");
        }
        if (!text.trim().startsWith("{")) {
            throw new SQLException("Not a JDBC mock server at " + url + ": " + text, "08001");
        }
    }

    private static String read(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                b.write(buf, 0, n);
            }
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    @Override
    public String toString() {
        return url.toString();
    }
}
