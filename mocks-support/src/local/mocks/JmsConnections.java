package local.mocks;

import java.lang.reflect.Method;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.Dictionary;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.Map;
import java.util.Set;

import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;

import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.ManagedServiceFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jms.connection.CachingConnectionFactory;
import org.springframework.jms.connection.UserCredentialsConnectionFactoryAdapter;

/**
 * Shared JMS connections for route files, one per configuration etc/local.jms-<name>.cfg (factory PID local.jms):
 *
 *   name = ems                                        name used in routes as #ems (default: <name> of the file)
 *   type = com.tibco.tibjms.TibjmsConnectionFactory   connection factory class of the JMS client (Jakarta JMS)
 *   serverUrl = tcp://localhost:7222                  any other key: a property of that class, set with its setter
 *   username = admin                                  optional: user and password for createConnection()
 *   password =
 *   sessionCacheSize = 10                             optional: JMS sessions kept open for reuse (default 10)
 *   adminUser = admin                                 optional, TIBCO EMS: user and password for the admin API
 *   adminPassword =                                   (EmsQueues); default: userName/userPassword or username/password
 *   objects = etc/ems-objects.conf                    optional, TIBCO EMS: tibemsadmin commands for queues, topics,
 *                                                     factories, users, ... created if they do not exist (EmsObjects)
 *
 * All routes using #<name> share one JMS connection (Spring CachingConnectionFactory), which is opened again after
 * a failure. Editing the file replaces the connection; route files using it must then be re-deployed (touched).
 * Deleting the file removes it.
 */
public class JmsConnections implements ManagedServiceFactory {

    static final String FACTORY_PID = "local.jms";
    private static final Logger LOG = LoggerFactory.getLogger(JmsConnections.class);
    /** Keys that are not setters of the connection factory class. */
    private static final Set<String> RESERVED = Set.of("name", "type", "username", "password", "sessionCacheSize",
            "adminUser", "adminPassword", "objects");

    private final BundleContext context;
    private final Map<String, Entry> entries = new HashMap<>();

    private static final class Entry {
        final String name;
        final CachingConnectionFactory factory;
        final ServiceRegistration<?> registration;
        final Admin admin;
        final EmsObjects objects;

        Entry(String name, CachingConnectionFactory factory, ServiceRegistration<?> registration, Admin admin,
                EmsObjects objects) {
            this.name = name;
            this.factory = factory;
            this.registration = registration;
            this.admin = admin;
            this.objects = objects;
        }
    }

    /** What the EMS admin API needs to connect to the server of a connection. */
    record Admin(String serverUrl, String user, String password) {
    }

    /** The shared connection factory #name, or null. */
    synchronized ConnectionFactory factory(String name) {
        return entries.values().stream().filter(e -> e.name.equals(name)).map(e -> (ConnectionFactory) e.factory)
                .findFirst().orElse(null);
    }

    /** Admin API settings of connection #name, or null if there is no such connection. */
    synchronized Admin admin(String name) {
        return entries.values().stream().filter(e -> e.name.equals(name)).map(e -> e.admin).findFirst().orElse(null);
    }

    JmsConnections(BundleContext context) {
        this.context = context;
    }

    @Override
    public String getName() {
        return "Shared JMS connections";
    }

    @Override
    public synchronized void updated(String pid, Dictionary<String, ?> config) {
        remove(pid);
        String name = name(config);
        try {
            String type = string(config, "type");
            if (type == null) {
                throw new IllegalArgumentException("'type' (the connection factory class) is missing");
            }
            // DynamicImport-Package: * lets this bundle load the client classes of any installed JMS client bundle
            Object target = getClass().getClassLoader().loadClass(type).getDeclaredConstructor().newInstance();
            if (!(target instanceof ConnectionFactory)) {
                throw new IllegalArgumentException(type + " is not a jakarta.jms.ConnectionFactory (a javax.jms client?)");
            }
            for (Enumeration<String> keys = config.keys(); keys.hasMoreElements(); ) {
                String key = keys.nextElement();
                if (RESERVED.contains(key) || key.startsWith("service.") || key.startsWith("felix.")
                        || key.startsWith("component.")) {
                    continue;
                }
                setProperty(target, key, string(config, key));
            }

            ConnectionFactory cf = (ConnectionFactory) target;
            String user = string(config, "username");
            if (user != null && !user.isEmpty()) {
                UserCredentialsConnectionFactoryAdapter auth = new UserCredentialsConnectionFactoryAdapter();
                auth.setTargetConnectionFactory(cf);
                auth.setUsername(user);
                String password = string(config, "password");
                auth.setPassword(password != null ? password : "");
                cf = auth;
            }
            CachingConnectionFactory shared = new CachingConnectionFactory(cf);
            shared.setReconnectOnException(true);
            // consumers are not cached: listeners on temporary queues and with selectors need their own
            shared.setCacheConsumers(false);
            String cache = string(config, "sessionCacheSize");
            shared.setSessionCacheSize(cache != null && !cache.isEmpty() ? Integer.parseInt(cache.trim()) : 10);
            shared.afterPropertiesSet();

            Dictionary<String, Object> props = new Hashtable<>();
            props.put("name", name);                 // #name lookups with a type
            props.put(Constants.SERVICE_PID, name);  // #name / bean:name lookups by Camel
            ServiceRegistration<?> reg = context.registerService(ConnectionFactory.class.getName(), shared, props);
            Admin admin = new Admin(string(config, "serverUrl"),
                    first(config, "adminUser", "userName", "username"),
                    first(config, "adminPassword", "userPassword", "password"));
            String objectsFile = string(config, "objects");
            EmsObjects objects = objectsFile == null || objectsFile.isBlank() ? null
                    : new EmsObjects(name, Paths.get(objectsFile.trim()), admin, getClass().getClassLoader());
            entries.put(pid, new Entry(name, shared, reg, admin, objects));
            LOG.info("JMS connection #{} ready: {}", name, describe(config));
            check(name, shared);
            if (objects != null) {
                objects.start();
            }
        } catch (Exception e) {
            LOG.error("JMS connection #{} not created from {}: {}", name, string(config, "felix.fileinstall.filename"),
                    e.toString(), e);
        }
    }

