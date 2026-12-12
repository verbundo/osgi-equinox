import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Sets up this project after a git clone: downloads the third-party bundles listed in plugins.lock
 * into plugins/, builds the project's own bundles and the JDBC mock driver, and installs the chosen
 * features (mocks from samples/) into routes/, mocks/ and etc/. Needs a JDK 25.
 *
 * Usage (run from the project folder):
 *   java Bootstrap.java [command] [options]
 *
 * Commands:
 *   install   download the missing bundles, build, then install the features (default)
 *   features  list the features and only install the chosen ones; nothing is downloaded or built
 *   download  only download the bundles from plugins.lock
 *   build     only build local.routes.deployer, local.mocks and jdbc-mock-driver
 *   check     report missing, changed and extra jars in plugins/; exit 1 if any
 *   package   install, then zip the ready-to-run folder into dist/equinox-mocks.zip (for machines without
 *             repository access); unzip it and run start.sh there
 *
 * Options:
 *   --repo <url>   Maven repository to download from (default https://repo1.maven.org/maven2,
 *                  or the BOOTSTRAP_REPO environment variable), e.g. a company Nexus or Artifactory mirror.
 *                  BOOTSTRAP_REPO_USER and BOOTSTRAP_REPO_PASSWORD, when set, are sent as basic authentication.
 *   --force        download and wrap again even when the jar is present
 *   --prune        delete jars in plugins/ that plugins.lock no longer lists (old versions after an upgrade)
 *   --features <a,b>  the features to install, saved in bootstrap.properties; "" for none
 *   --overwrite    replace changed copies of feature files in routes/ and mocks/ with the samples
 *
 * Features (samples/features.properties): groups of samples, e.g. rest, soap, jdbc, ems, mq. The chosen ones
 * are in bootstrap.properties (created at the first run, not in git). Their routes/, mocks/ and etc/ files are
 * copied into the Equinox folder; files of features no longer chosen are deleted, unless they were changed.
 * Copies you changed are kept: with --overwrite those in routes/ and mocks/ are replaced. Files in etc/ (server
 * addresses and other settings of this machine) are only created when missing, never replaced or deleted
 * once changed.
 *
 * Proxy: the operating system's proxy settings are used. To set one explicitly:
 *   java -Dhttps.proxyHost=proxy.example.com -Dhttps.proxyPort=8080 Bootstrap.java
 */
public class Bootstrap {

    static final Path ROOT = Path.of("").toAbsolutePath();
    static final Path PLUGINS = ROOT.resolve("plugins");
    static final Path LOCK = ROOT.resolve("plugins.lock");
    static final String LOCAL_PREFIX = "local.";

    /** A bundle from a Maven repository (group/artifact/version), or from a local file (local != null). */
    record Entry(String file, String group, String artifact, String version, String local, String sha256, boolean wrap,
                 String host) {
        String path() {
            return group.replace('.', '/') + "/" + artifact + "/" + version + "/" + artifact + "-" + version + ".jar";
        }
        String coords() { return local != null ? "file:" + local : group + ":" + artifact + ":" + version; }
        /** Name of the jar the bundle is made from, kept in the wrapped bundle's Bundle-Name. */
        String sourceName() { return local != null ? Path.of(local).getFileName().toString() : artifact + "-" + version + ".jar"; }
        Path localPath() { return ROOT.resolve(local); }
    }

    static String repo = env("BOOTSTRAP_REPO", "https://repo1.maven.org/maven2");
    static boolean force, prune, overwrite;
    static String featuresArg;

