package local.mocks;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import org.apache.camel.Exchange;
import org.apache.camel.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bean "mock": answers a request with a response file.
 *
 * Headers read:
 *   MockDir  folder of the response files, relative to mocks.dir (default: mocks.dir itself)
 *   MockKey  file to answer with, relative to MockDir, with or without extension
 *            (e.g. "GET/api/customers/42" finds GET/api/customers/42.json)
 * If no file matches, the nearest "default.*" file in the key's folder or a parent folder (up to
 * MockDir) is used; if there is none, the answer is HTTP 404 / an error text.
 *
 * Optional sidecar "<response file>.meta" (properties):
 *   status=404                HTTP status (HTTP routes only)
 *   contentType=text/plain    instead of the type derived from the extension
 *   header.<Name>=value       extra response header
 *   delayMs=500               wait before answering
 *   template=true             evaluate the file as Camel Simple template (${header.x}, ${body}, ...)
 *
 * For HTTP requests the request headers are removed, so only the response headers are sent back.
 * For other requests (e.g. JMS) the headers MockFile (file used) and MockFound (true/false) are set.
 */
public class MockResponder {

    private static final Logger LOG = LoggerFactory.getLogger(MockResponder.class);
    private final MockSettings settings;

    public MockResponder(MockSettings settings) {
        this.settings = settings;
    }

    public void respond(Exchange exchange) throws Exception {
        Message in = exchange.getMessage();
        Path base = MockSettings.resolve(settings.mocksDir, in.getHeader("MockDir", String.class));
        String key = MockFiles.sanitize(in.getHeader("MockKey", String.class));
        boolean http = in.getHeader(Exchange.HTTP_METHOD) != null;

        Path file = MockFiles.find(base, key);
        if (file == null) {
            String msg = "No mock response for key '" + key + "' in " + base;
            LOG.warn(msg);
            if (!http) {
                in.setHeader("MockFound", false);
            }
            in.setBody(msg);
            if (http) {
                MockFiles.clearRequestHeaders(in);
                in.setHeader(Exchange.HTTP_RESPONSE_CODE, 404);
                in.setHeader(Exchange.CONTENT_TYPE, "text/plain; charset=UTF-8");
            }
            return;
        }

        Properties meta = new Properties();
        Path metaFile = file.resolveSibling(file.getFileName() + ".meta");
        if (Files.isRegularFile(metaFile)) {
            try (Reader r = Files.newBufferedReader(metaFile, StandardCharsets.UTF_8)) {
                meta.load(r);
            }
        }

        String contentType = meta.getProperty("contentType", MockFiles.contentType(file));
        Object body;
        if (Boolean.parseBoolean(meta.getProperty("template", "false"))) {
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            body = exchange.getContext().resolveLanguage("simple").createExpression(text).evaluate(exchange, String.class);
        } else if (MockFiles.isText(contentType)) {
            body = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        } else {
            body = Files.readAllBytes(file);
        }

        String delay = meta.getProperty("delayMs");
        if (delay != null) {
            Thread.sleep(Long.parseLong(delay.trim()));
        }

        if (http) {
            // otherwise the request headers (and our Mock* headers) are sent back in the HTTP response;
            // done after the template was evaluated, so templates can still use request headers
            MockFiles.clearRequestHeaders(in);
        }
        in.setBody(body);
        String used = settings.mocksDir.toAbsolutePath().relativize(file.toAbsolutePath()).toString();
        LOG.debug("Mock response {} for key '{}'", used, key);
        if (!http) {
            in.setHeader("MockFound", true);
            in.setHeader("MockFile", used);
        } else {
            in.setHeader(Exchange.HTTP_RESPONSE_CODE, Integer.parseInt(meta.getProperty("status", "200").trim()));
            in.setHeader(Exchange.CONTENT_TYPE, contentType);
        }
        for (Map.Entry<Object, Object> e : meta.entrySet()) {
            String k = e.getKey().toString();
            if (k.startsWith("header.")) {
                in.setHeader(k.substring("header.".length()), e.getValue().toString());
            }
        }
    }
}
