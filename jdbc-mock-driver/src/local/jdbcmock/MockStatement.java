package local.jdbcmock;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.ParameterMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Statement, PreparedStatement and CallableStatement: every execution is sent to the mock server
 * as {"kind", "sql", "params"} and the answer becomes a ResultSet, an update count or OUT values.
 */
final class MockStatement extends Handler {

    private final Connection connection;
    private final MockServerClient client;
    private final String sql;          // null for a plain Statement
    private final boolean callable;
    private final Map<Integer, Object> params = new TreeMap<Integer, Object>();
    private final Map<Integer, Integer> outTypes = new TreeMap<Integer, Integer>();
    private final List<Object> batch = new ArrayList<Object>();
    private Map<String, Object> outValues = new HashMap<String, Object>();
    private ResultSet resultSet;
    private ResultSet generatedKeys;
    private int updateCount = -1;
    private boolean wasNull;
    private boolean closed;
    private int queryTimeout;
    private int maxRows;
    private int fetchSize;
    private int maxFieldSize;

    MockStatement(Connection connection, MockServerClient client, String sql, boolean callable) {
        super(false);
        this.connection = connection;
        this.client = client;
        this.sql = sql;
        this.callable = callable;
    }

    @Override
    protected String describe() {
        return (callable ? "MockCallableStatement" : sql != null ? "MockPreparedStatement" : "MockStatement")
                + (sql != null ? "[" + sql + "]" : "");
    }

    @Override
    protected Object handle(Object proxy, Method m, String n, Object[] a) throws Exception {
        Statement self = (Statement) proxy;
        if (n.equals("close")) { closeResults(); closed = true; return null; }
        if (n.equals("isClosed")) return closed;
        if (n.equals("getConnection")) return connection;
        if (n.equals("getWarnings") || n.equals("clearWarnings") || n.equals("cancel")) return null;
        if (n.equals("setQueryTimeout")) { queryTimeout = (Integer) a[0]; return null; }
        if (n.equals("getQueryTimeout")) return queryTimeout;
        if (n.equals("setMaxRows")) { maxRows = (Integer) a[0]; return null; }
        if (n.equals("getMaxRows")) return maxRows;
        if (n.equals("setLargeMaxRows")) { maxRows = (int) Math.min(Integer.MAX_VALUE, (Long) a[0]); return null; }
        if (n.equals("getLargeMaxRows")) return (long) maxRows;
        if (n.equals("setFetchSize")) { fetchSize = (Integer) a[0]; return null; }
        if (n.equals("getFetchSize")) return fetchSize;
        if (n.equals("setMaxFieldSize")) { maxFieldSize = (Integer) a[0]; return null; }
        if (n.equals("getMaxFieldSize")) return maxFieldSize;
        if (n.equals("getFetchDirection")) return ResultSet.FETCH_FORWARD;
        if (n.equals("getResultSetType")) return ResultSet.TYPE_FORWARD_ONLY;
        if (n.equals("getResultSetConcurrency")) return ResultSet.CONCUR_READ_ONLY;
        if (n.equals("getResultSetHoldability")) return ResultSet.HOLD_CURSORS_OVER_COMMIT;
        if (n.equals("isPoolable") || n.equals("isCloseOnCompletion")) return false;

        // ---- execution
        if (n.equals("executeQuery")) {
            Map<String, Object> answer = run("query", self, a);
            resultSet = MockResultSet.from(self, answer, maxRows);
            return resultSet;
        }
        if (n.equals("executeUpdate") || n.equals("executeLargeUpdate")) {
            Map<String, Object> answer = run("update", self, a);
            updateCount = intValue(answer.get("updateCount"), 0);
            return n.equals("executeLargeUpdate") ? (Object) (long) updateCount : (Object) updateCount;
        }
        if (n.equals("execute")) {
            Map<String, Object> answer = run(callable ? "call" : "execute", self, a);
            if (answer.get("columns") != null || answer.get("rows") != null) {
                resultSet = MockResultSet.from(self, answer, maxRows);
                updateCount = -1;
                return true;
            }
            updateCount = intValue(answer.get("updateCount"), callable ? -1 : 0);
            return false;
        }
        if (n.equals("addBatch")) {
            batch.add(a.length == 1 ? a[0] : new TreeMap<Integer, Object>(params));
            return null;
        }
        if (n.equals("clearBatch")) { batch.clear(); return null; }
        if (n.equals("executeBatch") || n.equals("executeLargeBatch")) {
            List<Object> items = new ArrayList<Object>(batch);
            batch.clear();
            int[] counts = new int[items.size()];
            for (int i = 0; i < items.size(); i++) {
                Object item = items.get(i);
                Map<String, Object> answer = item instanceof String
                        ? client.call("update", (String) item, new ArrayList<Object>(), queryTimeout)
                        : client.call("update", sql, paramList(asParams(item)), queryTimeout);
                counts[i] = intValue(answer.get("updateCount"), 0);
            }
            if (n.equals("executeLargeBatch")) {
                long[] l = new long[counts.length];
                for (int i = 0; i < counts.length; i++) l[i] = counts[i];
                return l;
            }
            return counts;
        }
        if (n.equals("getResultSet")) return resultSet;
        if (n.equals("getUpdateCount")) return updateCount;
        if (n.equals("getLargeUpdateCount")) return (long) updateCount;
        if (n.equals("getMoreResults")) { closeResults(); resultSet = null; updateCount = -1; return false; }
        if (n.equals("getGeneratedKeys")) return generatedKeys != null ? generatedKeys : MockResultSet.empty(self);
        if (n.equals("getMetaData")) return resultSet != null ? resultSet.getMetaData() : null;
        if (n.equals("getParameterMetaData")) return Handler.proxy(ParameterMetaData.class, new ParamMeta(countPlaceholders(sql)));

        // ---- parameters
        if (n.equals("clearParameters")) { params.clear(); return null; }
        if (n.equals("setNull") && a[0] instanceof Integer) { params.put((Integer) a[0], null); return null; }
        if (n.startsWith("set") && a.length >= 2 && a[0] instanceof Integer && sql != null) {
            params.put((Integer) a[0], Values.toJson(a[1]));
            return null;
        }
        if (n.startsWith("set") && a.length >= 2 && a[0] instanceof String && callable) {
            throw new java.sql.SQLFeatureNotSupportedException("JDBC mock driver: use parameter indexes, not names (" + n + "(\"" + a[0] + "\"))");
        }
        if (n.equals("registerOutParameter") && a[0] instanceof Integer) {
            outTypes.put((Integer) a[0], (Integer) a[1]);
            return null;
        }
        // ---- CallableStatement OUT values: getXxx(index) / getXxx(name)
        if (callable && n.equals("wasNull")) return wasNull;
        if (callable && n.startsWith("get") && a.length >= 1 && (a[0] instanceof Integer || a[0] instanceof String)) {
            String key = a[0].toString();
            if (!outValues.containsKey(key)) {
                throw new SQLException("JDBC mock: no value for OUT parameter " + key + " (add it to \"outParams\" in the mock)", "07009");
            }
            Object v = outValues.get(key);
            wasNull = v == null;
            Integer t = a[0] instanceof Integer ? outTypes.get(a[0]) : null;
            return MockResultSet.get(n, m, v, t != null ? t : (v == null ? Types.VARCHAR : Values.inferType(v)), a);
        }
        if (n.equals("setPoolable") || n.equals("closeOnCompletion") || n.equals("setEscapeProcessing")
                || n.equals("setCursorName") || n.equals("setFetchDirection")) {
            return null;
        }
        return fallback(m);
    }

