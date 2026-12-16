package local.mocks;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Creates TIBCO EMS objects that do not exist yet, from a file of tibemsadmin commands named by
 * "objects" in etc/local.jms-<name>.cfg. Objects that exist are left as they are. Supported lines:
 *
 *   create queue   <name> [property,...]          secure, global, failsafe, exclusive, sender_name,
 *   create topic   <name> [property,...]          sender_name_enforced, maxmsgs=, maxbytes=, prefetch=,
 *                                                 overflowPolicy=, store=, maxRedelivery=, flowControl=, channel=
 *   create durable <topic> <name> [clientid=..,selector="..",nolocal,route]
 *   create factory <jndi name> generic|queue|topic|xageneric|xaqueue|xatopic [url=..,clientid=..,
 *                  connect_attempt_count=..,connect_attempt_delay=..,connect_attempt_timeout=..,
 *                  reconnect_attempt_count=..,reconnect_attempt_delay=..,reconnect_attempt_timeout=..]
 *   create user    <name> ["description"] [password=..]
 *   create group   <name> ["description"]
 *   add member     <group> <user>[,<user>...]
 *   grant queue|topic <name> user=<name>|group=<name> <permission>[,<permission>...]
 *   create bridge  source=queue|topic:<name> target=queue|topic:<name> [selector=".."]
 *
 * The file is applied when the connection is created, again whenever the file changes, and every 30
 * seconds while the server cannot be reached. The admin API is called by reflection, so this bundle
 * builds and runs without the EMS jars.
 */
final class EmsObjects {

    private static final Logger LOG = LoggerFactory.getLogger(EmsObjects.class);
    private static final String ADMIN = "com.tibco.tibjms.admin.";
    private static final long CHECK_MS = 5_000;
    private static final long RETRY_MS = 30_000;

    private final String connection;
    private final Path file;
    private final JmsConnections.Admin settings;
    private final ClassLoader loader;
    private volatile boolean running = true;
    private Thread thread;

    EmsObjects(String connection, Path file, JmsConnections.Admin settings, ClassLoader loader) {
        this.connection = connection;
        this.file = file;
        this.settings = settings;
        this.loader = loader;
    }

