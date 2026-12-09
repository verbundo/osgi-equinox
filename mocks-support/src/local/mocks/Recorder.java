package local.mocks;

import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.camel.Exchange;
import org.apache.camel.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bean "recorder": writes the current message (what the system under test sent) to a file, so tests
 * can check it. Call it before "mock" replaces the body.
 *
 * File: <recordings.dir>/<MockRecordDir or route id>/<yyyyMMdd-HHmmss-SSS>_<seq>.txt
 * Content: "# key: value" lines (route, endpoint, time), then the headers as "Name: value",
 * an empty line, and the body unchanged.
 */
public class Recorder {

    private static final Logger LOG = LoggerFactory.getLogger(Recorder.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private final AtomicLong seq = new AtomicLong();
    private final MockSettings settings;

    public Recorder(MockSettings settings) {
        this.settings = settings;
    }

    public void record(Exchange exchange) throws Exception {
        Message in = exchange.getMessage();
        // connection checks of the mock JDBC driver (getConnection, isValid) are not requests worth recording
        if (in.getHeader("X-Jdbc-Mock-Ping") != null) {
            return;
        }
        // read the body once as text and put it back, so it can still be used after recording
        String body = in.getBody(String.class);
        in.setBody(body);

        String routeId = exchange.getFromRouteId() != null ? exchange.getFromRouteId() : "unknown";
        String sub = in.getHeader("MockRecordDir", String.class);
        Path dir = MockSettings.resolve(settings.recordingsDir, sub != null ? sub : routeId);
        Files.createDirectories(dir);
        LocalDateTime now = LocalDateTime.now();
        Path file = dir.resolve(TS.format(now) + "_" + String.format("%06d", seq.incrementAndGet()) + ".txt");

        try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            w.write("# route: " + routeId + "\n");
            w.write("# endpoint: " + (exchange.getFromEndpoint() != null ? exchange.getFromEndpoint().getEndpointUri() : "") + "\n");
            w.write("# time: " + now + "\n");
            for (Map.Entry<String, Object> h : new TreeMap<>(in.getHeaders()).entrySet()) {
                // skip transport internals (netty channel objects, ...) and empty values
                if (h.getValue() == null || h.getKey().startsWith("CamelNetty") || h.getKey().startsWith("CamelJms")
                        || h.getKey().startsWith("Mock")) {
                    continue;
                }
                w.write(h.getKey() + ": " + String.valueOf(h.getValue()).replace("\r", "\\r").replace("\n", "\\n") + "\n");
            }
            w.write("\n");
            if (body != null) {
                w.write(body);
            }
        }
        in.setHeader("MockRecording", file.toString());
        LOG.debug("Recorded {} to {}", routeId, file);
    }
}
