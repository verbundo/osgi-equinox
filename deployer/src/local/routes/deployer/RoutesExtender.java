package local.routes.deployer;

import java.io.InputStream;
import java.net.URL;
import java.util.Dictionary;
import java.util.Enumeration;
import java.util.Hashtable;
import java.util.Properties;

import org.apache.camel.CamelContext;
import org.apache.camel.RoutesBuilder;
import org.apache.camel.dsl.xml.io.XmlRoutesBuilderLoader;
import org.apache.camel.dsl.yaml.YamlRoutesBuilderLoader;
import org.apache.camel.karaf.core.OsgiDefaultCamelContext;
import org.apache.camel.spi.Resource;
import org.apache.camel.spi.RoutesBuilderLoader;
import org.apache.camel.support.ResourceHelper;
import org.apache.camel.support.service.ServiceHelper;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleEvent;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.ManagedService;
import org.osgi.util.tracker.BundleTracker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * For every ACTIVE bundle with a Camel-Routes header, runs a CamelContext with the listed route
 * files (XML or YAML DSL); stops it when the bundle stops, is updated or is uninstalled.
 *
 * Each route bundle is configured through ConfigAdmin PID "camel.routes.<name>" (its
 * Camel-Context-Name, with "-" and other special characters turned into "_"), i.e.
 * etc/camel.routes.<name>.cfg. Its values are available in the routes as
 * {{key}} placeholders; changing the configuration restarts the CamelContext with the new values.
 */
public class RoutesExtender extends BundleTracker<RoutesExtender.Deployment> {

    private static final Logger LOG = LoggerFactory.getLogger(RoutesExtender.class);
    static final String PID_PREFIX = "camel.routes.";

    public RoutesExtender(BundleContext context) {
        super(context, Bundle.ACTIVE, null);
    }

    @Override
    public Deployment addingBundle(Bundle bundle, BundleEvent event) {
        String routes = bundle.getHeaders().get(RouteFileTransformer.ROUTES_HEADER);
        if (routes == null) {
            return null;
        }
        Deployment d = new Deployment(bundle, routes);
        // ConfigAdmin calls updated() (with null if there is no .cfg) and that starts the routes
        Dictionary<String, Object> props = new Hashtable<>();
        props.put(Constants.SERVICE_PID, d.pid);
        d.registration = context.registerService(ManagedService.class, d, props);
        return d;
    }

    @Override
    public void removedBundle(Bundle bundle, BundleEvent event, Deployment d) {
        d.close();
    }

    /** One deployed route bundle: its CamelContext and its configuration. */
    static final class Deployment implements ManagedService {
        private final Bundle bundle;
        private final String routes;
        private final String name;
        final String pid;
        ServiceRegistration<ManagedService> registration;
        private CamelContext camel;
        private boolean closed;

        Deployment(Bundle bundle, String routes) {
            this.bundle = bundle;
            this.routes = routes;
            String n = bundle.getHeaders().get("Camel-Context-Name");
            this.name = n != null ? n : bundle.getSymbolicName();
            // no dashes: FileInstall reads "a-b.cfg" as factory PID "a" with name "b"
            this.pid = PID_PREFIX + name.replaceAll("[^A-Za-z0-9_.]", "_");
        }

        @Override
        public synchronized void updated(Dictionary<String, ?> config) {
            if (closed) {
                return;
            }
            stopCamel();
            Properties props = new Properties();
            if (config != null) {
                for (Enumeration<String> keys = config.keys(); keys.hasMoreElements();) {
                    String k = keys.nextElement();
                    props.setProperty(k, String.valueOf(config.get(k)));
                }
            }
            startCamel(props, config != null);
        }

        synchronized void close() {
            closed = true;
            try {
                registration.unregister();
            } catch (IllegalStateException ignored) {
                // bundle already gone
            }
            stopCamel();
        }

        private void startCamel(Properties props, boolean configured) {
            CamelContext c = new OsgiDefaultCamelContext(bundle.getBundleContext());
            try {
                c.getCamelContextExtension().setName(name);
                c.getPropertiesComponent().setInitialProperties(props);
                for (String path : routes.split(",")) {
                    path = path.trim();
                    URL url = bundle.getEntry(path);
                    if (url == null) {
                        throw new IllegalStateException("Route file " + path + " not found in bundle");
                    }
                    byte[] content;
                    try (InputStream in = url.openStream()) {
                        content = in.readAllBytes();
                    }
                    Resource resource = ResourceHelper.fromBytes(path, content);
                    RoutesBuilderLoader loader = loaderFor(path);
                    loader.setCamelContext(c);
                    ServiceHelper.startService(loader);
                    try {
                        RoutesBuilder builder = loader.loadRoutesBuilder(resource);
                        c.addRoutes(builder);
                        // routes created from a routeTemplate (templatedRoute in YAML/XML) are a
                        // separate step, as in Camel's own routes loader
                        c.addTemplatedRoutes(builder);
                    } finally {
                        ServiceHelper.stopService(loader);
                    }
                }
                c.start();
                camel = c;
                LOG.info("Started Camel routes from {} ({} routes, config PID {}{})", bundle.getSymbolicName(),
                        c.getRoutesSize(), pid, configured ? "" : " not present");
            } catch (Exception e) {
                LOG.error("Failed to start Camel routes from {}: {}", bundle.getSymbolicName(), e.getMessage(), e);
                try {
                    c.stop();
                } catch (Exception ignored) {
                    // already failing
                }
            }
        }

        private void stopCamel() {
            if (camel == null) {
                return;
            }
            try {
                camel.stop();
                LOG.info("Stopped Camel routes from {}", bundle.getSymbolicName());
            } catch (Exception e) {
                LOG.warn("Error stopping Camel routes from {}", bundle.getSymbolicName(), e);
            }
            camel = null;
        }
    }

    private static RoutesBuilderLoader loaderFor(String path) {
        String p = path.toLowerCase();
        if (p.endsWith(".xml")) {
            return new XmlRoutesBuilderLoader();
        }
        if (p.endsWith(".yaml") || p.endsWith(".yml")) {
            return new YamlRoutesBuilderLoader();
        }
        throw new IllegalArgumentException("Unsupported route file type: " + path);
    }
}
