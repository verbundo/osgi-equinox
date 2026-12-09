package local.routes.deployer;

import java.io.File;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.nio.file.Files;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.felix.fileinstall.ArtifactTransformer;

/**
 * Turns a plain jar into a bundle, like Karaf's wrap deployer: exports every package in the jar,
 * imports every other referenced package with resolution:=optional.
 * Also repairs bundles with empty OSGi headers (e.g. "Require-Capability:"), which Equinox refuses.
 */
public class JarWrapTransformer implements ArtifactTransformer {

    private static final Pattern CLASS_REF = Pattern.compile("(?:^|L|\\[)([a-zA-Z_$][\\w$]*(?:/[a-zA-Z_$][\\w$]*)+)[;<]?");
    private static final Pattern VERSION_SUFFIX = Pattern.compile("^(.*?)[-_](\\d+(?:\\.\\d+){0,2})(?:[.-](.+))?$");

    /** OSGi headers that Equinox rejects when present but empty (some published bundles have them). */
    private static final String[] OSGI_HEADERS = { "Require-Capability", "Provide-Capability", "Import-Package",
            "Export-Package", "DynamicImport-Package", "Require-Bundle", "Bundle-ClassPath", "Fragment-Host",
            "Bundle-NativeCode", "Bundle-RequiredExecutionEnvironment" };

    @Override
    public boolean canHandle(File file) {
        if (!file.isFile() || !file.getName().toLowerCase().endsWith(".jar")) return false;
        try (JarFile jf = new JarFile(file)) {
            Manifest mf = jf.getManifest();
            return mf == null || mf.getMainAttributes().getValue("Bundle-SymbolicName") == null || hasEmptyHeaders(mf);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean hasEmptyHeaders(Manifest mf) {
        for (String h : OSGI_HEADERS) {
            String v = mf.getMainAttributes().getValue(h);
            if (v != null && v.trim().isEmpty()) return true;
        }
        return false;
    }

    @Override
    public File transform(File file, File tmpDir) throws Exception {
        try (JarFile jf = new JarFile(file)) {
            Manifest mf = jf.getManifest();
            if (mf != null && mf.getMainAttributes().getValue("Bundle-SymbolicName") != null) {
                return repair(jf, mf, file, tmpDir);
            }
        }
        return wrap(file, tmpDir);
    }

    /** A bundle with empty OSGi headers: the same jar without those headers. */
    private static File repair(JarFile jf, Manifest original, File file, File tmpDir) throws Exception {
        Manifest mf = new Manifest(original);
        for (String h : OSGI_HEADERS) {
            String v = mf.getMainAttributes().getValue(h);
            if (v != null && v.trim().isEmpty()) {
                mf.getMainAttributes().remove(new Attributes.Name(h));
            }
        }
        File out = new File(tmpDir, "repaired_" + file.getName());
        copy(jf, mf, out);
        return out;
    }

    private static void copy(JarFile jf, Manifest mf, File out) throws Exception {
        try (JarOutputStream jo = new JarOutputStream(Files.newOutputStream(out.toPath()), mf)) {
            for (JarEntry e : Collections.list(jf.entries())) {
                String n = e.getName();
                if (n.equalsIgnoreCase("META-INF/MANIFEST.MF") || n.matches("(?i)META-INF/[^/]+\\.(SF|RSA|DSA|EC)")) continue;
                jo.putNextEntry(new JarEntry(n));
                jf.getInputStream(e).transferTo(jo);
                jo.closeEntry();
            }
        }
    }

    private File wrap(File file, File tmpDir) throws Exception {
        String name = file.getName().replaceFirst("(?i)\\.jar$", "");
        String bsn = name, version = "0.0.0";
        Matcher vm = VERSION_SUFFIX.matcher(name);
        if (vm.matches()) {
            bsn = vm.group(1);
            String[] parts = (vm.group(2) + ".0.0").split("\\.");
            version = parts[0] + "." + parts[1] + "." + parts[2]
                    + (vm.group(3) != null ? "." + vm.group(3).replaceAll("[^A-Za-z0-9_-]", "_") : "");
        }

        Set<String> own = new TreeSet<>(), refs = new TreeSet<>();
        File out = new File(tmpDir, "wrap_" + file.getName());
        try (JarFile jf = new JarFile(file)) {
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

            Manifest mf = jf.getManifest() != null ? new Manifest(jf.getManifest()) : new Manifest();
            Attributes at = mf.getMainAttributes();
            at.put(Attributes.Name.MANIFEST_VERSION, "1.0");
            at.putValue("Bundle-ManifestVersion", "2");
            at.putValue("Bundle-SymbolicName", "wrap_" + bsn.replaceAll("[^A-Za-z0-9_.-]", "_"));
            at.putValue("Bundle-Version", version);
            at.putValue("Bundle-Name", "Wrap of " + file.getName());
            String exportVersion = version;
            if (!own.isEmpty())
                at.putValue("Export-Package", String.join(",", own.stream().map(p -> p + ";version=\"" + exportVersion + "\"").toList()));
            if (!refs.isEmpty())
                at.putValue("Import-Package", String.join(",", refs.stream().map(p -> p + ";resolution:=optional").toList()));

            copy(jf, mf, out);
        }
        return out;
    }
}
