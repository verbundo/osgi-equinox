package local.mocks;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.apache.camel.Message;

/** Helpers for the mock beans (kept out of the beans so Camel's bean binding only sees their one public method). */
final class MockFiles {

    private MockFiles() {
    }

    /** Removes all headers except Camel's own (which carry the HTTP status, method, ...). */
    static void clearRequestHeaders(Message in) {
        in.removeHeaders("*", "Camel*");
    }

    /** Exact file, then file with any extension, then default.* walking up to the base folder. */
    static Path find(Path base, String key) throws IOException {
        Path baseAbs = base.toAbsolutePath().normalize();
        if (!key.isEmpty()) {
            Path exact = baseAbs.resolve(key).normalize();
            if (!exact.startsWith(baseAbs)) {
                return null;
            }
            if (Files.isRegularFile(exact)) {
                return exact;
            }
            Path withExt = withAnyExtension(exact.getParent(), exact.getFileName().toString());
            if (withExt != null) {
                return withExt;
            }
        }
        Path dir = key.isEmpty() ? baseAbs : baseAbs.resolve(key).normalize().getParent();
        while (dir != null && dir.startsWith(baseAbs)) {
            Path def = withAnyExtension(dir, "default");
            if (def != null) {
                return def;
            }
            dir = dir.getParent();
        }
        return null;
    }

    /** The file named by the key, exactly or with any extension; null if there is none (no default). */
    static Path findExact(Path base, String key) throws IOException {
        if (key.isEmpty()) {
            return null;
        }
        Path baseAbs = base.toAbsolutePath().normalize();
        Path exact = baseAbs.resolve(key).normalize();
        if (!exact.startsWith(baseAbs)) {
            return null;
        }
        return Files.isRegularFile(exact) ? exact : withAnyExtension(exact.getParent(), exact.getFileName().toString());
    }

    private static Path withAnyExtension(Path dir, String name) throws IOException {
        if (dir == null || !Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString();
                        return n.startsWith(name + ".") && !n.endsWith(".meta")
                                && n.indexOf('.', name.length() + 1) < 0;
                    })
                    .sorted()
                    .findFirst().orElse(null);
        }
    }

    /** Keeps keys inside the mocks folder and turns characters that are not allowed in file names into '_'. */
    static String sanitize(String key) {
        if (key == null) {
            return "";
        }
        String k = key.trim().replace('\\', '/');
        int q = k.indexOf('?');
        if (q >= 0) {
            k = k.substring(0, q);
        }
        k = k.replaceAll("[:*\"<>|]", "_").replaceAll("/+", "/");
        while (k.startsWith("/")) {
            k = k.substring(1);
        }
        while (k.endsWith("/")) {
            k = k.substring(0, k.length() - 1);
        }
        return k.replace("..", "_");
    }

    static String contentType(Path file) {
        String n = file.getFileName().toString().toLowerCase();
        if (n.endsWith(".json")) return "application/json; charset=UTF-8";
        if (n.endsWith(".xml") || n.endsWith(".wsdl") || n.endsWith(".xsd")) return "text/xml; charset=UTF-8";
        if (n.endsWith(".html") || n.endsWith(".htm")) return "text/html; charset=UTF-8";
        if (n.endsWith(".csv")) return "text/csv; charset=UTF-8";
        if (n.endsWith(".txt")) return "text/plain; charset=UTF-8";
        if (n.endsWith(".pdf")) return "application/pdf";
        return "application/octet-stream";
    }

    static boolean isText(String contentType) {
        String c = contentType.toLowerCase();
        return c.startsWith("text/") || c.contains("json") || c.contains("xml");
    }
}
