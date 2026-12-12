package local.mocks;

import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;

import org.apache.camel.Exchange;
import org.apache.camel.Message;
import org.apache.camel.util.json.JsonArray;
import org.apache.camel.util.json.JsonObject;
import org.apache.camel.util.json.Jsoner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * Bean "jmsMock": answers a JMS request (BW "JMS Request Reply") with a reply file chosen by rules on
 * the request's content.
 *
 * Method respond also answers HTTP requests (e.g. XML posted by BW's Send HTTP Request): conditions
 * "properties" then match HTTP headers and query parameters, "replyProperties" become response headers,
 * the reply file's .meta gives the HTTP status, and "noReply" has no effect. See
 * samples/http-xml/README.md.
 *
 * MockDir (relative to mocks.dir) is the queue's folder, e.g. ems/CUSTOMER.REQUEST. Its rules.json
 * (read on every request; optional) holds an array of rules, or {"namespaces": {...}, "rules": [...]}:
 *   {
 *     "description": "customer 42",                       free text, shown in the log
 *     "xpath":       "/getCustomer/id = '42'",            XPath on the body, true/non-empty = match
 *     "jmsType":     "getCustomer",                       request JMSType
 *     "method":      ["GET", "HEAD"],                     HTTP method (case ignored); HTTP only
 *     "properties":  {"operation": "get"},                request JMS properties / HTTP headers ("*" = present)
 *     "namespaces":  {"c": "http://example.com/customer"},  prefixes for this rule's xpath
 *     "reply":       "customer-42.xml",                   reply file in MockDir (extension optional)
 *     "replyProperties": {"status": "OK"},                JMS properties of the reply
 *     "delayMs":     2000,                                wait before replying
 *     "noReply":     true                                 send no reply at all
 *   }
 * jmsType, method and each properties value may be a list: the request's value must be one of them.
 * All conditions given must hold; the first matching rule wins. Without "namespaces" (neither in the
 * rule nor at the top of the file) namespaces are ignored: the XPath uses local names only, whatever
 * prefixes the request uses.
 *
 * No rule matches: the file named after the request's JMSType, else default.* (as bean "mock").
 * The reply file's .meta applies as for bean "mock"; the rule's replyProperties/delayMs/noReply come
 * on top. Sets MockKey, MockRule, MockFile, MockFound and, for no reply, MockNoReply=true.
 * Request properties are removed so the reply carries only those set by the mock.
 *
 * Method consume, for queues BW sends to without waiting for a reply ("JMS Send Message"): same rules
 * file and conditions, but the rules decide what happens to the message:
 *   "action":   "accept"   (default; also when no rule matches) the message is taken off the queue
 *               "reject"   the consumer fails: the message goes back to the queue and EMS delivers it again;
 *                          after "attempts" deliveries (default 3) it is taken off the queue and dropped
 *   "send":     {"to": "ORDER.ERRORS" or "queue:..."/"topic:...", "body": "error.xml", "jmsType": "...",
 *                "properties": {...}}   additionally send a message, e.g. an error notification; without
 *               "body" the received message is forwarded. Its JMSCorrelationID is the received message's
 *               JMSCorrelationID, else its JMSMessageID.
 *   "delayMs":  processing time before the action
 * consume sets MockOutcome (accept, reject, drop) and, for "send", the exchange property MockSendTo;
 * prepareSend then turns the message into the one to send (the route sends it).
 */
public class JmsMockResponder {

    private static final Logger LOG = LoggerFactory.getLogger(JmsMockResponder.class);
    static final String RULES_FILE = "rules.json";
    private static final String KEPT_HEADERS = "Camel*|Mock*|JMSType|JMSCorrelationID|JMSMessageID";

    private final MockSettings settings;
    private final MockResponder files;

    public JmsMockResponder(MockSettings settings, MockResponder files) {
        this.settings = settings;
        this.files = files;
    }

    public void respond(Exchange exchange) throws Exception {
        Message in = exchange.getMessage();
        Path dir = MockSettings.resolve(settings.mocksDir, in.getHeader("MockDir", String.class));
        String jmsType = in.getHeader("JMSType", String.class);
        Match match = find(dir, in);
        JsonObject rule = match != null ? match.rule : null;
        String ruleName = match != null ? match.name : null;

        String key;
        if (rule != null && rule.get("reply") != null) {
            key = rule.get("reply").toString();
            if (MockFiles.findExact(dir, MockFiles.sanitize(key)) == null) {
                LOG.warn("Reply file '{}' of {} not found in {}: using the default reply", key, ruleName, dir);
            }
        } else if (rule != null) {
            key = "default";
        } else {
            key = jmsType == null || jmsType.isBlank() ? "default" : jmsType;
        }
        LOG.info("Mock rules {}: {} -> {}", dir.getFileName(), rule != null ? ruleName : "no rule matched", key);

        // the reply carries only the properties the mock sets; JMSType and the IDs stay for templates,
        // Mock* (MockDir) for the lookup
        in.removeHeaders("*", KEPT_HEADERS.split("\\|"));
        in.setHeader("MockKey", key);
        in.setHeader("MockRule", rule != null ? ruleName : "none");
        files.respond(exchange);

        if (rule != null) {
            if (rule.get("replyProperties") instanceof Map<?, ?> props) {
                for (Map.Entry<?, ?> e : props.entrySet()) {
                    in.setHeader(e.getKey().toString(), e.getValue() == null ? null : e.getValue().toString());
                }
            }
            if (Boolean.parseBoolean(String.valueOf(rule.get("noReply")))) {
                in.setHeader("MockNoReply", "true");
            }
            if (rule.get("delayMs") != null) {
                Thread.sleep(Long.parseLong(rule.get("delayMs").toString().trim()));
            }
        }
    }

    public void consume(Exchange exchange) throws Exception {
        Message in = exchange.getMessage();
        Path dir = MockSettings.resolve(settings.mocksDir, in.getHeader("MockDir", String.class));
        Match match = find(dir, in);
        JsonObject rule = match != null ? match.rule : new JsonObject();
        String ruleName = match != null ? match.name : "no rule matched";

        String action = rule.get("action") != null ? rule.get("action").toString() : "accept";
        if (!action.equals("accept") && !action.equals("reject")) {
            LOG.warn("Unknown action '{}' in {}: accepting the message", action, ruleName);
            action = "accept";
        }
        String outcome = action;
        String detail = "";
        if (action.equals("reject")) {
            int attempts = rule.get("attempts") != null ? Integer.parseInt(rule.get("attempts").toString().trim()) : 3;
            Integer delivery = in.getHeader("JMSXDeliveryCount", Integer.class);
            int n = delivery != null ? delivery : 1;
            detail = " (delivery " + n + " of " + attempts + ")";
            if (n >= attempts) {
                outcome = "drop";
                detail = " (delivery " + n + " of " + attempts + ": dropped)";
            }
        }
        if (rule.get("delayMs") != null) {
            Thread.sleep(Long.parseLong(rule.get("delayMs").toString().trim()));
        }
        String sendTo = null;
        if (rule.get("send") instanceof JsonObject send && !outcome.equals("reject")) {
            Object to = send.get("to");
            if (to == null || to.toString().isBlank()) {
                LOG.warn("'send' without 'to' in {}: nothing sent", ruleName);
            } else {
                sendTo = to.toString().matches("(queue|topic):.*") ? to.toString() : "queue:" + to;
                exchange.setProperty("MockSendTo", sendTo);
                exchange.setProperty("MockSend", send);
            }
        }
        in.setHeader("MockOutcome", outcome);
        in.setHeader("MockRule", ruleName);
        LOG.info("Mock rules {}: {} -> {}{}{}", dir.getFileName(), ruleName, outcome, detail,
                sendTo != null ? ", send to " + sendTo : "");
    }

    public void prepareSend(Exchange exchange) throws Exception {
        Message in = exchange.getMessage();
        JsonObject send = exchange.getProperty("MockSend", JsonObject.class);
        Path dir = MockSettings.resolve(settings.mocksDir, in.getHeader("MockDir", String.class));
        String correlation = in.getHeader("JMSCorrelationID", String.class);
        if (correlation == null || correlation.isBlank()) {
            correlation = in.getHeader("JMSMessageID", String.class);
        }
        in.removeHeaders("*", KEPT_HEADERS.split("\\|"));
        if (send.get("body") != null) {
            String key = send.get("body").toString();
            if (MockFiles.findExact(dir, MockFiles.sanitize(key)) == null) {
                LOG.warn("Body file '{}' to send not found in {}: using default.*", key, dir);
            }
            in.setHeader("MockKey", key);
            files.respond(exchange);
        }
        in.removeHeaders("JMSType|JMSMessageID");
        in.setHeader("JMSCorrelationID", correlation);
        if (send.get("jmsType") != null) {
            in.setHeader("JMSType", send.get("jmsType").toString());
        }
        if (send.get("properties") instanceof Map<?, ?> props) {
            for (Map.Entry<?, ?> e : props.entrySet()) {
                in.setHeader(e.getKey().toString(), e.getValue() == null ? null : e.getValue().toString());
            }
        }
    }

    private record Match(JsonObject rule, String name) {
    }

    /** The first rule in dir/rules.json that matches the message, or null. */
    private static Match find(Path dir, Message in) {
        Path rulesFile = dir.resolve(RULES_FILE);
        if (!Files.isRegularFile(rulesFile)) {
            return null;
        }
        Rules rules = Rules.load(rulesFile);
        if (rules == null) {
            return null;
        }
        Request request = new Request(in.getBody(String.class), in.getHeader("JMSType", String.class), in.getHeaders());
        for (int i = 0; i < rules.list.size(); i++) {
            JsonObject r = rules.list.get(i);
            String name = RULES_FILE + " #" + (i + 1) + (r.get("description") != null ? " (" + r.get("description") + ")" : "");
            if (matches(r, rules.namespaces, request, name)) {
                return new Match(r, name);
            }
        }
        return null;
    }

    private static boolean matches(JsonObject rule, Map<String, String> fileNamespaces, Request request, String name) {
        Object type = rule.get("jmsType");
        if (type != null && !oneOf(type, request.jmsType, false)) {
            return false;
        }
        Object method = rule.get("method");
        if (method != null) {
            Object actual = request.headers.get(Exchange.HTTP_METHOD);
            if (!oneOf(method, actual == null ? null : actual.toString(), true)) {
                return false;
            }
        }
        if (rule.get("properties") instanceof Map<?, ?> props) {
            for (Map.Entry<?, ?> e : props.entrySet()) {
                Object actual = request.headers.get(e.getKey().toString());
                Object expected = e.getValue();
                if (actual == null ? expected != null : !oneOf(expected, actual.toString(), false)) {
                    return false;
                }
            }
        }
        Object xpath = rule.get("xpath");
        if (xpath != null) {
            Map<String, String> ns = new LinkedHashMap<>(fileNamespaces);
            if (rule.get("namespaces") instanceof Map<?, ?> m) {
                m.forEach((k, v) -> ns.put(k.toString(), String.valueOf(v)));
            }
            Document doc = request.document(!ns.isEmpty());
            if (doc == null) {
                return false;
            }
            try {
                XPath xp = XPathFactory.newDefaultInstance().newXPath();
                if (!ns.isEmpty()) {
                    xp.setNamespaceContext(new Prefixes(ns));
                }
                return (Boolean) xp.evaluate(xpath.toString(), doc, XPathConstants.BOOLEAN);
            } catch (Exception e) {
                LOG.warn("Skipping {}: bad xpath '{}': {}", name, xpath, rootMessage(e));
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

    /** The rules of one rules.json and the namespace prefixes declared for all of them. */
    private static final class Rules {
        final List<JsonObject> list = new ArrayList<>();
        final Map<String, String> namespaces = new LinkedHashMap<>();

        static Rules load(Path file) {
            Object parsed;
            try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                parsed = Jsoner.deserialize(r);
            } catch (Exception e) {
                LOG.warn("Ignoring invalid {}: {}", file, e.getMessage());
                return null;
            }
            Rules rules = new Rules();
            Object list = parsed;
            if (parsed instanceof JsonObject top) {
                if (top.get("namespaces") instanceof Map<?, ?> m) {
                    m.forEach((k, v) -> rules.namespaces.put(k.toString(), String.valueOf(v)));
                }
                list = top.containsKey("rules") ? top.get("rules") : new JsonArray(List.of(top));
            }
            if (list instanceof List<?> l) {
                for (Object o : l) {
                    if (o instanceof JsonObject rule) {
                        rules.list.add(rule);
                    }
                }
            }
            return rules;
        }
    }

    /** The request, with its body parsed at most once per namespace mode. */
    /**
     * Whether actual is the expected value or, for a list, one of its values. "*" matches any value;
     * a missing actual value matches nothing.
     */
    private static boolean oneOf(Object expected, String actual, boolean ignoreCase) {
        if (actual == null) {
            return false;
        }
        if (expected instanceof List<?> values) {
            for (Object v : values) {
                if (oneOf(v, actual, ignoreCase)) {
                    return true;
                }
            }
            return false;
        }
        String e = String.valueOf(expected);
        return "*".equals(e) || (ignoreCase ? e.equalsIgnoreCase(actual) : e.equals(actual));
    }

    private static final class Request {
        final String body;
        final String jmsType;
        final Map<String, Object> headers;
        private Document aware, local;
        private boolean failed;

        Request(String body, String jmsType, Map<String, Object> headers) {
            this.body = body;
            this.jmsType = jmsType;
            this.headers = headers;
        }

        Document document(boolean namespaceAware) {
            if (failed || body == null || body.isBlank()) {
                return null;
            }
            try {
                if (namespaceAware) {
                    if (aware == null) {
                        aware = parse();
                    }
                    return aware;
                }
                if (local == null) {
                    local = parse();
                    stripNamespaces(local, local.getDocumentElement());
                }
                return local;
            } catch (Exception e) {
                LOG.debug("Request body is not XML, xpath rules do not match: {}", e.getMessage());
                failed = true;
                return null;
            }
        }

        private Document parse() throws Exception {
            DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
            f.setNamespaceAware(true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            return f.newDocumentBuilder().parse(new InputSource(new StringReader(body)));
        }

        /** Renames every element and attribute to its local name and drops xmlns declarations. */
        private static void stripNamespaces(Document doc, Node node) {
            if (node.getNodeType() != Node.ELEMENT_NODE) {
                return;
            }
            Element el = (Element) node;
            NamedNodeMap attrs = el.getAttributes();
            List<Attr> list = new ArrayList<>();
            for (int i = 0; i < attrs.getLength(); i++) {
                list.add((Attr) attrs.item(i));
            }
            for (Attr a : list) {
                if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(a.getNamespaceURI())) {
                    el.removeAttributeNode(a);
                } else if (a.getNamespaceURI() != null && !el.hasAttribute(a.getLocalName())) {
                    doc.renameNode(a, null, a.getLocalName());
                }
            }
            Node renamed = doc.renameNode(el, null, el.getLocalName() != null ? el.getLocalName() : el.getNodeName());
            NodeList children = renamed.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                stripNamespaces(doc, children.item(i));
            }
        }
    }

    private static final class Prefixes implements NamespaceContext {
        private final Map<String, String> map;

        Prefixes(Map<String, String> map) {
            this.map = map;
        }

        @Override
        public String getNamespaceURI(String prefix) {
            return map.getOrDefault(prefix, XMLConstants.NULL_NS_URI);
        }

        @Override
        public String getPrefix(String uri) {
            return map.entrySet().stream().filter(e -> e.getValue().equals(uri)).map(Map.Entry::getKey).findFirst().orElse(null);
        }

        @Override
        public Iterator<String> getPrefixes(String uri) {
            return map.entrySet().stream().filter(e -> e.getValue().equals(uri)).map(Map.Entry::getKey).iterator();
        }
    }
}