    public static void main(String[] args) throws Exception {
        if (System.getProperty("https.proxyHost") == null && System.getProperty("http.proxyHost") == null) {
            System.setProperty("java.net.useSystemProxies", "true");
        }
        String command = "install";
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--repo" -> repo = args[++i];
                case "--force" -> force = true;
                case "--prune" -> prune = true;
                case "--overwrite" -> overwrite = true;
                case "--features" -> featuresArg = args[++i];
                case "install", "download", "build", "check", "package", "features" -> command = args[i];
                case "-h", "--help", "help" -> { usage(); return; }
                default -> { System.err.println("Unknown argument: " + args[i]); usage(); System.exit(2); }
            }
        }
        repo = repo.replaceAll("/+$", "");
        if (!Files.isRegularFile(LOCK)) {
            System.err.println("plugins.lock not found in " + ROOT + ": run this from the project folder.");
            System.exit(2);
        }
        if (Runtime.version().feature() < 25) {
            System.err.println("Java 25 or newer is needed, this is Java " + Runtime.version());
            System.exit(2);
        }
        List<Entry> lock = readLock();
        switch (command) {
            case "install" -> { download(lock); build(); features(false); }
            case "download" -> download(lock);
            case "build" -> build();
            case "check" -> System.exit(check(lock) ? 0 : 1);
            case "package" -> { download(lock); build(); features(false); pack(); }
            case "features" -> features(true);
        }
    }

    static void usage() throws IOException {
        // Print the class comment.
        boolean in = false;
        for (String l : Files.readAllLines(ROOT.resolve("Bootstrap.java"))) {
            if (l.startsWith("/**")) { in = true; continue; }
            if (in && l.startsWith(" */")) break;
            if (in) System.out.println(l.replaceFirst("^ \\* ?", ""));
        }
    }

    static String env(String name, String def) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? def : v;
    }

    // ---------------------------------------------------------------- plugins.lock

    static List<Entry> readLock() throws IOException {
        List<Entry> out = new ArrayList<>();
        int n = 0;
        for (String line : Files.readAllLines(LOCK)) {
            n++;
            line = line.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] f = line.split("\\s+");
            boolean local = f.length >= 3 && f[1].startsWith("file:");
            String[] c = f.length >= 3 && !local ? f[1].split(":") : new String[0];
            boolean wrap = f.length == 4 && (f[3].equals("wrap") || f[3].matches("wrap:[\\w.]+"));
            if ((!local && c.length != 3) || f[2].length() != 64 || f.length > 4 || (f.length == 4 && !wrap)) {
                throw new IOException("plugins.lock line " + n
                        + ": expected '<file> <group:artifact:version> <sha256> [wrap|wrap:<host>]' or '<file> file:<path> <sha256> [wrap|wrap:<host>]'");
            }
            String host = wrap && f[3].startsWith("wrap:") ? f[3].substring(5) : null;
            out.add(local
                    ? new Entry(f[0], null, null, null, f[1].substring(5), f[2].toLowerCase(), wrap, host)
                    : new Entry(f[0], c[0], c[1], c[2], null, f[2].toLowerCase(), wrap, host));
        }
        return out;
    }

    // ---------------------------------------------------------------- download

    static void download(List<Entry> lock) throws Exception {
        Files.createDirectories(PLUGINS);
        List<Entry> todo = new ArrayList<>();
        for (Entry e : lock) {
            Path p = PLUGINS.resolve(e.file());
            if (!force && Files.exists(p) && (e.wrap() || e.sha256().equals(sha256(p)))) continue;
            if (e.local() != null) {
                installLocal(e);
            } else {
                todo.add(e);
            }
        }
        System.out.println("Bundles: " + lock.size() + " in plugins.lock, " + todo.size() + " to download from " + repo);

        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(20))
                .build();
        List<String> failed = Collections.synchronizedList(new ArrayList<>());
        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            List<Future<?>> jobs = new ArrayList<>();
            for (Entry e : todo) {
                jobs.add(pool.submit(() -> {
                    try {
                        fetch(http, e);
                        System.out.println("  " + (e.wrap() ? "wrapped    " : "downloaded ") + e.file());
                    } catch (Exception ex) {
                        failed.add(e.coords() + ": " + ex.getMessage());
                    }
                }));
            }
            for (Future<?> f : jobs) f.get();
        }
        if (!failed.isEmpty()) {
            System.err.println("Failed:");
            failed.forEach(f -> System.err.println("  " + f));
            System.exit(1);
        }
        extras(lock, prune);
    }

    /**
     * A bundle made from a jar in the project (e.g. a vendor client in thirdparties/ that is not in any public
     * repository). When the jar is not there, as on a machine without it, the bundle is skipped with a warning.
     */
    static void installLocal(Entry e) throws Exception {
        Path src = e.localPath();
        if (!Files.isRegularFile(src)) {
            System.out.println("  skipped    " + e.file() + " (" + e.local() + " not found)");
            return;
        }
        String sha = sha256(src);
        if (!sha.equals(e.sha256())) {
            throw new IOException(e.local() + ": SHA-256 " + sha + " differs from plugins.lock (" + e.sha256()
                    + "); if the jar was replaced on purpose, put the new checksum in plugins.lock");
        }
        Path target = PLUGINS.resolve(e.file());
        if (e.wrap()) {
            wrap(src, target, e.sourceName(), e.host());
        } else {
            Files.copy(src, target, StandardCopyOption.REPLACE_EXISTING);
        }
        System.out.println("  " + (e.wrap() ? "wrapped    " : "copied     ") + e.file() + " from " + e.local());
    }

    static void fetch(HttpClient http, Entry e) throws Exception {
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(repo + "/" + e.path()))
                .timeout(Duration.ofMinutes(5)).GET();
        String user = System.getenv("BOOTSTRAP_REPO_USER");
        if (user != null && !user.isBlank()) {
            String token = user + ":" + env("BOOTSTRAP_REPO_PASSWORD", "");
            rb.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(token.getBytes(StandardCharsets.UTF_8)));
        }
        Path part = PLUGINS.resolve(e.file() + ".part");
        try {
            HttpResponse<Path> r = http.send(rb.build(), HttpResponse.BodyHandlers.ofFile(part));
            if (r.statusCode() != 200) throw new IOException("HTTP " + r.statusCode() + " for " + r.uri());
            String sha = sha256(part);
            if (!sha.equals(e.sha256())) {
                throw new IOException("SHA-256 mismatch: expected " + e.sha256() + ", got " + sha);
            }
            Path target = PLUGINS.resolve(e.file());
            if (e.wrap()) {
                wrap(part, target, e.sourceName(), e.host());
            } else {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(part);
        }
    }

    /** Jars in plugins/ that are neither in plugins.lock nor built here. */
    static List<String> extras(List<Entry> lock, boolean delete) throws IOException {
        Set<String> known = new HashSet<>();
        lock.forEach(e -> known.add(e.file()));
        List<String> extra = new ArrayList<>();
        try (Stream<Path> s = Files.list(PLUGINS)) {
            for (Path p : s.sorted().toList()) {
                String n = p.getFileName().toString();
                if (!n.endsWith(".jar") || known.contains(n) || n.startsWith(LOCAL_PREFIX)) continue;
                extra.add(n);
                if (delete) Files.delete(p);
            }
        }
        if (!extra.isEmpty()) {
            System.out.println((delete ? "Deleted" : "Not in plugins.lock (delete with --prune)") + ":");
            extra.forEach(n -> System.out.println("  " + n));
        }
        return extra;
    }

    static String sha256(Path p) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(p)) {
            byte[] buf = new byte[65536];
            for (int r; (r = in.read(buf)) > 0; ) md.update(buf, 0, r);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    // ---------------------------------------------------------------- wrap

    static final Pattern CLASS_REF = Pattern.compile("(?:^|L|\\[)([a-zA-Z_$][\\w$]*(?:/[a-zA-Z_$][\\w$]*)+)[;<]?");

    /**
     * Turns a plain jar into an OSGi bundle, like Karaf's wrap: exports every package in the jar and imports
     * every other referenced package with resolution:=optional. The symbolic name and version come from the
     * target file name (<name>_<version>.jar). Same rules as local.routes.deployer.JarWrapTransformer.
     * With a host (wrap:<host> in plugins.lock) the bundle is a fragment of the bundle <host>: it shares the
     * host's class loader, for jars that add classes to a package of the host (split packages), and exports
     * only the packages the host does not.
     */
    static void wrap(Path in, Path out, String originalName, String host) throws Exception {
        String base = out.getFileName().toString().replaceFirst("\\.jar$", "");
        int us = base.indexOf('_');
        String bsn = base.substring(0, us), version = base.substring(us + 1);

        Set<String> own = new TreeSet<>(), refs = new TreeSet<>();
        Path tmp = out.resolveSibling(out.getFileName() + ".wrap");
        try (JarFile jf = new JarFile(in.toFile())) {
            for (JarEntry e : Collections.list(jf.entries())) {
                String n = e.getName();
                if (!n.endsWith(".class") || n.startsWith("META-INF/") || n.endsWith("module-info.class")) continue;
                int i = n.lastIndexOf('/');
                if (i > 0) own.add(n.substring(0, i).replace('/', '.'));
                ClassModel cm = ClassFile.of().parse(jf.getInputStream(e).readAllBytes());
                for (PoolEntry pe : cm.constantPool()) {
                    String s = pe instanceof ClassEntry ce ? ce.asInternalName()
                             : pe instanceof Utf8Entry u ? u.stringValue() : null;
                    if (s == null) continue;
                    Matcher m = CLASS_REF.matcher(s);
                    while (m.find()) {
                        String c = m.group(1);
                        int j = c.lastIndexOf('/');
                        if (j > 0) refs.add(c.substring(0, j).replace('/', '.'));
                    }
                }
            }
            refs.removeAll(own);
            refs.removeIf(p -> p.startsWith("java.") || !p.matches("[a-z][\\w$]*(\\.[a-zA-Z_][\\w$]*)+"));
            if (host != null) {
                Set<String> hostPackages = hostPackages(host);
                own.removeAll(hostPackages);
                refs.removeAll(hostPackages);
            }

            Manifest mf = new Manifest();
            Attributes at = mf.getMainAttributes();
            at.put(Attributes.Name.MANIFEST_VERSION, "1.0");
            at.putValue("Bundle-ManifestVersion", "2");
            at.putValue("Bundle-SymbolicName", bsn);
            at.putValue("Bundle-Version", version);
            at.putValue("Bundle-Name", "Wrap of " + originalName);
            if (host != null) {
                at.putValue("Fragment-Host", host);
            }
            at.putValue("Export-Package", String.join(",", own.stream().map(p -> p + ";version=\"" + version + "\"").toList()));
            if (!refs.isEmpty()) {
                at.putValue("Import-Package", String.join(",", refs.stream().map(p -> p + ";resolution:=optional").toList()));
            }
            try (JarOutputStream jo = new JarOutputStream(Files.newOutputStream(tmp), mf)) {
                for (JarEntry e : Collections.list(jf.entries())) {
                    String n = e.getName();
                    if (n.equalsIgnoreCase("META-INF/MANIFEST.MF") || n.matches("(?i)META-INF/[^/]+\\.(SF|RSA|DSA|EC)")) continue;
                    jo.putNextEntry(new JarEntry(n));
                    jf.getInputStream(e).transferTo(jo);
                    jo.closeEntry();
                }
            }
        }
        Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Packages exported by the bundle <host>_*.jar in plugins/ (it comes before its fragments in plugins.lock). */
    static Set<String> hostPackages(String host) throws IOException {
        Set<String> out = new TreeSet<>();
        try (var files = Files.list(PLUGINS)) {
            for (Path p : files.filter(f -> f.getFileName().toString().startsWith(host + "_")).toList()) {
                try (JarFile jf = new JarFile(p.toFile())) {
                    String exports = jf.getManifest() == null ? null : jf.getManifest().getMainAttributes().getValue("Export-Package");
                    if (exports != null) {
                        for (String part : exports.split(",(?=[a-zA-Z_])")) {
                            out.add(part.split(";")[0].trim());
                        }
                    }
                }
            }
        }
        if (out.isEmpty()) {
            throw new IOException("fragment host " + host + " not found in plugins/: list it before its fragments in plugins.lock");
        }
        return out;
    }

    // ---------------------------------------------------------------- build

    static void build() throws Exception {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        if (javac == null) {
            System.err.println("No Java compiler: run this with a JDK, not a JRE.");
            System.exit(2);
        }
        System.out.println("Building:");
        bundle(javac, "deployer", "local.routes.deployer_1.0.0.jar");
        bundle(javac, "mocks-support", "local.mocks_1.0.0.jar");

        // JDBC driver: Java 8 bytecode, no dependencies, so it loads in BW's JRE.
        Path dir = ROOT.resolve("jdbc-mock-driver"), classes = dir.resolve("target/classes");
        compile(javac, dir, classes, "8", null);
        copyTree(dir.resolve("resources"), classes);
        Manifest mf = new Manifest();
        mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        mf.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "local.jdbcmock.Sql");
        Path driver = dir.resolve("dist/jdbc-mock-driver.jar");
        jar(classes, mf, driver);
        System.out.println("  built " + ROOT.relativize(driver));
    }

    /** Builds an OSGi bundle from <dir>/src with <dir>/META-INF/MANIFEST.MF into plugins/<jarName>. */
    static void bundle(JavaCompiler javac, String dir, String jarName) throws Exception {
        Path d = ROOT.resolve(dir), classes = d.resolve("target/classes");
        List<String> cp = new ArrayList<>();
        try (Stream<Path> s = Files.list(PLUGINS)) {
            s.filter(p -> p.toString().endsWith(".jar") && !p.getFileName().toString().equals(jarName))
             .sorted().forEach(p -> cp.add(p.toString()));
        }
        compile(javac, d, classes, "25", String.join(java.io.File.pathSeparator, cp));
        Manifest mf;
        try (InputStream in = Files.newInputStream(d.resolve("META-INF/MANIFEST.MF"))) {
            mf = new Manifest(in);
        }
        jar(classes, mf, PLUGINS.resolve(jarName));
        System.out.println("  built plugins/" + jarName);
    }

    static void compile(JavaCompiler javac, Path dir, Path classes, String release, String classpath) throws Exception {
        deleteTree(dir.resolve("target"));
        Files.createDirectories(classes);
        List<String> args = new ArrayList<>(List.of("--release", release, "-encoding", "UTF-8", "-d", classes.toString()));
        if (release.equals("8")) args.add("-Xlint:-options");
        if (classpath != null) args.addAll(List.of("-cp", classpath));
        try (Stream<Path> s = Files.walk(dir.resolve("src"))) {
            s.filter(p -> p.toString().endsWith(".java")).sorted().forEach(p -> args.add(p.toString()));
        }
        int rc = javac.run(null, null, null, args.toArray(String[]::new));
        if (rc != 0) throw new IllegalStateException("Compilation of " + ROOT.relativize(dir) + " failed");
    }

    static void jar(Path classes, Manifest mf, Path out) throws IOException {
        Files.createDirectories(out.getParent());
        Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
        try (JarOutputStream jo = new JarOutputStream(Files.newOutputStream(tmp), mf);
             Stream<Path> s = Files.walk(classes)) {
            for (Path p : s.sorted().toList()) {
                if (p.equals(classes)) continue;
                String name = classes.relativize(p).toString().replace('\\', '/');
                if (Files.isDirectory(p)) {
                    jo.putNextEntry(new JarEntry(name + "/"));
                } else {
                    jo.putNextEntry(new JarEntry(name));
                    Files.copy(p, jo);
                }
                jo.closeEntry();
            }
        }
        Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
    }

    // ---------------------------------------------------------------- check

    static boolean check(List<Entry> lock) throws Exception {
        int ok = 0;
        List<String> problems = new ArrayList<>();
        for (Entry e : lock) {
            Path p = PLUGINS.resolve(e.file());
            if (!Files.exists(p)) {
                if (e.local() != null && !Files.isRegularFile(e.localPath())) {
                    System.out.println("  skipped  " + e.file() + " (" + e.local() + " not found)");
                    ok++;
                } else {
                    problems.add("missing  " + e.file());
                }
                continue;
            }
            if (e.wrap()) {
                String name;
                try (JarFile jf = new JarFile(p.toFile())) {
                    name = jf.getManifest() == null ? null : jf.getManifest().getMainAttributes().getValue("Bundle-Name");
                }
                if (!("Wrap of " + e.sourceName()).equals(name)) {
                    problems.add("changed  " + e.file() + " (not wrapped from " + e.coords() + ")");
                    continue;
                }
            } else if (!e.sha256().equals(sha256(p))) {
                problems.add("changed  " + e.file() + " (SHA-256 differs from " + e.coords() + ")");
                continue;
            }
            ok++;
        }
        for (String local : List.of("plugins/local.routes.deployer_1.0.0.jar", "plugins/local.mocks_1.0.0.jar",
                "jdbc-mock-driver/dist/jdbc-mock-driver.jar")) {
            if (!Files.exists(ROOT.resolve(local))) problems.add("not built " + local);
        }
        System.out.println(ok + " of " + lock.size() + " bundles match plugins.lock");
        problems.forEach(p -> System.out.println("  " + p));
        List<String> extra = extras(lock, false);
        return problems.isEmpty() && extra.isEmpty();
    }

    // ---------------------------------------------------------------- features

    static final Path CATALOGUE = ROOT.resolve("samples/features.properties");
    static final Path SETTINGS = ROOT.resolve("bootstrap.properties");
    /** Folders of the Equinox folder that features add files to. */
    static final List<String> FEATURE_DIRS = List.of("routes", "mocks", "etc");

    record Feature(String name, String description, List<String> samples, String requires, String missing,
                   String note) {}

    /** The features of samples/features.properties, in the order of the file. */
    static Map<String, Feature> readFeatures() throws IOException {
        Properties p = new Properties();
        try (var r = Files.newBufferedReader(CATALOGUE)) { p.load(r); }
        Map<String, Feature> out = new LinkedHashMap<>();
        for (String line : Files.readAllLines(CATALOGUE)) {
            Matcher m = Pattern.compile("^([\\w-]+)\\.samples\\s*[=:]").matcher(line);
            if (!m.find()) continue;
            String n = m.group(1);
            List<String> samples = split(p.getProperty(n + ".samples"));
            for (String sample : samples) {
                if (!Files.isDirectory(ROOT.resolve("samples").resolve(sample))) {
                    throw new IOException(CATALOGUE.getFileName() + ": feature " + n + ": no folder samples/" + sample);
                }
            }
            out.put(n, new Feature(n, p.getProperty(n + ".description", ""), samples, p.getProperty(n + ".requires"),
                    p.getProperty(n + ".missing"), p.getProperty(n + ".note")));
        }
        return out;
    }

    static List<String> split(String s) {
        if (s == null || s.isBlank()) return List.of();
        return Stream.of(s.split("[,\\s]+")).filter(x -> !x.isEmpty()).toList();
    }

    /** The chosen features: --features (then saved), else bootstrap.properties, created when missing. */
    static List<String> chosenFeatures(Map<String, Feature> all) throws IOException {
        List<String> chosen;
        if (featuresArg != null) {
            chosen = split(featuresArg);
        } else if (Files.isRegularFile(SETTINGS)) {
            Properties p = new Properties();
            try (var r = Files.newBufferedReader(SETTINGS)) { p.load(r); }
            chosen = split(p.getProperty("features"));
        } else {
            chosen = List.of();
        }
        List<String> unknown = chosen.stream().filter(f -> !all.containsKey(f)).toList();
        if (!unknown.isEmpty()) {
            System.err.println("Unknown feature(s): " + String.join(", ", unknown) + ". Known: "
                    + String.join(", ", all.keySet()) + " (samples/features.properties)");
            System.exit(2);
        }
        if (featuresArg != null || !Files.isRegularFile(SETTINGS)) saveFeatures(chosen, all);
        return chosen;
    }

    /** Writes the features line of bootstrap.properties, keeping the rest of the file, or creates the file. */
    static void saveFeatures(List<String> chosen, Map<String, Feature> all) throws IOException {
        String line = "features = " + String.join(", ", chosen);
        if (Files.isRegularFile(SETTINGS)) {
            List<String> lines = new ArrayList<>(Files.readAllLines(SETTINGS));
            boolean found = false;
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).matches("\\s*features\\s*[=:].*")) { lines.set(i, line); found = true; }
            }
            if (!found) lines.add(line);
            Files.write(SETTINGS, lines);
            return;
        }
        List<String> lines = new ArrayList<>(List.of(
                "# Settings of java Bootstrap.java on this machine (not in git).",
                "#",
                "# Features to install into routes/, mocks/ and etc/, separated by commas. Run java Bootstrap.java",
                "# (or java Bootstrap.java features) after changing them. Available (samples/features.properties):"));
        all.values().forEach(f -> lines.add(String.format("#   %-6s %s", f.name(), f.description())));
        lines.add(line);
        Files.write(SETTINGS, lines);
        System.out.println("Created bootstrap.properties: choose the features there");
    }

    /** Copies the files of the chosen features into the Equinox folder and deletes unchanged ones of the others. */
    static void features(boolean list) throws Exception {
        Map<String, Feature> all = readFeatures();
        List<String> chosen = chosenFeatures(all);
        if (list) {
            System.out.println("Features (samples/features.properties), * = chosen in bootstrap.properties:");
            all.values().forEach(f -> System.out.printf("  %s %-6s %s%n", chosen.contains(f.name()) ? "*" : " ", f.name(), f.description()));
        }
        // files of the chosen features, by path in the Equinox folder (first feature wins)
        Map<String, Path> wanted = new LinkedHashMap<>();
        Map<String, String> owner = new LinkedHashMap<>();
        for (String n : chosen) {
            for (Map.Entry<String, Path> f : featureFiles(all.get(n)).entrySet()) {
                if (wanted.putIfAbsent(f.getKey(), f.getValue()) == null) owner.put(f.getKey(), n);
            }
        }
        System.out.println("Features: " + (chosen.isEmpty() ? "none chosen (edit bootstrap.properties)" : String.join(", ", chosen)));
        Map<String, int[]> added = new LinkedHashMap<>();
        List<String> kept = new ArrayList<>();
        for (Map.Entry<String, Path> f : wanted.entrySet()) {
            String rel = f.getKey();
            Path target = ROOT.resolve(rel);
            if (Files.exists(target) && Files.mismatch(f.getValue(), target) == -1) continue;
            // etc/ files hold this machine's settings (server addresses): created when missing, never replaced
            if (Files.exists(target) && rel.startsWith("etc/")) continue;
            if (Files.exists(target) && !overwrite) {
                kept.add(rel);
                continue;
            }
            Files.createDirectories(target.getParent());
            Files.copy(f.getValue(), target, StandardCopyOption.REPLACE_EXISTING);
            added.computeIfAbsent(owner.get(rel), k -> new int[1])[0]++;
        }
        added.forEach((n, c) -> System.out.printf("  %-6s %d file(s) installed%n", n, c[0]));
        if (!kept.isEmpty()) {
            System.out.println("  Kept your changed copies (the sample differs; --overwrite replaces those in routes/ and mocks/):");
            kept.forEach(k -> System.out.println("    " + k));
        }

        // features not chosen: delete copies that are still the same as the sample
        List<String> changed = new ArrayList<>();
        for (Feature f : all.values()) {
            if (chosen.contains(f.name())) continue;
            int removed = 0;
            for (Map.Entry<String, Path> e : featureFiles(f).entrySet()) {
                Path target = ROOT.resolve(e.getKey());
                if (wanted.containsKey(e.getKey()) || !Files.exists(target)) continue;
                if (Files.mismatch(e.getValue(), target) != -1) {
                    if (!e.getKey().startsWith("etc/")) changed.add(e.getKey());
                    continue;
                }
                Files.delete(target);
                deleteEmptyParents(target.getParent());
                removed++;
            }
            if (removed > 0) System.out.printf("  %-6s %d file(s) removed (not chosen)%n", f.name(), removed);
        }
        if (!changed.isEmpty()) {
            System.out.println("  Left in place, changed by you, of features not chosen:");
            changed.forEach(c -> System.out.println("    " + c));
        }

        for (String n : chosen) {
            Feature f = all.get(n);
            if (f.requires() != null && !present(f.requires())) {
                System.out.printf("  %-6s WARNING: %s not found: %s%n", n, f.requires(), f.missing() != null ? f.missing() : "");
            }
            if (f.note() != null) System.out.printf("  %-6s %s%n", n, f.note());
        }
    }

    /** The files a feature adds, by path in the Equinox folder (e.g. routes/rest-mock.camel.yaml). */
    static Map<String, Path> featureFiles(Feature f) throws IOException {
        Map<String, Path> out = new LinkedHashMap<>();
        for (String sample : f.samples()) {
            Path base = ROOT.resolve("samples").resolve(sample);
            for (String dir : FEATURE_DIRS) {
                Path d = base.resolve(dir);
                if (!Files.isDirectory(d)) continue;
                try (Stream<Path> s = Files.walk(d)) {
                    for (Path p : s.filter(Files::isRegularFile).sorted().toList()) {
                        out.putIfAbsent(base.relativize(p).toString().replace('\\', '/'), p);
                    }
                }
            }
        }
        return out;
    }

    /** Deletes empty folders from dir up to, but not including, routes/, mocks/ or etc/. */
    static void deleteEmptyParents(Path dir) throws IOException {
        while (dir != null && !FEATURE_DIRS.contains(ROOT.relativize(dir).toString().replace('\\', '/'))
                && dir.startsWith(ROOT) && !dir.equals(ROOT)) {
            try (Stream<Path> s = Files.list(dir)) {
                if (s.findAny().isPresent()) return;
            }
            Files.delete(dir);
            dir = dir.getParent();
        }
    }

    /** Whether the file exists; its file name may contain * (e.g. routes/com.ibm.mq.jakarta.client-*.jar). */
    static boolean present(String path) throws IOException {
        Path p = ROOT.resolve(path);
        if (!p.getFileName().toString().contains("*")) return Files.exists(p);
        if (!Files.isDirectory(p.getParent())) return false;
        try (var ds = Files.newDirectoryStream(p.getParent(), p.getFileName().toString())) {
            return ds.iterator().hasNext();
        }
    }

    // ---------------------------------------------------------------- package

    /** Paths (relative, '/'-separated) left out of the zip: runtime state, build output, secrets, git. */
    static boolean excluded(String rel) {
        if (rel.equals(".git") || rel.startsWith(".git/") || rel.equals("dist") || rel.startsWith("dist/")) return true;
        if (rel.equals("var") || rel.startsWith("var/")) return true;
        if (rel.matches("(.*/)?target(/.*)?")) return true;
        if (rel.matches("etc/local\\.jms-.*\\.cfg")) return true;
        if (rel.startsWith("configuration/") && !rel.equals("configuration/config.ini")) return true;
        if (rel.matches("plugins/.*\\.(part|wrap|tmp)")) return true;
        return rel.matches("docker/ibm-mq/secrets/.*password");
    }

    static void pack() throws IOException {
        Path zip = ROOT.resolve("dist/equinox-mocks.zip");
        Files.createDirectories(zip.getParent());
        String top = "equinox-mocks/";
        int[] count = {0};
        try (ZipOutputStream zo = new ZipOutputStream(Files.newOutputStream(zip))) {
            Files.walkFileTree(ROOT, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) {
                    String rel = ROOT.relativize(d).toString().replace('\\', '/');
                    return !rel.isEmpty() && excluded(rel) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                    String rel = ROOT.relativize(f).toString().replace('\\', '/');
                    if (excluded(rel)) return FileVisitResult.CONTINUE;
                    zo.putNextEntry(new ZipEntry(top + rel));
                    Files.copy(f, zo);
                    zo.closeEntry();
                    count[0]++;
                    return FileVisitResult.CONTINUE;
                }
            });
            zo.putNextEntry(new ZipEntry(top + "var/recordings/"));
            zo.closeEntry();
        }
        System.out.printf("Packaged %d files into %s (%d MB)%n", count[0], ROOT.relativize(zip), Files.size(zip) >> 20);
    }

    // ---------------------------------------------------------------- files

    static void copyTree(Path from, Path to) throws IOException {
        if (!Files.isDirectory(from)) return;
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(t);
                else Files.copy(p, t, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Collections.reverseOrder()).toList()) Files.delete(p);
        }
    }
}
