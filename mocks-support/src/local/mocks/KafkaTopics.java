package local.mocks;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Dictionary;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.osgi.service.cm.ManagedService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Creates Kafka topics that do not exist yet, configured by etc/local.kafka.cfg (PID local.kafka):
 *
 *   bootstrap.servers = localhost:9092      the broker (any other key: an AdminClient property,
 *   topics = etc/kafka-topics.conf          e.g. security.protocol or sasl.*); topics: the file of topics
 *
 * The topics file has one line per topic, with # comment lines:
 *
 *   create topic <name> [partitions=<n>] [replication-factor=<n>] [<topic config>=<value> ...]
 *
 * Any other property is a topic config (retention.ms, cleanup.policy, ...), checked by the broker.
 * Without partitions or replication-factor the broker's defaults apply. Topics that exist are left as
 * they are. The file is applied at start, again whenever it or local.kafka.cfg changes, and every 30
 * seconds while the broker cannot be reached. Without etc/local.kafka.cfg nothing is done. The Kafka
 * client (bundle kafka-clients) is called by reflection, so this bundle builds and runs without it.
 */
final class KafkaTopics implements ManagedService {

    static final String PID = "local.kafka";
    private static final Logger LOG = LoggerFactory.getLogger(KafkaTopics.class);
    private static final String ADMIN = "org.apache.kafka.clients.admin.";
    private static final long CHECK_MS = 5_000;
    private static final long RETRY_MS = 30_000;
    private static final long TIMEOUT_S = 15;
    private static final Set<String> RESERVED = Set.of("topics");

    private final ClassLoader loader = KafkaTopics.class.getClassLoader();
    private Worker worker;

    @Override
    public synchronized void updated(Dictionary<String, ?> config) {
        stop();
        if (config == null) {
            return; // no etc/local.kafka.cfg: Kafka is not used
        }
        Properties client = new Properties();
        String topics = null;
        for (Enumeration<String> keys = config.keys(); keys.hasMoreElements(); ) {
            String key = keys.nextElement();
            Object value = config.get(key);
            if (key.equals("topics")) {
                topics = value == null ? null : value.toString().trim();
            } else if (!RESERVED.contains(key) && !key.startsWith("service.") && !key.startsWith("felix.")
                    && !key.startsWith("component.") && value != null) {
                client.put(key, value.toString().trim());
            }
        }
        if (topics == null || topics.isEmpty()) {
            LOG.info("Kafka: no 'topics' file in etc/local.kafka.cfg, no topics are created");
            return;
        }
        if (client.getProperty("bootstrap.servers", "").isEmpty()) {
            LOG.error("Kafka topics not created: 'bootstrap.servers' is missing in etc/local.kafka.cfg");
            return;
        }
        client.putIfAbsent("client.id", "equinox-kafka-topics");
        client.putIfAbsent("request.timeout.ms", "5000");
        client.putIfAbsent("default.api.timeout.ms", "10000");
        worker = new Worker(Paths.get(topics), client);
        worker.start();
    }

    synchronized void stop() {
        if (worker != null) {
            worker.stop();
            worker = null;
        }
    }

    private final class Worker {
        private final Path file;
        private final Properties client;
        private final String servers;
        private volatile boolean running = true;
        private Thread thread;

        Worker(Path file, Properties client) {
            this.file = file;
            this.client = client;
            this.servers = client.getProperty("bootstrap.servers");
        }

        void start() {
            thread = new Thread(this::run, "kafka-topics");
            thread.setDaemon(true);
            thread.start();
        }

        void stop() {
            running = false;
            thread.interrupt();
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
                            LOG.warn("Kafka topics not created yet, retrying every {} s: {}", RETRY_MS / 1000, e.getMessage());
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

        /** Creates the missing topics; a wrong line is logged and skipped, an unreachable broker throws NotConnected. */
        private void apply() throws NotConnected {
            if (!Files.isRegularFile(file)) {
                LOG.warn("Kafka topics: file {} not found", file.toAbsolutePath());
                return;
            }
            List<String> lines;
            try {
                lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            } catch (Exception e) {
                LOG.error("Kafka topics: cannot read {}: {}", file.toAbsolutePath(), e.toString());
                return;
            }
            // lines are checked before the broker is asked, so a wrong line always says what is wrong;
            // they are logged once the broker answers, not at every retry
            Map<Integer, Object> parsed = new LinkedHashMap<>();
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i).trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                try {
                    parsed.put(i + 1, Topic.parse(line));
                } catch (IllegalArgumentException e) {
                    parsed.put(i + 1, line + " (" + e.getMessage() + ")");
                }
            }
            if (parsed.isEmpty()) {
                LOG.info("Kafka topics: {} lists no topics", file);
                return;
            }