    void start() {
        thread = new Thread(this::run, "ems-objects-" + connection);
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
        }
    }

    private void run() {
        long applied = Long.MIN_VALUE;
        boolean warned = false;
        while (running) {
            long modified = modified();
            boolean connected = true;
            if (modified != applied) {
                try {
                    apply();
                    applied = modified;
                    warned = false;
                } catch (NotConnected e) {
                    connected = false;
                    if (!warned) {
                        LOG.warn("EMS objects for #{} not created yet, retrying every {} s: {}", connection, RETRY_MS / 1000, e.getMessage());
                        warned = true;
                    }
                }
            }
            try {
                Thread.sleep(connected ? CHECK_MS : RETRY_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private long modified() {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (Exception e) {
            return -1;
        }
    }

    /** Runs every line of the file; a failed line is logged and skipped, an unreachable server throws NotConnected. */
    private void apply() throws NotConnected {
        if (!Files.isRegularFile(file)) {
            LOG.warn("EMS objects for #{}: file {} not found", connection, file.toAbsolutePath());
            return;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (Exception e) {
            LOG.error("EMS objects for #{}: cannot read {}: {}", connection, file.toAbsolutePath(), e.toString());
            return;
        }
        Object api = connect();
        int created = 0, existing = 0, failed = 0;
        try {
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i).trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                try {
                    String result = execute(api, line);
                    if (result == null) {
                        existing++;
                        LOG.debug("EMS #{}: exists already: {}", connection, line);
                    } else {
                        created++;
                        LOG.info("EMS #{}: {}", connection, result);
                    }
                } catch (Exception e) {
                    failed++;
                    String why = e instanceof IllegalArgumentException ? e.getMessage() : EmsQueues.rootMessage(e);
                    LOG.error("EMS #{}: {} line {} failed: {} ({})", connection, file, i + 1, line, why);
                }
            }
        } finally {
            try {
                EmsQueues.call(api, "close");
            } catch (Exception ignored) {
                // closing only
            }
        }
        LOG.info("EMS objects for #{} from {}: {} created or changed, {} existed already, {} failed",
                connection, file, created, existing, failed);
    }

    private Object connect() throws NotConnected {
        if (settings.serverUrl() == null) {
            throw new NotConnected("no serverUrl in etc/local.jms-" + connection + ".cfg");
        }
        Class<?> type;
        try {
            type = loader.loadClass(ADMIN + "TibjmsAdmin");
        } catch (ClassNotFoundException e) {
            throw new NotConnected("the TIBCO EMS admin API (bundle com.tibco.tibjms.admin) is not installed");
        }
        try {
            return type.getConstructor(String.class, String.class, String.class)
                    .newInstance(settings.serverUrl(), settings.user(), settings.password());
        } catch (InvocationTargetException e) {
            throw new NotConnected("cannot connect to the EMS admin API at " + settings.serverUrl() + " as '"
                    + settings.user() + "': " + EmsQueues.rootMessage(e));
        } catch (ReflectiveOperationException e) {
            throw new NotConnected(e.toString());
        }
    }

    // ---- commands

    /** Runs one line: what was done, or null if the object exists already. */
    String execute(Object api, String line) throws Exception {
        Cursor c = new Cursor(line);
        String verb = c.word().toLowerCase(Locale.ROOT);
        String what = c.word().toLowerCase(Locale.ROOT);
        switch (verb + " " + what) {
            case "create queue":
                return destination(api, true, c);
            case "create topic":
                return destination(api, false, c);
            case "create durable":
                return durable(api, c);
            case "create factory":
                return factory(api, c);
            case "create user":
                return user(api, c);
            case "create group":
                return group(api, c);
            case "add member":
                return member(api, c);
            case "create bridge":
                return bridge(api, c);
            default:
                if (verb.equals("grant") && (what.equals("queue") || what.equals("topic"))) {
                    return grant(api, what.equals("queue"), c);
                }
                throw new IllegalArgumentException("not supported (see the list in docs/samples/tibco-ems.md#ems-objects)");
        }
    }

    private String destination(Object api, boolean queue, Cursor c) throws Exception {
        String name = c.required("name");
        Map<String, String> props = props(c.rest());
        // properties are checked before the server is asked, so a wrong line always says what is wrong
        Object info = create(queue ? "QueueInfo" : "TopicInfo", name);
        for (Map.Entry<String, String> p : props.entrySet()) {
            String v = p.getValue();
            switch (p.getKey()) {
                case "secure" -> EmsQueues.call(info, "setSecure", flag(p));
                case "global" -> EmsQueues.call(info, "setGlobal", flag(p));
                case "failsafe" -> EmsQueues.call(info, "setFailsafe", flag(p));
                case "sender_name" -> EmsQueues.call(info, "setSenderName", flag(p));
                case "sender_name_enforced" -> EmsQueues.call(info, "setSenderNameEnforced", flag(p));
                case "exclusive" -> only(queue, p, () -> EmsQueues.call(info, "setExclusive", flag(p)));
                case "maxredelivery" -> only(queue, p, () -> EmsQueues.call(info, "setMaxRedelivery", Integer.parseInt(value(p))));
                case "channel" -> only(!queue, p, () -> EmsQueues.call(info, "setChannel", value(p)));
                case "maxmsgs" -> EmsQueues.call(info, "setMaxMsgs", Long.parseLong(value(p)));
                case "maxbytes" -> EmsQueues.call(info, "setMaxBytes", size(p));
                case "flowcontrol" -> EmsQueues.call(info, "setFlowControlMaxBytes", size(p));
                case "prefetch" -> EmsQueues.call(info, "setPrefetch", "none".equalsIgnoreCase(v) ? -1 : Integer.parseInt(value(p)));
                case "store" -> EmsQueues.call(info, "setStore", value(p));
                case "overflowpolicy" -> EmsQueues.call(info, "setOverflowPolicy", overflow(value(p)));
                default -> throw new IllegalArgumentException("unknown property '" + p.getKey() + "' for a " + (queue ? "queue" : "topic"));
            }
        }
        if (EmsQueues.call(api, queue ? "getQueue" : "getTopic", name) != null) {
            return null;
        }
        EmsQueues.call(api, queue ? "createQueue" : "createTopic", info);
        return "created " + (queue ? "queue " : "topic ") + name + describe(props);
    }

    private String durable(Object api, Cursor c) throws Exception {
        String topic = c.required("topic name");
        String name = c.required("durable name");
        Map<String, String> props = props(c.rest());
        String clientId = null, selector = null;
        boolean noLocal = false, route = false;
        for (Map.Entry<String, String> p : props.entrySet()) {
            switch (p.getKey()) {
                case "clientid" -> clientId = value(p);
                case "selector" -> selector = value(p);
                case "nolocal" -> noLocal = flag(p);
                case "route" -> route = flag(p);
                default -> throw new IllegalArgumentException("unknown property '" + p.getKey() + "' for a durable");
            }
        }
        if (EmsQueues.call(api, "getDurable", name, clientId) != null) {
            return null;
        }
        EmsQueues.call(api, "createDurable", topic, name, clientId, selector, noLocal, route);
        return "created durable " + name + " on topic " + topic + describe(props);
    }

    private String factory(Object api, Cursor c) throws Exception {
        String jndi = c.required("factory name");
        String type = c.required("factory type").toLowerCase(Locale.ROOT);
        boolean xa = type.startsWith("xa");
        String base = xa ? type.substring(2) : type;
        int destType = switch (base) {
            case "generic" -> destinationType("ALL_TYPE");
            case "queue" -> destinationType("QUEUE_TYPE");
            case "topic" -> destinationType("TOPIC_TYPE");
            default -> throw new IllegalArgumentException("factory type must be generic, queue, topic, xageneric, xaqueue or xatopic");
        };
        Map<String, String> props = props(c.rest());
        for (Object f : (Object[]) EmsQueues.call(api, "getConnectionFactories")) {
            String[] names = (String[]) EmsQueues.call(f, "getJNDINames");
            if (names != null && List.of(names).contains(jndi)) {
                return null;
            }
        }
        String url = props.containsKey("url") ? props.get("url") : settings.serverUrl();
        Object info = create("ConnectionFactoryInfo", url, props.get("clientid"), destType, xa, null);
        for (Map.Entry<String, String> p : props.entrySet()) {
            switch (p.getKey()) {
                case "url", "clientid" -> {
                    // constructor arguments
                }
                case "connect_attempt_count" -> EmsQueues.call(info, "setConnectAttemptCount", Integer.parseInt(value(p)));
                case "connect_attempt_delay" -> EmsQueues.call(info, "setConnectAttemptDelay", Integer.parseInt(value(p)));
                case "connect_attempt_timeout" -> EmsQueues.call(info, "setConnectAttemptTimeout", Integer.parseInt(value(p)));
                case "reconnect_attempt_count" -> EmsQueues.call(info, "setReconnectAttemptCount", Integer.parseInt(value(p)));
                case "reconnect_attempt_delay" -> EmsQueues.call(info, "setReconnectAttemptDelay", Integer.parseInt(value(p)));
                case "reconnect_attempt_timeout" -> EmsQueues.call(info, "setReconnectAttemptTimeout", Integer.parseInt(value(p)));
                default -> throw new IllegalArgumentException("unknown property '" + p.getKey() + "' for a factory");
            }
        }
        EmsQueues.call(api, "createConnectionFactory", jndi, info);
        return "created factory " + jndi + " (" + type + ", url " + url + ")";
    }

    private String user(Object api, Cursor c) throws Exception {
        String name = c.required("user name");
        String description = c.quotedOrNull();
        Map<String, String> props = props(c.rest());
        for (String k : props.keySet()) {
            if (!k.equals("password")) {
                throw new IllegalArgumentException("unknown property '" + k + "' for a user");
            }
        }
        if (EmsQueues.call(api, "getUser", name) != null) {
            return null;
        }
        Object info = create("UserInfo", name, description);
        if (props.get("password") != null) {
            EmsQueues.call(info, "setPassword", props.get("password"));
        }
        EmsQueues.call(api, "createUser", info);
        return "created user " + name + (props.get("password") != null ? " (with password)" : "");
    }

    private String group(Object api, Cursor c) throws Exception {
        String name = c.required("group name");
        String description = c.quotedOrNull();
        if (!c.rest().isEmpty()) {
            throw new IllegalArgumentException("unexpected '" + c.rest() + "'");
        }
        if (EmsQueues.call(api, "getGroup", name) != null) {
            return null;
        }
        EmsQueues.call(api, "createGroup", create("GroupInfo", name, description));
        return "created group " + name;
    }

    private String member(Object api, Cursor c) throws Exception {
        String group = c.required("group name");
        String users = c.rest();
        if (users.isEmpty()) {
            throw new IllegalArgumentException("no user names");
        }
        Object info = EmsQueues.call(api, "getGroup", group);
        if (info == null) {
            throw new IllegalArgumentException("group " + group + " does not exist (create it on an earlier line)");
        }
        List<String> present = new ArrayList<>();
        Object[] members = (Object[]) EmsQueues.call(info, "getUsers");
        if (members != null) {
            for (Object u : members) {
                present.add((String) EmsQueues.call(u, "getName"));
            }
        }
        List<String> added = new ArrayList<>();
        for (String u : users.split("[,\\s]+")) {
            if (!u.isEmpty() && !present.contains(u)) {
                EmsQueues.call(api, "addUserToGroup", group, u);
                added.add(u);
            }
        }
        return added.isEmpty() ? null : "added " + String.join(", ", added) + " to group " + group;
    }

    private String grant(Object api, boolean queue, Cursor c) throws Exception {
        String name = c.required(queue ? "queue name" : "topic name");
        String principal = c.required("user=<name> or group=<name>");
        String permissions = c.rest();
        int eq = principal.indexOf('=');
        String kind = eq > 0 ? principal.substring(0, eq).toLowerCase(Locale.ROOT) : "";
        if (!kind.equals("user") && !kind.equals("group") || eq == principal.length() - 1) {
            throw new IllegalArgumentException("expected user=<name> or group=<name>, not '" + principal + "'");
        }
        String who = principal.substring(eq + 1);
        if (permissions.isEmpty()) {
            throw new IllegalArgumentException("no permissions");
        }
        long bits = 0;
        for (String p : permissions.split("[,\\s]+")) {
            bits |= permission(queue, p.toLowerCase(Locale.ROOT));
        }
        if (granted(api, queue, name, kind, who, bits)) {
            return null;
        }
        Object dest = create(queue ? "QueueInfo" : "TopicInfo", name);
        Object prin = create(kind.equals("user") ? "UserInfo" : "GroupInfo", who);
        Object perms = create("Permissions", bits);
        EmsQueues.call(api, "grant", create("ACLEntry", dest, prin, perms));
        return "granted " + permissions + " on " + (queue ? "queue " : "topic ") + name + " to " + kind + " " + who;
    }

    /** True if user/group who has every permission in bits on the destination already. */
    private boolean granted(Object api, boolean queue, String name, String kind, String who, long bits) throws Exception {
        Object[] entries;
        try {
            entries = (Object[]) EmsQueues.call(api, queue ? "getQueueACLEntries" : "getTopicACLEntries", name);
        } catch (Exception e) {
            return false; // e.g. no such destination yet: grant reports the real problem
        }
        if (entries == null) {
            return false;
        }
        String principalType = kind.equals("user") ? "UserInfo" : "GroupInfo";
        for (Object entry : entries) {
            Object principal = EmsQueues.call(entry, "getPrincipal");
            if (principal == null || !principal.getClass().getSimpleName().equals(principalType)
                    || !who.equals(EmsQueues.call(principal, "getName"))) {
                continue;
            }
            Object perms = EmsQueues.call(entry, "getPermissions");
            for (long bit = 1; bit != 0; bit <<= 1) {
                if ((bits & bit) != 0 && !(Boolean) EmsQueues.call(perms, "hasPermission", bit)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private String bridge(Object api, Cursor c) throws Exception {
        Map<String, String> props = props(c.rest());
        String[] source = bridgeEnd(props.get("source"), "source");
        String[] target = bridgeEnd(props.get("target"), "target");
        for (String k : props.keySet()) {
            if (!Set.of("source", "target", "selector").contains(k)) {
                throw new IllegalArgumentException("unknown property '" + k + "' for a bridge");
            }
        }
        int sourceType = destinationType(source[0].equals("queue") ? "QUEUE_TYPE" : "TOPIC_TYPE");
        int targetType = destinationType(target[0].equals("queue") ? "QUEUE_TYPE" : "TOPIC_TYPE");
        Object[] existing = (Object[]) EmsQueues.call(api, "getDestinationBridges", sourceType, source[1]);
        if (existing != null) {
            for (Object b : existing) {
                if ((Integer) EmsQueues.call(b, "getTargetType") == targetType && target[1].equals(EmsQueues.call(b, "getTargetName"))) {
                    return null;
                }
            }
        }
        EmsQueues.call(api, "createDestinationBridge",
                create("DestinationBridgeInfo", sourceType, source[1], targetType, target[1], props.get("selector")));
        return "created bridge " + source[0] + ":" + source[1] + " -> " + target[0] + ":" + target[1];
    }

    private static String[] bridgeEnd(String value, String what) {
        if (value == null) {
            throw new IllegalArgumentException(what + "=queue:<name> or " + what + "=topic:<name> is missing");
        }
        int i = value.indexOf(':');
        String type = i > 0 ? value.substring(0, i).toLowerCase(Locale.ROOT) : "";
        if (!type.equals("queue") && !type.equals("topic") || i == value.length() - 1) {
            throw new IllegalArgumentException(what + " must be queue:<name> or topic:<name>, not '" + value + "'");
        }
        return new String[] { type, value.substring(i + 1) };
    }

    // ---- values

    private long permission(boolean queue, String p) throws Exception {
        if (p.equals("all")) {
            return queue ? perm("SEND") | perm("RECEIVE") | perm("BROWSE")
                    : perm("PUBLISH") | perm("SUBSCRIBE") | perm("DURABLE") | perm("USE_DURABLE");
        }
        Set<String> allowed = queue ? Set.of("send", "receive", "browse", "view", "create", "delete", "modify", "purge")
                : Set.of("publish", "subscribe", "durable", "use_durable", "view", "create", "delete", "modify", "purge");
        if (!allowed.contains(p)) {
            throw new IllegalArgumentException("unknown permission '" + p + "' for a " + (queue ? "queue" : "topic")
                    + " (use " + String.join(", ", allowed) + " or all)");
        }
        return perm(p.toUpperCase(Locale.ROOT));
    }

    private long perm(String name) throws Exception {
        return loader.loadClass(ADMIN + "Permissions").getField(name).getLong(null);
    }

    private int destinationType(String name) throws Exception {
        return loader.loadClass(ADMIN + "DestinationInfo").getField(name).getInt(null);
    }

    private int overflow(String v) throws Exception {
        String field = switch (v.toLowerCase(Locale.ROOT)) {
            case "default" -> "OVERFLOW_DEFAULT";
            case "discardold" -> "OVERFLOW_DISCARD_OLD";
            case "rejectincoming" -> "OVERFLOW_REJECT_INCOMING";
            default -> throw new IllegalArgumentException("overflowPolicy must be default, discardOld or rejectIncoming");
        };
        return destinationType(field);
    }

    private static boolean flag(Map.Entry<String, String> p) {
        String v = p.getValue();
        if (v == null || v.equalsIgnoreCase("true")) {
            return true;
        }
        if (v.equalsIgnoreCase("false")) {
            return false;
        }
        throw new IllegalArgumentException("'" + p.getKey() + "' takes no value (or true/false)");
    }

    private static String value(Map.Entry<String, String> p) {
        if (p.getValue() == null || p.getValue().isEmpty()) {
            throw new IllegalArgumentException("'" + p.getKey() + "' needs a value: " + p.getKey() + "=...");
        }
        return p.getValue();
    }

    /** Bytes, with an optional KB, MB or GB suffix. */
    private static long size(Map.Entry<String, String> p) {
        String v = value(p).trim().toUpperCase(Locale.ROOT);
        long factor = 1;
        if (v.endsWith("KB")) factor = 1024L;
        else if (v.endsWith("MB")) factor = 1024L * 1024;
        else if (v.endsWith("GB")) factor = 1024L * 1024 * 1024;
        String number = factor == 1 ? v : v.substring(0, v.length() - 2).trim();
        return Long.parseLong(number) * factor;
    }

    private interface Step {
        void run() throws Exception;
    }

    private static void only(boolean allowed, Map.Entry<String, String> p, Step step) throws Exception {
        if (!allowed) {
            throw new IllegalArgumentException("'" + p.getKey() + "' is not a property of this destination type");
        }
        step.run();
    }

    private Object create(String simpleName, Object... args) throws Exception {
        Class<?> type = loader.loadClass(ADMIN + simpleName);
        // the most specific constructor: QueueInfo(String), not QueueInfo(Object), which reads server data
        Constructor<?> best = null;
        int bestObjects = Integer.MAX_VALUE;
        for (Constructor<?> k : type.getConstructors()) {
            Class<?>[] t = k.getParameterTypes();
            if (t.length == args.length && fits(t, args)) {
                int objects = 0;
                for (Class<?> c : t) {
                    if (c == Object.class) objects++;
                }
                if (objects < bestObjects) {
                    best = k;
                    bestObjects = objects;
                }
            }
        }
        if (best == null) {
            throw new NoSuchMethodException(type.getName() + " constructor for " + args.length + " arguments");
        }
        try {
            return best.newInstance(args);
        } catch (InvocationTargetException e) {
            throw e.getCause() instanceof Exception ex ? ex : e;
        }
    }

    private static boolean fits(Class<?>[] types, Object[] args) {
        for (int i = 0; i < types.length; i++) {
            Class<?> t = types[i];
            Object a = args[i];
            boolean ok = t == long.class ? a instanceof Long
                    : t == int.class ? a instanceof Integer
                    : t == boolean.class ? a instanceof Boolean
                    : t.isPrimitive() ? false
                    : a == null || t.isInstance(a);
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String describe(Map<String, String> props) {
        if (props.isEmpty()) {
            return "";
        }
        List<String> l = new ArrayList<>();
        props.forEach((k, v) -> l.add(v == null ? k : k + "=" + v));
        return " (" + String.join(",", l) + ")";
    }

    /** Properties a=1,b,c="x y" (commas or spaces between them, double quotes group); keys in lower case. */
    static Map<String, String> props(String text) {
        Map<String, String> m = new LinkedHashMap<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i <= text.length(); i++) {
            char ch = i < text.length() ? text.charAt(i) : ',';
            if (quote != 0) {
                if (ch == quote) quote = 0;
                else cur.append(ch);
            } else if (ch == '"') {
                quote = ch;
            } else if (ch == ',' || Character.isWhitespace(ch)) {
                String item = cur.toString().trim();
                if (!item.isEmpty()) {
                    int eq = item.indexOf('=');
                    if (eq == 0) {
                        throw new IllegalArgumentException("property without a name: '" + item + "'");
                    }
                    m.put((eq > 0 ? item.substring(0, eq) : item).toLowerCase(Locale.ROOT), eq > 0 ? item.substring(eq + 1) : null);
                }
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("unclosed quote");
        }
        return m;
    }

    /** Reads words of a line; double quotes group words. */
    private static final class Cursor {
        private final String s;
        private int pos;

        Cursor(String s) {
            this.s = s;
        }

        private void skip() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }

        String word() {
            skip();
            if (pos < s.length() && s.charAt(pos) == '"') {
                int end = s.indexOf('"', pos + 1);
                if (end < 0) {
                    throw new IllegalArgumentException("unclosed quote");
                }
                String w = s.substring(pos + 1, end);
                pos = end + 1;
                return w;
            }
            int start = pos;
            while (pos < s.length() && !Character.isWhitespace(s.charAt(pos))) pos++;
            return s.substring(start, pos);
        }

        String required(String what) {
            String w = word();
            if (w.isEmpty()) {
                throw new IllegalArgumentException(what + " is missing");
            }
            return w;
        }

        /** A "quoted" word if the next one is quoted, else null (nothing consumed). */
        String quotedOrNull() {
            skip();
            return pos < s.length() && s.charAt(pos) == '"' ? word() : null;
        }

        String rest() {
            skip();
            return s.substring(pos).trim();
        }
    }

    private static final class NotConnected extends Exception {
        NotConnected(String message) {
            super(message, null, false, false);
        }
    }
}
