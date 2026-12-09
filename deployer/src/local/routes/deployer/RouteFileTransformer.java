package local.routes.deployer;

import java.io.File;
import java.nio.file.Files;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.apache.felix.fileinstall.ArtifactTransformer;

/** Packages a dropped Camel route file (XML or YAML DSL) into a bundle that RoutesExtender picks up. */
public class RouteFileTransformer implements ArtifactTransformer {

    static final String ROUTES_HEADER = "Camel-Routes";
    static final String ROUTES_DIR = "camel-routes/";

    @Override
    public boolean canHandle(File file) {
        String n = file.getName().toLowerCase();
        return file.isFile() && (n.endsWith(".xml") || n.endsWith(".yaml") || n.endsWith(".yml"));
    }

    @Override
    public File transform(File file, File tmpDir) throws Exception {
        String baseName = file.getName().replaceFirst("\\.(xml|yaml|yml)$", "").replaceFirst("\\.camel$", "");
        String entry = ROUTES_DIR + file.getName();

        Manifest mf = new Manifest();
        Attributes at = mf.getMainAttributes();
        at.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        at.putValue("Bundle-ManifestVersion", "2");
        at.putValue("Bundle-SymbolicName", "camel.routes." + baseName.replaceAll("[^A-Za-z0-9_.-]", "_"));
        at.putValue("Bundle-Version", "0.0.0");
        at.putValue("Bundle-Name", "Camel routes: " + file.getName());
        // lets routes reference bean classes exported by any bundle (e.g. #class:com.foo.MyBean)
        at.putValue("DynamicImport-Package", "*");
        at.putValue(ROUTES_HEADER, entry);
        at.putValue("Camel-Context-Name", baseName);

        File out = new File(tmpDir, file.getName() + ".jar");
        try (JarOutputStream jo = new JarOutputStream(Files.newOutputStream(out.toPath()), mf)) {
            jo.putNextEntry(new JarEntry(entry));
            Files.copy(file.toPath(), jo);
            jo.closeEntry();
        }
        return out;
    }
}
