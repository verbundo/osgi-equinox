package local.mocks;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Enumeration;

import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.DeliveryMode;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.MessageProducer;
import jakarta.jms.Queue;
import jakarta.jms.QueueBrowser;
import jakarta.jms.Session;

import org.apache.camel.Exchange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bean "emsQueues": makes a TIBCO EMS queue refuse the messages BW sends to it, so that BW's "JMS Send
 * Message" fails, and accepts them again. Called over HTTP (route ems-queues):
 *
 *   GET  /admin/ems/queue/<name>                 state of the queue
 *   POST /admin/ems/queue/<name>?sends=refuse    from now on, sends to the queue fail
 *   POST /admin/ems/queue/<name>?sends=accept    sends work again
 *   optional ?connection=<name>: the shared JMS connection whose server is meant (default ems)
 *
 * How: the queue gets maxmsgs=1 and overflowPolicy=rejectIncoming, and one "blocker" message (property
 * MockRefuseSends=true) is put on it. With one message pending the queue is full, so the server rejects every
 * further persistent message with an error to the sender. The mock routes do not consume the blocker (selector
 * "MockRefuseSends IS NULL"). The queue's previous maxmsgs and overflowPolicy travel in the blocker's properties,
 * so "accept" restores them even after a restart of Equinox. Needs the EMS admin API (fragment
 * com.tibco.tibjms.admin) and a user with admin rights (adminUser/adminPassword or the connection's user).
 *
 * The admin API is called by reflection, so this bundle builds and runs without the EMS jars.
 */
public class EmsQueues {

    private static final Logger LOG = LoggerFactory.getLogger(EmsQueues.class);
    static final String BLOCKER = "MockRefuseSends";
    private static final String ORIG_MAXMSGS = "MockOrigMaxMsgs";
    private static final String ORIG_OVERFLOW = "MockOrigOverflowPolicy";

    private final JmsConnections connections;

    public EmsQueues(JmsConnections connections) {
        this.connections = connections;
    }

    public void handle(Exchange exchange) {
        org.apache.camel.Message in = exchange.getMessage();
        String method = in.getHeader(Exchange.HTTP_METHOD, String.class);
        String queue = in.getHeader(Exchange.HTTP_PATH, "", String.class).replaceAll("^/+|/+$", "");
        String sends = in.getHeader("sends", String.class);
        String connection = in.getHeader("connection", "ems", String.class);
        MockFiles.clearRequestHeaders(in);
        in.setHeader(Exchange.CONTENT_TYPE, "text/plain; charset=UTF-8");
        int status = 200;
        String answer;
        try {
            if (queue.isEmpty() || queue.contains("/")) {
                throw new Problem(400, "expected /admin/ems/queue/<queue name>");
            }
            if ("POST".equals(method) && "refuse".equals(sends)) {
                answer = refuse(connection, queue);
            } else if ("POST".equals(method) && "accept".equals(sends)) {
                answer = accept(connection, queue);
            } else if ("GET".equals(method)) {
                answer = state(connection, queue);
            } else {
                throw new Problem(400, "use GET, or POST with ?sends=refuse or ?sends=accept");
            }
        } catch (Problem p) {
            status = p.status;
            answer = p.getMessage();
        } catch (Exception e) {
            status = 502;
            answer = "EMS error: " + rootMessage(e);
            LOG.warn("Queue {} on #{}: {}", queue, connection, answer);
        }
        in.setHeader(Exchange.HTTP_RESPONSE_CODE, status);
        in.setBody(answer + "\n");
    }

    private String refuse(String connection, String queue) throws Exception {
        try (Admin admin = admin(connection)) {
            Object info = admin.queue(queue);
            Message blocker = blocker(connection, queue, false);
            if (blocker != null) {
                return state(admin, info, queue, true) + " (already)";
            }
            long maxMsgs = (Boolean) call(info, "isMaxMsgsInherited") ? -1 : (Long) call(info, "getMaxMsgs");
            int overflow = (Boolean) call(info, "isOverflowPolicyInherited") ? -1 : (Integer) call(info, "getOverflowPolicy");
            send(connection, queue, maxMsgs, overflow);
            admin.limit(info, 1, admin.constant("OVERFLOW_REJECT_INCOMING"));
            LOG.info("Queue {} on #{}: sends are refused from now on", queue, connection);
            return state(admin, admin.queue(queue), queue, true);
        }
    }

    private String accept(String connection, String queue) throws Exception {
        try (Admin admin = admin(connection)) {
            Object info = admin.queue(queue);
            Message blocker = blocker(connection, queue, false);
            if (blocker == null) {
                return state(admin, info, queue, false) + " (already)";
            }
            long maxMsgs = blocker.propertyExists(ORIG_MAXMSGS) ? blocker.getLongProperty(ORIG_MAXMSGS) : -1;
            int overflow = blocker.propertyExists(ORIG_OVERFLOW) ? blocker.getIntProperty(ORIG_OVERFLOW) : -1;
            // a property that was inherited (-1) is set to its "not set" value: no limit, default policy
            admin.limit(info, Math.max(maxMsgs, 0), overflow >= 0 ? overflow : admin.constant("OVERFLOW_DEFAULT"));
            while (blocker(connection, queue, true) != null) {
                // removes every blocker
            }
            LOG.info("Queue {} on #{}: sends are accepted again", queue, connection);
            return state(admin, admin.queue(queue), queue, false);
        }
    }

    private String state(String connection, String queue) throws Exception {
        try (Admin admin = admin(connection)) {
            Object info = admin.queue(queue);
            return state(admin, info, queue, blocker(connection, queue, false) != null);
        }
    }

    private static String state(Admin admin, Object info, String queue, boolean refused) throws Exception {
        long pending = (Long) call(info, "getPendingMessageCount");
        long maxMsgs = (Long) call(info, "getMaxMsgs");
        int overflow = (Integer) call(info, "getOverflowPolicy");
        String policy = overflow == admin.constant("OVERFLOW_REJECT_INCOMING") ? "rejectIncoming"
                : overflow == admin.constant("OVERFLOW_DISCARD_OLD") ? "discardOld" : "default";
        return "queue " + queue + ": sends " + (refused ? "REFUSED" : "accepted") + "; pending messages "
                + (refused ? Math.max(pending - 1, 0) + " (+1 blocker)" : pending)
                + ", maxmsgs " + (maxMsgs == 0 ? "none" : maxMsgs) + ", overflowPolicy " + policy;
    }

    private void send(String connection, String queue, long maxMsgs, int overflow) throws Exception {
        Connection c = factory(connection).createConnection();
        try (Session s = c.createSession(false, Session.AUTO_ACKNOWLEDGE)) {
            MessageProducer p = s.createProducer(s.createQueue(queue));
            p.setDeliveryMode(DeliveryMode.PERSISTENT);
            Message m = s.createTextMessage("Equinox mock: this message makes the queue refuse new messages. "
                    + "POST http://<equinox>:8181/admin/ems/queue/" + queue + "?sends=accept removes it.");
            m.setBooleanProperty(BLOCKER, true);
            m.setLongProperty(ORIG_MAXMSGS, maxMsgs);
            m.setIntProperty(ORIG_OVERFLOW, overflow);
            p.send(m);
        } finally {
            c.close(); // the shared connection stays open
        }
    }

    /** The first blocker message on the queue, or null; with take, it is also removed from the queue. */
    private Message blocker(String connection, String queue, boolean take) throws Exception {
        Connection c = factory(connection).createConnection();
        try (Session s = c.createSession(false, Session.AUTO_ACKNOWLEDGE)) {
            Queue q = s.createQueue(queue);
            String selector = BLOCKER + " = TRUE";
            if (take) {
                c.start();
                try (MessageConsumer consumer = s.createConsumer(q, selector)) {
                    return consumer.receive(1000);
                }
            }
            try (QueueBrowser b = s.createBrowser(q, selector)) {
                Enumeration<?> e = b.getEnumeration();
                return e.hasMoreElements() ? (Message) e.nextElement() : null;
            }
        } finally {
            c.close();
        }
    }

    private ConnectionFactory factory(String connection) throws Problem {
        ConnectionFactory cf = connections.factory(connection);
        if (cf == null) {
            throw new Problem(404, "no JMS connection #" + connection + " (etc/local.jms-" + connection + ".cfg)");
        }
        return cf;
    }

    private Admin admin(String connection) throws Exception {
        JmsConnections.Admin settings = connections.admin(connection);
        if (settings == null || settings.serverUrl() == null) {
            throw new Problem(404, "no JMS connection #" + connection + " with a serverUrl (etc/local.jms-" + connection + ".cfg)");
        }
        Class<?> type;
        try {
            type = getClass().getClassLoader().loadClass("com.tibco.tibjms.admin.TibjmsAdmin");
        } catch (ClassNotFoundException e) {
            throw new Problem(503, "the TIBCO EMS admin API (bundle com.tibco.tibjms.admin) is not installed: "
                    + "run java Bootstrap.java and restart Equinox");
        }
        Object api = construct(type, settings);
        return new Admin(type, api);
    }

    private static Object construct(Class<?> type, JmsConnections.Admin s) throws Exception {
        try {
            return type.getConstructor(String.class, String.class, String.class).newInstance(s.serverUrl(), s.user(), s.password());
        } catch (InvocationTargetException e) {
            throw new Problem(502, "cannot connect to the EMS admin API at " + s.serverUrl() + " as '" + s.user() + "': "
                    + rootMessage(e));
        }
    }

    /** A TibjmsAdmin session, used by reflection. */
    private static final class Admin implements AutoCloseable {
        private final Class<?> type;
        private final Object api;

        Admin(Class<?> type, Object api) {
            this.type = type;
            this.api = api;
        }

        Object queue(String name) throws Exception {
            Object info = call(api, "getQueue", name);
            if (info == null) {
                throw new Problem(404, "queue " + name + " does not exist on the EMS server");
            }
            return info;
        }

        void limit(Object info, long maxMsgs, int overflow) throws Exception {
            call(info, "setMaxMsgs", maxMsgs);
            call(info, "setOverflowPolicy", overflow);
            call(api, "updateQueue", info);
        }

        int constant(String name) throws Exception {
            return type.getClassLoader().loadClass("com.tibco.tibjms.admin.DestinationInfo").getField(name).getInt(null);
        }

        @Override
        public void close() {
            try {
                call(api, "close");
            } catch (Exception ignored) {
                // closing only
            }
        }
    }

    private static Object call(Object target, String name, Object... args) throws Exception {
        for (Method m : target.getClass().getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length && fits(m.getParameterTypes(), args)) {
                try {
                    return m.invoke(target, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause() instanceof Exception ex ? ex : e;
                }
            }
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + name);
    }

    private static boolean fits(Class<?>[] types, Object[] args) {
        for (int i = 0; i < types.length; i++) {
            Class<?> t = types[i];
            Object a = args[i];
            boolean ok = t == long.class ? a instanceof Long
                    : t == int.class ? a instanceof Integer
                    : t == boolean.class ? a instanceof Boolean
                    : a == null || t.isInstance(a);
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String rootMessage(Throwable e) {
        while (e.getCause() != null && e.getCause() != e) {
            e = e.getCause();
        }
        return e.getMessage() != null ? e.getMessage() : e.toString();
    }

    /** An answer other than 200, with its HTTP status. */
    private static final class Problem extends Exception {
        final int status;

        Problem(int status, String message) {
            super(message, null, false, false);
            this.status = status;
        }
    }
}
