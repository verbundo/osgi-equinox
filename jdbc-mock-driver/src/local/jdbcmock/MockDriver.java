package local.jdbcmock;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * JDBC driver that sends every statement over HTTP to a mock server (the jdbc-mock route in
 * Equinox) and returns the canned answer.
 *
 *   driver class: local.jdbcmock.MockDriver
 *   URL:          jdbc:mock:http://localhost:8181/jdbc[;option=value...]
 * Options (in the URL or as connection properties):
 *   productName, productVersion  what DatabaseMetaData reports (default MockDB 1.0)
 *   connectTimeout               HTTP connect timeout in ms (default 10000)
 *   checkOnConnect               true (default): getConnection() checks that the server answers and fails
 *                                if it does not; false: connect without checking (fails at the first statement)
 * User and password are accepted and ignored.
 */
public class MockDriver implements Driver {

    static final String PREFIX = "jdbc:mock:";
    static final int MAJOR = 1;
    static final int MINOR = 0;
    static final String VERSION = MAJOR + "." + MINOR;

    static {
        try {
            DriverManager.registerDriver(new MockDriver());
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (!acceptsURL(url)) {
            return null;
        }
        Properties props = new Properties();
        if (info != null) {
            props.putAll(info);
        }
        String rest = url.substring(PREFIX.length());
        String[] parts = rest.split(";");
        String httpUrl = parts[0].trim();
        for (int i = 1; i < parts.length; i++) {
            int eq = parts[i].indexOf('=');
            if (eq > 0) {
                props.setProperty(parts[i].substring(0, eq).trim(), parts[i].substring(eq + 1).trim());
            }
        }
        if (!httpUrl.startsWith("http://") && !httpUrl.startsWith("https://")) {
            throw new SQLException("JDBC mock URL must look like jdbc:mock:http://host:port/path, got " + url, "08001");
        }
        int connectTimeout = Integer.parseInt(props.getProperty("connectTimeout", "10000"));
        MockServerClient client = new MockServerClient(httpUrl, connectTimeout);
        // Fail here, like a real driver, when the server is not there (e.g. for "Test Connection" in BW).
        if (!"false".equalsIgnoreCase(props.getProperty("checkOnConnect", "true"))) {
            client.ping(connectTimeout);
        }
        return Handler.proxy(Connection.class, new MockConnection(client, url, props));
    }

    @Override
    public boolean acceptsURL(String url) {
        return url != null && url.startsWith(PREFIX);
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
        return new DriverPropertyInfo[0];
    }

    @Override
    public int getMajorVersion() {
        return MAJOR;
    }

    @Override
    public int getMinorVersion() {
        return MINOR;
    }

    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return Logger.getLogger("local.jdbcmock");
    }
}
