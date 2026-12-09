package local.jdbcmock;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Date;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Locale;

import javax.sql.rowset.serial.SerialBlob;
import javax.sql.rowset.serial.SerialClob;

/** Conversions between JSON values (String, BigDecimal, Boolean, null) and JDBC types. */
final class Values {

    private Values() {
    }

    static int typeCode(String typeName) {
        if (typeName == null) return Types.VARCHAR;
        String t = typeName.trim().toUpperCase(Locale.ROOT);
        int p = t.indexOf('(');
        if (p > 0) t = t.substring(0, p).trim();
        if (t.equals("INTEGER") || t.equals("INT")) return Types.INTEGER;
        if (t.equals("SMALLINT")) return Types.SMALLINT;
        if (t.equals("TINYINT")) return Types.TINYINT;
        if (t.equals("BIGINT") || t.equals("LONG")) return Types.BIGINT;
        if (t.equals("DECIMAL")) return Types.DECIMAL;
        if (t.equals("NUMERIC") || t.equals("NUMBER")) return Types.NUMERIC;
        if (t.equals("DOUBLE") || t.equals("FLOAT")) return Types.DOUBLE;
        if (t.equals("REAL")) return Types.REAL;
        if (t.equals("CHAR") || t.equals("NCHAR")) return Types.CHAR;
        if (t.equals("CLOB") || t.equals("NCLOB") || t.equals("TEXT") || t.equals("LONGVARCHAR")) return Types.CLOB;
        if (t.equals("DATE")) return Types.DATE;
        if (t.equals("TIME")) return Types.TIME;
        if (t.equals("TIMESTAMP") || t.equals("DATETIME")) return Types.TIMESTAMP;
        if (t.equals("BOOLEAN") || t.equals("BOOL")) return Types.BOOLEAN;
        if (t.equals("BIT")) return Types.BIT;
        if (t.equals("BLOB")) return Types.BLOB;
        if (t.equals("BINARY") || t.equals("VARBINARY") || t.equals("RAW") || t.equals("LONGVARBINARY")) return Types.VARBINARY;
        return Types.VARCHAR;
    }

    static String typeName(int code) {
        switch (code) {
            case Types.INTEGER: return "INTEGER";
            case Types.SMALLINT: return "SMALLINT";
            case Types.TINYINT: return "TINYINT";
            case Types.BIGINT: return "BIGINT";
            case Types.DECIMAL: return "DECIMAL";
            case Types.NUMERIC: return "NUMERIC";
            case Types.DOUBLE: return "DOUBLE";
            case Types.REAL: return "REAL";
            case Types.CHAR: return "CHAR";
            case Types.CLOB: return "CLOB";
            case Types.DATE: return "DATE";
            case Types.TIME: return "TIME";
            case Types.TIMESTAMP: return "TIMESTAMP";
            case Types.BOOLEAN: return "BOOLEAN";
            case Types.BIT: return "BIT";
            case Types.BLOB: return "BLOB";
            case Types.VARBINARY: return "VARBINARY";
            default: return "VARCHAR";
        }
    }

    static String className(int code) {
        switch (code) {
            case Types.INTEGER: case Types.SMALLINT: case Types.TINYINT: return Integer.class.getName();
            case Types.BIGINT: return Long.class.getName();
            case Types.DECIMAL: case Types.NUMERIC: return BigDecimal.class.getName();
            case Types.DOUBLE: return Double.class.getName();
            case Types.REAL: return Float.class.getName();
            case Types.DATE: return Date.class.getName();
            case Types.TIME: return Time.class.getName();
            case Types.TIMESTAMP: return Timestamp.class.getName();
            case Types.BOOLEAN: case Types.BIT: return Boolean.class.getName();
            case Types.BLOB: return Blob.class.getName();
            case Types.CLOB: return Clob.class.getName();
            case Types.VARBINARY: return "[B";
            default: return String.class.getName();
        }
    }

    /** Type of a column without declared type, from a sample value. */
    static int inferType(Object v) {
        if (v instanceof BigDecimal) return Types.NUMERIC;
        if (v instanceof Boolean) return Types.BOOLEAN;
        return Types.VARCHAR;
    }

    /** Value as returned by getObject() for a column of the given type. */
    static Object forType(Object v, int type) throws SQLException {
        if (v == null) return null;
        switch (type) {
            case Types.INTEGER: case Types.SMALLINT: case Types.TINYINT: return toBigDecimal(v).intValue();
            case Types.BIGINT: return toBigDecimal(v).longValue();
            case Types.DECIMAL: case Types.NUMERIC: return toBigDecimal(v);
            case Types.DOUBLE: return toBigDecimal(v).doubleValue();
            case Types.REAL: return toBigDecimal(v).floatValue();
            case Types.DATE: return toDate(v);
            case Types.TIME: return toTime(v);
            case Types.TIMESTAMP: return toTimestamp(v);
            case Types.BOOLEAN: case Types.BIT: return toBoolean(v);
            case Types.BLOB: return new SerialBlob(toBytes(v));
            case Types.CLOB: return new SerialClob(toStr(v).toCharArray());
            case Types.VARBINARY: return toBytes(v);
            default: return toStr(v);
        }
    }

