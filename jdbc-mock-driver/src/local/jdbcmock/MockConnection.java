package local.jdbcmock;

import java.lang.reflect.Method;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Properties;

import javax.sql.rowset.serial.SerialBlob;
import javax.sql.rowset.serial.SerialClob;

/** Connection: creates mock statements; transactions are accepted and ignored. */
final class MockConnection extends Handler {

    final MockServerClient client;
    final String url;
    final Properties info;
    private boolean closed;
    private boolean autoCommit = true;
    private boolean readOnly;
    private int isolation = Connection.TRANSACTION_READ_COMMITTED;
    private int holdability = ResultSet.HOLD_CURSORS_OVER_COMMIT;
    private String catalog;
    private String schema;
    private int networkTimeout;
    private final Properties clientInfo = new Properties();

    MockConnection(MockServerClient client, String url, Properties info) {
        super(true);
        this.client = client;
        this.url = url;
        this.info = info;
    }

    @Override
    protected String describe() {
        return "MockConnection[" + client + "]";
    }

    @Override
    protected Object handle(Object proxy, Method m, String n, Object[] a) throws Exception {
        Connection self = (Connection) proxy;
        if (n.equals("createStatement")) return Handler.proxy(Statement.class, new MockStatement(self, client, null, false));
        if (n.equals("prepareStatement")) return Handler.proxy(PreparedStatement.class, new MockStatement(self, client, (String) a[0], false));
        if (n.equals("prepareCall")) return Handler.proxy(CallableStatement.class, new MockStatement(self, client, (String) a[0], true));
        if (n.equals("nativeSQL")) return a[0];
        if (n.equals("close") || n.equals("abort")) { closed = true; return null; }
        if (n.equals("isClosed")) return closed;
        if (n.equals("isValid")) {
            // like a real driver: asks the server; timeout in seconds, 0 = default
            if (closed) return false;
            int seconds = a != null && a.length > 0 && a[0] != null ? (Integer) a[0] : 0;
            try {
                client.ping(seconds > 0 ? seconds * 1000 : 10000);
                return true;
            } catch (SQLException e) {
                return false;
            }
        }
        if (n.equals("setAutoCommit")) { autoCommit = (Boolean) a[0]; return null; }
        if (n.equals("getAutoCommit")) return autoCommit;
        if (n.equals("commit") || n.equals("rollback") || n.equals("releaseSavepoint")) return null;
        if (n.equals("setSavepoint")) {
            final String name = a.length == 1 ? (String) a[0] : null;
            return Handler.proxy(Savepoint.class, new Handler(true) {
                @Override
                protected Object handle(Object p, Method mm, String nn, Object[] aa) throws Exception {
                    if (nn.equals("getSavepointName")) return name;
                    if (nn.equals("getSavepointId")) return 1;
                    return fallback(mm);
                }

                @Override
                protected String describe() {
                    return "MockSavepoint[" + name + "]";
                }
            });
        }
        if (n.equals("setReadOnly")) { readOnly = (Boolean) a[0]; return null; }
        if (n.equals("isReadOnly")) return readOnly;
        if (n.equals("setTransactionIsolation")) { isolation = (Integer) a[0]; return null; }
        if (n.equals("getTransactionIsolation")) return isolation;
        if (n.equals("setHoldability")) { holdability = (Integer) a[0]; return null; }
        if (n.equals("getHoldability")) return holdability;
        if (n.equals("setCatalog")) { catalog = (String) a[0]; return null; }
        if (n.equals("getCatalog")) return catalog;
        if (n.equals("setSchema")) { schema = (String) a[0]; return null; }
        if (n.equals("getSchema")) return schema;
        if (n.equals("setNetworkTimeout")) { networkTimeout = (Integer) a[1]; return null; }
        if (n.equals("getNetworkTimeout")) return networkTimeout;
        if (n.equals("getWarnings")) return null;
        if (n.equals("getTypeMap")) return new HashMap<String, Class<?>>();
        if (n.equals("setClientInfo")) {
            if (a.length == 1) clientInfo.putAll((Properties) a[0]);
            else if (a[1] != null) clientInfo.setProperty((String) a[0], (String) a[1]);
            return null;
        }
        if (n.equals("getClientInfo")) return a.length == 1 ? clientInfo.getProperty((String) a[0]) : clientInfo;
        if (n.equals("createClob") || n.equals("createNClob")) return new SerialClob(new char[0]);
        if (n.equals("createBlob")) return new SerialBlob(new byte[0]);
        if (n.equals("getMetaData")) return Handler.proxy(DatabaseMetaData.class, new MockDatabaseMetaData(self, this));
        return fallback(m);
    }
}
