package local.jdbcmock;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import javax.sql.rowset.serial.SerialBlob;
import javax.sql.rowset.serial.SerialClob;

/** A forward-only, read-only ResultSet over rows returned by the mock server. */
final class MockResultSet extends Handler {

    private final Statement statement;
    final List<String> names;
    final int[] types;
    private final List<Object[]> rows;
    private int cursor = -1;
    private boolean wasNull;
    private boolean closed;
    private int fetchSize;

    private MockResultSet(Statement statement, List<String> names, int[] types, List<Object[]> rows) {
        super(false);
        this.statement = statement;
        this.names = names;
        this.types = types;
        this.rows = rows;
    }

    static ResultSet empty(Statement statement) {
        return Handler.proxy(ResultSet.class, new MockResultSet(statement, Collections.<String>emptyList(), new int[0], Collections.<Object[]>emptyList()));
    }

    /** Builds a ResultSet from a server answer: "columns" (names or {name,type}) and "rows" (arrays or objects). */
    @SuppressWarnings("unchecked")
    static ResultSet from(Statement statement, Map<String, Object> answer, int maxRows) throws SQLException {
        List<Object> cols = answer.get("columns") instanceof List ? (List<Object>) answer.get("columns") : new ArrayList<Object>();
        List<Object> rawRows = answer.get("rows") instanceof List ? (List<Object>) answer.get("rows") : new ArrayList<Object>();
        if (cols.isEmpty() && !rawRows.isEmpty() && rawRows.get(0) instanceof Map) {
            cols = new ArrayList<Object>(((Map<String, Object>) rawRows.get(0)).keySet());
        }
        List<String> names = new ArrayList<String>();
        int[] types = new int[cols.size()];
        boolean[] declared = new boolean[cols.size()];
        for (int i = 0; i < cols.size(); i++) {
            Object c = cols.get(i);
            if (c instanceof Map) {
                Map<String, Object> m = (Map<String, Object>) c;
                names.add(String.valueOf(m.get("name")));
                declared[i] = m.get("type") != null;
                types[i] = Values.typeCode(m.get("type") == null ? null : m.get("type").toString());
            } else {
                names.add(String.valueOf(c));
                types[i] = Types.VARCHAR;
            }
        }
        List<Object[]> rows = new ArrayList<Object[]>();
        for (Object r : rawRows) {
            Object[] row = new Object[names.size()];
            if (r instanceof List) {
                List<Object> l = (List<Object>) r;
                for (int i = 0; i < row.length && i < l.size(); i++) {
                    row[i] = l.get(i);
                }
            } else if (r instanceof Map) {
                Map<String, Object> m = (Map<String, Object>) r;
                for (Map.Entry<String, Object> e : m.entrySet()) {
                    int idx = indexOf(names, e.getKey());
                    if (idx >= 0) {
                        row[idx] = e.getValue();
                    }
                }
            } else {
                throw new SQLException("JDBC mock: a row must be a JSON array or object: " + r);
            }
            rows.add(row);
            if (maxRows > 0 && rows.size() >= maxRows) {
                break;
            }
        }
        // columns without a declared type: infer from the first non-null value
        for (int i = 0; i < types.length; i++) {
            if (!declared[i]) {
                for (Object[] row : rows) {
                    if (row[i] != null) {
                        types[i] = Values.inferType(row[i]);
                        break;
                    }
                }
            }
        }
        return Handler.proxy(ResultSet.class, new MockResultSet(statement, names, types, rows));
    }

