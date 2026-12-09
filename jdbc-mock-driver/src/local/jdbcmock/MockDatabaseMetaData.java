package local.jdbcmock;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.RowIdLifetime;

/**
 * DatabaseMetaData with fixed answers. The product name/version can be set with the connection
 * properties (or URL options) productName and productVersion, for tools that adapt to the database.
 * Catalog queries (getTables, getColumns, getProcedures, ...) return empty result sets.
 */
final class MockDatabaseMetaData extends Handler {

    private final Connection connection;
    private final MockConnection mc;

    MockDatabaseMetaData(Connection connection, MockConnection mc) {
        super(true);
        this.connection = connection;
        this.mc = mc;
    }

    @Override
    protected String describe() {
        return "MockDatabaseMetaData";
    }

    @Override
    protected Object handle(Object proxy, Method m, String n, Object[] a) throws Exception {
        if (n.equals("getConnection")) return connection;
        if (n.equals("getURL")) return mc.url;
        if (n.equals("getUserName")) return mc.info.getProperty("user", "");
        if (n.equals("getDatabaseProductName")) return mc.info.getProperty("productName", "MockDB");
        if (n.equals("getDatabaseProductVersion")) return mc.info.getProperty("productVersion", "1.0");
        if (n.equals("getDatabaseMajorVersion")) return 1;
        if (n.equals("getDatabaseMinorVersion")) return 0;
        if (n.equals("getDriverName")) return "JDBC Mock Driver";
        if (n.equals("getDriverVersion")) return MockDriver.VERSION;
        if (n.equals("getDriverMajorVersion")) return MockDriver.MAJOR;
        if (n.equals("getDriverMinorVersion")) return MockDriver.MINOR;
        if (n.equals("getJDBCMajorVersion")) return 4;
        if (n.equals("getJDBCMinorVersion")) return 2;
        if (n.equals("getIdentifierQuoteString")) return "\"";
        if (n.equals("getCatalogSeparator")) return ".";
        if (n.equals("getSearchStringEscape")) return "\\";
        if (n.equals("getSchemaTerm")) return "schema";
        if (n.equals("getProcedureTerm")) return "procedure";
        if (n.equals("getCatalogTerm")) return "catalog";
        if (n.equals("getDefaultTransactionIsolation")) return Connection.TRANSACTION_READ_COMMITTED;
        if (n.equals("getResultSetHoldability")) return ResultSet.HOLD_CURSORS_OVER_COMMIT;
        if (n.equals("getSQLStateType")) return DatabaseMetaData.sqlStateSQL;
        if (n.equals("getRowIdLifetime")) return RowIdLifetime.ROWID_UNSUPPORTED;
        if (n.equals("supportsTransactions") || n.equals("supportsBatchUpdates") || n.equals("supportsStoredProcedures")
                || n.equals("supportsMultipleTransactions") || n.equals("supportsSavepoints")
                || n.equals("supportsTransactionIsolationLevel") || n.equals("supportsGetGeneratedKeys")
                || n.equals("supportsResultSetHoldability") || n.equals("allTablesAreSelectable")) {
            return true;
        }
        if (n.equals("supportsResultSetType") || n.equals("supportsResultSetConcurrency")) {
            return ((Integer) a[0]) == ResultSet.TYPE_FORWARD_ONLY;
        }
        if (m.getReturnType() == ResultSet.class) return MockResultSet.empty(null);
        return fallback(m);
    }
}