    @Override
    public synchronized void deleted(String pid) {
        Entry e = entries.get(pid);
        remove(pid);
        if (e != null) {
            LOG.info("JMS connection #{} removed", e.name);
        }
    }

    synchronized void close() {
        for (String pid : Set.copyOf(entries.keySet())) {
            remove(pid);
        }
    }

    private void remove(String pid) {
        Entry e = entries.remove(pid);
        if (e == null) {
            return;
        }
        try {
            e.registration.unregister();
        } catch (IllegalStateException ignored) {
            // already gone
        }
        if (e.objects != null) {
            e.objects.stop();
        }
        e.factory.destroy();
    }

    /** Opens the connection once in the background, so the log shows at once whether the server is reachable. */
    private static void check(String name, ConnectionFactory cf) {
        Thread t = new Thread(() -> {
            try {
                Connection c = cf.createConnection();
                LOG.info("JMS connection #{} connected", name);
                c.close(); // returns the shared connection to the cache, it stays open
            } catch (Exception ex) {
                LOG.warn("JMS connection #{} cannot connect yet (routes keep retrying): {}", name, ex.getMessage());
            }
        }, "jms-check-" + name);
        t.setDaemon(true);
        t.start();
    }

    private static void setProperty(Object target, String key, String value) throws Exception {
        String setter = "set" + Character.toUpperCase(key.charAt(0)) + key.substring(1);
        for (Method m : target.getClass().getMethods()) {
            if (!m.getName().equals(setter) || m.getParameterCount() != 1) {
                continue;
            }
            Class<?> p = m.getParameterTypes()[0];
            Object v;
            if (p == String.class) v = value;
            else if (p == int.class || p == Integer.class) v = Integer.valueOf(value.trim());
            else if (p == long.class || p == Long.class) v = Long.valueOf(value.trim());
            else if (p == boolean.class || p == Boolean.class) v = Boolean.valueOf(value.trim());
            else if (p == float.class || p == Float.class) v = Float.valueOf(value.trim());
            else if (p == double.class || p == Double.class) v = Double.valueOf(value.trim());
            else continue;
            m.invoke(target, v);
            return;
        }
        throw new IllegalArgumentException(target.getClass().getName() + " has no setter " + setter
                + "(String|int|long|boolean) for '" + key + "'");
    }

    /** "name" from the file, else the part after "local.jms-" of the file name (etc/local.jms-ems.cfg: ems). */
    private static String name(Dictionary<String, ?> config) {
        String name = string(config, "name");
        if (name != null && !name.isEmpty()) {
            return name.trim();
        }
        String file = string(config, "felix.fileinstall.filename");
        if (file != null) {
            String f = file.replaceFirst("^.*[/\\\\]", "").replaceFirst("\\.(cfg|config)$", "");
            int dash = f.indexOf('-');
            if (dash >= 0) {
                return f.substring(dash + 1);
            }
        }
        return "jms";
    }

    private static String first(Dictionary<String, ?> config, String... keys) {
        for (String k : keys) {
            String v = string(config, k);
            if (v != null && !v.isEmpty()) {
                return v;
            }
        }
        return "";
    }

    private static String string(Dictionary<String, ?> config, String key) {
        Object v = config.get(key);
        return v == null ? null : v.toString();
    }

    /** The configuration for the log, without passwords. */
    private static String describe(Dictionary<String, ?> config) {
        Map<String, Object> m = new java.util.TreeMap<>();
        for (String k : Collections.list(config.keys())) {
            if (k.startsWith("service.") || k.startsWith("felix.") || k.equals("name")) continue;
            m.put(k, k.toLowerCase().contains("password") ? "***" : config.get(k));
        }
        return m.toString();
    }
}