            Thread current = Thread.currentThread();
            ClassLoader previous = current.getContextClassLoader();
            Object admin = null;
            Class<?> adminType = null;
            int created = 0, existing = 0, failed = 0;
            try {
                adminType = adminType();
                // Kafka loads configured classes (serializers, metric reporters) through the context class loader
                current.setContextClassLoader(adminType.getClassLoader());
                admin = adminType.getMethod("create", Properties.class).invoke(null, client);
                Set<?> names;
                try {
                    names = (Set<?>) get(call(call(admin, adminType, "listTopics"), "names"));
                } catch (Exception e) {
                    throw new NotConnected("cannot reach the Kafka broker at " + servers + ": " + rootMessage(e));
                }
                for (Map.Entry<Integer, Object> entry : parsed.entrySet()) {
                    if (!(entry.getValue() instanceof Topic t)) {
                        failed++;
                        LOG.error("Kafka topics: {} line {} failed: {}", file, entry.getKey(), entry.getValue());
                        continue;
                    }
                    if (names.contains(t.name)) {
                        existing++;
                        LOG.debug("Kafka: topic exists already: {}", t.name);
                        continue;
                    }
                    try {
                        Object newTopic = loader.loadClass(ADMIN + "NewTopic")
                                .getConstructor(String.class, Optional.class, Optional.class)
                                .newInstance(t.name, t.partitions, t.replication);
                        newTopic.getClass().getMethod("configs", Map.class).invoke(newTopic, t.configs);
                        Method create = adminType.getMethod("createTopics", Collection.class);
                        Object result = create.invoke(admin, List.of(newTopic));
                        get(call(result, "all"));
                        created++;
                        LOG.info("Kafka: created topic {}{}", t.name, t.describe());
                    } catch (Exception e) {
                        Throwable cause = root(e);
                        if (cause.getClass().getSimpleName().equals("TopicExistsException")) {
                            existing++;
                        } else {
                            failed++;
                            LOG.error("Kafka topics: {} line {} failed: {} ({})", file, entry.getKey(), t.line, rootMessage(e));
                        }
                    }
                }
            } catch (NotConnected e) {
                throw e;
            } catch (Exception e) {
                throw new NotConnected(rootMessage(e));
            } finally {
                if (admin != null) {
                    try {
                        adminType.getMethod("close", Duration.class).invoke(admin, Duration.ofSeconds(5));
                    } catch (Exception ignored) {
                        // closing only
                    }
                }
                current.setContextClassLoader(previous);
            }
            LOG.info("Kafka topics on {} from {}: {} created, {} existed already, {} failed", servers, file, created, existing, failed);
        }
    }

    private Class<?> adminType() throws NotConnected {
        try {
            return loader.loadClass(ADMIN + "Admin");
        } catch (ClassNotFoundException e) {
            throw new NotConnected("the Kafka client (bundle kafka-clients) is not installed");
        }
    }

    /** One line: create topic <name> [partitions=<n>] [replication-factor=<n>] [<config>=<value> ...]. */
    record Topic(String line, String name, Optional<Integer> partitions, Optional<Short> replication,
            Map<String, String> configs) {

        static Topic parse(String line) {
            String[] words = line.split("\\s+", 4);
            if (words.length < 2 || !words[0].equalsIgnoreCase("create") || !words[1].equalsIgnoreCase("topic")) {
                throw new IllegalArgumentException("not supported: only 'create topic <name> [properties]'");
            }
            if (words.length < 3) {
                throw new IllegalArgumentException("topic name is missing");
            }
            String name = words[2];
            if (!name.matches("[a-zA-Z0-9._-]{1,249}") || name.equals(".") || name.equals("..")) {
                throw new IllegalArgumentException("'" + name + "' is not a valid topic name (letters, digits, '.', '_', '-'; at most 249)");
            }
            Optional<Integer> partitions = Optional.empty();
            Optional<Short> replication = Optional.empty();
            Map<String, String> configs = new LinkedHashMap<>();
            for (Map.Entry<String, String> p : EmsObjects.props(words.length > 3 ? words[3] : "").entrySet()) {
                String key = p.getKey().toLowerCase(Locale.ROOT);
                String value = p.getValue();
                if (value == null || value.isEmpty()) {
                    throw new IllegalArgumentException("'" + key + "' needs a value: " + key + "=...");
                }
                switch (key) {
                    case "partitions" -> partitions = Optional.of(positive(key, value));
                    case "replication-factor", "replication.factor" -> {
                        int r = positive(key, value);
                        if (r > Short.MAX_VALUE) {
                            throw new IllegalArgumentException("'" + key + "' is too large");
                        }
                        replication = Optional.of((short) r);
                    }
                    default -> configs.put(key, value);
                }
            }
            return new Topic(line, name, partitions, replication, configs);
        }

        private static int positive(String key, String value) {
            try {
                int n = Integer.parseInt(value.trim());
                if (n > 0) {
                    return n;
                }
            } catch (NumberFormatException ignored) {
                // reported below
            }
            throw new IllegalArgumentException("'" + key + "' must be a whole number above 0, not '" + value + "'");
        }

        String describe() {
            List<String> l = new ArrayList<>();
            partitions.ifPresent(p -> l.add("partitions=" + p));
            replication.ifPresent(r -> l.add("replication-factor=" + r));
            configs.forEach((k, v) -> l.add(k + "=" + v));
            return l.isEmpty() ? "" : " (" + String.join(",", l) + ")";
        }
    }

    // ---- reflection

    private static Object call(Object target, String method) throws Exception {
        return call(target, target.getClass(), method);
    }

    /** Calls a no-argument method looked up on a public type (implementation classes may not be public). */
    private static Object call(Object target, Class<?> type, String method) throws Exception {
        try {
            return type.getMethod(method).invoke(target);
        } catch (InvocationTargetException e) {
            throw e.getCause() instanceof Exception ex ? ex : e;
        }
    }

    /** KafkaFuture.get with a timeout. */
    private Object get(Object future) throws Exception {
        Method get = loader.loadClass("org.apache.kafka.common.KafkaFuture").getMethod("get", long.class, TimeUnit.class);
        try {
            return get.invoke(future, TIMEOUT_S, TimeUnit.SECONDS);
        } catch (InvocationTargetException e) {
            throw e.getCause() instanceof Exception ex ? ex : e;
        }
    }

    private static Throwable root(Throwable t) {
        while ((t instanceof InvocationTargetException || t instanceof ExecutionException) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    private static String rootMessage(Throwable t) {
        Throwable r = root(t);
        return r.getMessage() != null ? r.getClass().getSimpleName() + ": " + r.getMessage() : r.toString();
    }

    private static final class NotConnected extends Exception {
        NotConnected(String message) {
            super(message, null, false, false);
        }
    }
}