    /** Converts to a Java class requested through getObject(column, Class). */
    @SuppressWarnings("unchecked")
    static <T> T to(Object v, Class<T> c) throws SQLException {
        if (v == null) return null;
        Object r;
        if (c == String.class) r = toStr(v);
        else if (c == Integer.class) r = toBigDecimal(v).intValue();
        else if (c == Long.class) r = toBigDecimal(v).longValue();
        else if (c == Short.class) r = toBigDecimal(v).shortValue();
        else if (c == Byte.class) r = toBigDecimal(v).byteValue();
        else if (c == Double.class) r = toBigDecimal(v).doubleValue();
        else if (c == Float.class) r = toBigDecimal(v).floatValue();
        else if (c == BigDecimal.class) r = toBigDecimal(v);
        else if (c == Boolean.class) r = toBoolean(v);
        else if (c == Date.class) r = toDate(v);
        else if (c == Time.class) r = toTime(v);
        else if (c == Timestamp.class || c == java.util.Date.class) r = toTimestamp(v);
        else if (c == LocalDate.class) r = toDate(v).toLocalDate();
        else if (c == LocalDateTime.class) r = toTimestamp(v).toLocalDateTime();
        else if (c == LocalTime.class) r = toTime(v).toLocalTime();
        else if (c == byte[].class) r = toBytes(v);
        else if (c == Clob.class) r = new SerialClob(toStr(v).toCharArray());
        else if (c == Blob.class) r = new SerialBlob(toBytes(v));
        else if (c.isInstance(v)) r = v;
        else throw new SQLException("Cannot convert " + v + " to " + c.getName());
        return (T) r;
    }

    static String toStr(Object v) {
        if (v == null) return null;
        if (v instanceof BigDecimal) return ((BigDecimal) v).toPlainString();
        return v.toString();
    }

    static BigDecimal toBigDecimal(Object v) throws SQLException {
        if (v == null) return null;
        if (v instanceof BigDecimal) return (BigDecimal) v;
        if (v instanceof Boolean) return ((Boolean) v) ? BigDecimal.ONE : BigDecimal.ZERO;
        try {
            return new BigDecimal(v.toString().trim());
        } catch (NumberFormatException e) {
            throw new SQLException("Not a number: " + v, "22018");
        }
    }

    static Boolean toBoolean(Object v) {
        if (v == null) return null;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof BigDecimal) return ((BigDecimal) v).signum() != 0;
        String s = v.toString().trim().toLowerCase(Locale.ROOT);
        return s.equals("true") || s.equals("1") || s.equals("y") || s.equals("yes") || s.equals("t");
    }

    static Timestamp toTimestamp(Object v) throws SQLException {
        if (v == null) return null;
        if (v instanceof BigDecimal) return new Timestamp(((BigDecimal) v).longValue());
        String s = v.toString().trim();
        try {
            if (s.length() == 10) return Timestamp.valueOf(s + " 00:00:00");
            if (s.endsWith("Z") || s.matches(".*[+-]\\d\\d:?\\d\\d$") && s.indexOf('T') > 0) {
                return Timestamp.from(OffsetDateTime.parse(s).toInstant());
            }
            return Timestamp.valueOf(s.replace('T', ' '));
        } catch (RuntimeException e) {
            throw new SQLException("Not a timestamp (use yyyy-MM-dd HH:mm:ss[.fff]): " + v, "22007");
        }
    }

    static Date toDate(Object v) throws SQLException {
        if (v == null) return null;
        if (v instanceof BigDecimal) return new Date(((BigDecimal) v).longValue());
        String s = v.toString().trim();
        try {
            return Date.valueOf(s.length() > 10 ? s.substring(0, 10) : s);
        } catch (RuntimeException e) {
            throw new SQLException("Not a date (use yyyy-MM-dd): " + v, "22007");
        }
    }

    static Time toTime(Object v) throws SQLException {
        if (v == null) return null;
        if (v instanceof BigDecimal) return new Time(((BigDecimal) v).longValue());
        String s = v.toString().trim();
        try {
            if (s.length() > 8) {
                return new Time(toTimestamp(s).getTime());
            }
            return Time.valueOf(s);
        } catch (RuntimeException e) {
            throw new SQLException("Not a time (use HH:mm:ss): " + v, "22007");
        }
    }

    /** Strings starting with "base64:" are decoded, other strings are taken as UTF-8 text. */
    static byte[] toBytes(Object v) {
        if (v == null) return null;
        String s = toStr(v);
        if (s.startsWith("base64:")) return Base64.getDecoder().decode(s.substring(7));
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** A parameter value as sent to the mock server. */
    static Object toJson(Object v) throws SQLException {
        try {
            if (v == null || v instanceof Boolean || v instanceof String) return v;
            if (v instanceof BigDecimal) return v;
            if (v instanceof Number) return new BigDecimal(v.toString());
            if (v instanceof Timestamp || v instanceof Date || v instanceof Time) return v.toString();
            if (v instanceof java.util.Date) return new Timestamp(((java.util.Date) v).getTime()).toString();
            if (v instanceof LocalDate || v instanceof LocalTime) return v.toString();
            if (v instanceof LocalDateTime) return Timestamp.valueOf((LocalDateTime) v).toString();
            if (v instanceof byte[]) return "base64:" + Base64.getEncoder().encodeToString((byte[]) v);
            if (v instanceof Clob) return read(((Clob) v).getCharacterStream());
            if (v instanceof Blob) return toJson(readBytes(((Blob) v).getBinaryStream()));
            if (v instanceof Reader) return read((Reader) v);
            if (v instanceof InputStream) return toJson(readBytes((InputStream) v));
            return v.toString();
        } catch (java.io.IOException e) {
            throw new SQLException("Cannot read parameter value: " + e, e);
        }
    }

    private static String read(Reader r) throws java.io.IOException {
        StringWriter w = new StringWriter();
        char[] buf = new char[8192];
        int n;
        while ((n = r.read(buf)) > 0) w.write(buf, 0, n);
        return w.toString();
    }

    private static byte[] readBytes(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }
}
