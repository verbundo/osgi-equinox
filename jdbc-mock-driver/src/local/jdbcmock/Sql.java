package local.jdbcmock;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

/**
 * Command line check of JDBC mocks, without BW:
 *   java -jar jdbc-mock-driver.jar jdbc:mock:http://localhost:8181/jdbc "SELECT ... WHERE ID = ?" 42
 * Parameters are passed as strings; NULL sends null; OUT registers an OUT parameter ({call ...} only).
 * java -DqueryTimeout=5 -jar ... sets the statement's query timeout in seconds, as BW's activity timeout.
 */
public final class Sql {

    private Sql() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: java -jar jdbc-mock-driver.jar <jdbc:mock:http://host:port/path> <sql> [param|NULL|OUT ...]");
            System.exit(2);
        }
        String sql = args[1];
        boolean call = sql.trim().startsWith("{");
        try (Connection c = DriverManager.getConnection(args[0])) {
            PreparedStatement ps = call ? c.prepareCall(sql) : c.prepareStatement(sql);
            String timeout = System.getProperty("queryTimeout");
            if (timeout != null) {
                ps.setQueryTimeout(Integer.parseInt(timeout.trim()));
            }
            List<Integer> outs = new ArrayList<Integer>();
            for (int i = 2; i < args.length; i++) {
                int idx = i - 1;
                if (args[i].equals("NULL")) {
                    ps.setNull(idx, Types.VARCHAR);
                } else if (args[i].equals("OUT") && call) {
                    ((CallableStatement) ps).registerOutParameter(idx, Types.VARCHAR);
                    outs.add(idx);
                } else {
                    ps.setString(idx, args[i]);
                }
            }
            if (ps.execute()) {
                print(ps.getResultSet());
            } else {
                System.out.println("update count: " + ps.getUpdateCount());
            }
            for (int idx : outs) {
                System.out.println("OUT " + idx + ": " + ((CallableStatement) ps).getString(idx));
            }
        } catch (SQLException e) {
            System.out.println("SQLException [" + e.getSQLState() + ", " + e.getErrorCode() + "]: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void print(ResultSet rs) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        StringBuilder h = new StringBuilder();
        for (int i = 1; i <= md.getColumnCount(); i++) {
            h.append(i > 1 ? " | " : "").append(md.getColumnName(i)).append(" (").append(md.getColumnTypeName(i)).append(')');
        }
        System.out.println(h);
        int n = 0;
        while (rs.next()) {
            StringBuilder r = new StringBuilder();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                r.append(i > 1 ? " | " : "").append(rs.getObject(i));
            }
            System.out.println(r);
            n++;
        }
        System.out.println("(" + n + " rows)");
    }
}