    @SuppressWarnings("unchecked")
    private static Map<Integer, Object> asParams(Object o) {
        return (Map<Integer, Object>) o;
    }

    /** Runs the statement; a[0] is the SQL for plain Statement methods. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> run(String kind, Statement self, Object[] a) throws SQLException {
        if (closed) {
            throw new SQLException("Statement is closed");
        }
        closeResults();
        resultSet = null;
        updateCount = -1;
        generatedKeys = null;
        outValues = new HashMap<String, Object>();
        String text = a.length >= 1 && a[0] instanceof String ? (String) a[0] : sql;
        if (text == null) {
            throw new SQLException("No SQL given");
        }
        List<Object> p = a.length >= 1 && a[0] instanceof String ? new ArrayList<Object>() : paramList(params);
        Map<String, Object> answer = client.call(kind, text, p, queryTimeout);
        if (answer.get("outParams") instanceof Map) {
            outValues = new HashMap<String, Object>((Map<String, Object>) answer.get("outParams"));
        }
        if (answer.get("generatedKeys") instanceof Map) {
            generatedKeys = MockResultSet.from(self, (Map<String, Object>) answer.get("generatedKeys"), 0);
        }
        return answer;
    }

    /** Parameters 1..n as a list; OUT-only positions are null. */
    private List<Object> paramList(Map<Integer, Object> values) {
        int max = 0;
        for (Integer i : values.keySet()) max = Math.max(max, i);
        for (Integer i : outTypes.keySet()) max = Math.max(max, i);
        List<Object> l = new ArrayList<Object>();
        for (int i = 1; i <= max; i++) {
            l.add(values.get(i));
        }
        return l;
    }

    private void closeResults() throws SQLException {
        if (resultSet != null) {
            resultSet.close();
        }
    }

    private static int intValue(Object v, int def) {
        return v instanceof Number ? ((Number) v).intValue() : v != null ? Integer.parseInt(v.toString().trim()) : def;
    }

    /** Number of ? placeholders outside quotes and comments. */
    static int countPlaceholders(String sql) {
        if (sql == null) return 0;
        int count = 0;
        char quote = 0;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '?') {
                count++;
            }
        }
        return count;
    }

    /** ParameterMetaData: only the count is known. */
    static final class ParamMeta extends Handler {
        private final int count;

        ParamMeta(int count) {
            super(true);
            this.count = count;
        }

        @Override
        protected String describe() {
            return "MockParameterMetaData(" + count + ")";
        }

        @Override
        protected Object handle(Object proxy, Method m, String n, Object[] a) throws Exception {
            if (n.equals("getParameterCount")) return count;
            if (n.equals("getParameterMode")) return ParameterMetaData.parameterModeIn;
            if (n.equals("getParameterType")) return Types.VARCHAR;
            if (n.equals("getParameterTypeName")) return "VARCHAR";
            if (n.equals("getParameterClassName")) return String.class.getName();
            if (n.equals("isNullable")) return ParameterMetaData.parameterNullableUnknown;
            return fallback(m);
        }
    }
}