    private static int indexOf(List<String> names, String name) {
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).equalsIgnoreCase(name)) {
                return i;
            }
        }
        return -1;
    }

    @Override
    protected String describe() {
        return "MockResultSet" + names + " (" + rows.size() + " rows)";
    }

    @Override
    protected Object handle(Object proxy, Method m, String n, Object[] a) throws Exception {
        if (n.equals("close")) { closed = true; return null; }
        if (n.equals("isClosed")) return closed;
        if (n.equals("getMetaData")) return Handler.proxy(ResultSetMetaData.class, new MetaData(names, types));
        if (n.equals("getStatement")) return statement;
        if (n.equals("getWarnings")) return null;
        if (n.equals("clearWarnings")) return null;
        if (n.equals("getType")) return ResultSet.TYPE_FORWARD_ONLY;
        if (n.equals("getConcurrency")) return ResultSet.CONCUR_READ_ONLY;
        if (n.equals("getHoldability")) return ResultSet.HOLD_CURSORS_OVER_COMMIT;
        if (n.equals("getFetchDirection")) return ResultSet.FETCH_FORWARD;
        if (n.equals("setFetchDirection")) return null;
        if (n.equals("getFetchSize")) return fetchSize;
        if (n.equals("setFetchSize")) { fetchSize = (Integer) a[0]; return null; }
        if (n.equals("wasNull")) return wasNull;
        if (n.equals("findColumn")) return column(a[0]);
        if (n.equals("getRow")) return cursor >= 0 && cursor < rows.size() ? cursor + 1 : 0;
        if (n.equals("isBeforeFirst")) return cursor < 0 && !rows.isEmpty();
        if (n.equals("isAfterLast")) return cursor >= rows.size() && !rows.isEmpty();
        if (n.equals("isFirst")) return cursor == 0 && !rows.isEmpty();
        if (n.equals("isLast")) return cursor == rows.size() - 1 && !rows.isEmpty();
        if (n.equals("next")) {
            checkOpen();
            if (cursor < rows.size()) {
                cursor++;
            }
            return cursor < rows.size();
        }
        if (n.startsWith("get") && a.length >= 1 && (a[0] instanceof Integer || a[0] instanceof String)) {
            checkOpen();
            if (cursor < 0 || cursor >= rows.size()) {
                throw new SQLException("No current row (call next() first)", "24000");
            }
            int col = column(a[0]);
            Object v = rows.get(cursor)[col - 1];
            wasNull = v == null;
            return get(n, m, v, types[col - 1], a);
        }
        return fallback(m);
    }

    /** Shared by ResultSet and CallableStatement getters: getString, getInt, getObject(.., Class), ... */
    static Object get(String n, Method m, Object v, int type, Object[] a) throws SQLException {
        Class<?> r = m.getReturnType();
        if (n.equals("getObject")) {
            if (a.length == 2 && a[1] instanceof Class) return Values.to(v, (Class<?>) a[1]);
            return Values.forType(v, type);
        }
        if (v == null) return r.isPrimitive() ? Handler.defaultValue(r) : null;
        if (n.equals("getString") || n.equals("getNString")) return Values.toStr(v);
        if (n.equals("getInt")) return Values.toBigDecimal(v).intValue();
        if (n.equals("getLong")) return Values.toBigDecimal(v).longValue();
        if (n.equals("getShort")) return Values.toBigDecimal(v).shortValue();
        if (n.equals("getByte")) return Values.toBigDecimal(v).byteValue();
        if (n.equals("getDouble")) return Values.toBigDecimal(v).doubleValue();
        if (n.equals("getFloat")) return Values.toBigDecimal(v).floatValue();
        if (n.equals("getBoolean")) return Values.toBoolean(v);
        if (n.equals("getBigDecimal")) {
            BigDecimal d = Values.toBigDecimal(v);
            return a.length == 2 && a[1] instanceof Integer ? d.setScale((Integer) a[1], RoundingMode.HALF_UP) : d;
        }
        if (n.equals("getDate")) return Values.toDate(v);
        if (n.equals("getTime")) return Values.toTime(v);
        if (n.equals("getTimestamp")) return Values.toTimestamp(v);
        if (n.equals("getBytes")) return Values.toBytes(v);
        if (n.equals("getClob") || n.equals("getNClob")) return new SerialClob(Values.toStr(v).toCharArray());
        if (n.equals("getBlob")) return new SerialBlob(Values.toBytes(v));
        if (n.equals("getCharacterStream") || n.equals("getNCharacterStream")) return new StringReader(Values.toStr(v));
        if (n.equals("getAsciiStream")) return new ByteArrayInputStream(Values.toStr(v).getBytes(StandardCharsets.US_ASCII));
        if (n.equals("getBinaryStream")) return new ByteArrayInputStream(Values.toBytes(v));
        throw new java.sql.SQLFeatureNotSupportedException("JDBC mock driver does not support " + n);
    }

    private int column(Object c) throws SQLException {
        if (c instanceof Integer) {
            int i = (Integer) c;
            if (i < 1 || i > names.size()) {
                throw new SQLException("Column index " + i + " out of range 1.." + names.size(), "07009");
            }
            return i;
        }
        int i = indexOf(names, (String) c);
        if (i < 0) {
            throw new SQLException("Unknown column '" + c + "', columns are " + names, "42S22");
        }
        return i + 1;
    }

    private void checkOpen() throws SQLException {
        if (closed) {
            throw new SQLException("ResultSet is closed");
        }
    }

    /** ResultSetMetaData for the columns. */
    static final class MetaData extends Handler {
        private final List<String> names;
        private final int[] types;

        MetaData(List<String> names, int[] types) {
            super(true);
            this.names = names;
            this.types = types;
        }

        @Override
        protected String describe() {
            return "MockResultSetMetaData" + names;
        }

        @Override
        protected Object handle(Object proxy, Method m, String n, Object[] a) throws Exception {
            if (n.equals("getColumnCount")) return names.size();
            if (a.length == 1 && a[0] instanceof Integer) {
                int i = (Integer) a[0] - 1;
                if (i < 0 || i >= names.size()) throw new SQLException("Column index out of range: " + a[0], "07009");
                int t = types[i];
                if (n.equals("getColumnName") || n.equals("getColumnLabel")) return names.get(i);
                if (n.equals("getColumnType")) return t;
                if (n.equals("getColumnTypeName")) return Values.typeName(t);
                if (n.equals("getColumnClassName")) return Values.className(t);
                if (n.equals("isNullable")) return ResultSetMetaData.columnNullableUnknown;
                if (n.equals("getPrecision")) return precision(t);
                if (n.equals("getScale")) return t == Types.DECIMAL || t == Types.NUMERIC ? 10 : 0;
                if (n.equals("getColumnDisplaySize")) return precision(t);
                if (n.equals("isSigned")) return t == Types.INTEGER || t == Types.BIGINT || t == Types.SMALLINT || t == Types.TINYINT
                        || t == Types.DECIMAL || t == Types.NUMERIC || t == Types.DOUBLE || t == Types.REAL;
                if (n.equals("isReadOnly")) return true;
                if (n.equals("isSearchable")) return true;
                if (n.equals("getSchemaName") || n.equals("getTableName") || n.equals("getCatalogName")) return "";
            }
            return fallback(m);
        }

        private static int precision(int t) {
            switch (t) {
                case Types.INTEGER: return 10;
                case Types.BIGINT: return 19;
                case Types.SMALLINT: return 5;
                case Types.TINYINT: return 3;
                case Types.DECIMAL: case Types.NUMERIC: return 38;
                case Types.DOUBLE: return 15;
                case Types.REAL: return 7;
                case Types.DATE: return 10;
                case Types.TIME: return 8;
                case Types.TIMESTAMP: return 29;
                case Types.BOOLEAN: case Types.BIT: return 1;
                default: return 4000;
            }
        }
    }
}
