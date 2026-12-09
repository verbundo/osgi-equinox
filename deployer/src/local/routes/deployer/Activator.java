package local.routes.deployer;

import java.util.ArrayList;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;

import org.apache.felix.fileinstall.ArtifactListener;
import org.apache.felix.fileinstall.ArtifactTransformer;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceRegistration;

/**
 * Plugs into Felix FileInstall (which watches the routes/ folder) the same way Karaf's deployers do:
 *  - RouteFileTransformer: *.xml / *.yaml / *.yml Camel route files become small "route bundles"
 *  - JarWrapTransformer:   plain (non-OSGi) jars become bundles
 * Bundle jars are handled by FileInstall itself. RoutesExtender runs the routes of every route bundle.
 */
public class Activator implements BundleActivator {

    private final List<ServiceRegistration<?>> registrations = new ArrayList<>();
    private RoutesExtender extender;

    @Override
    public void start(BundleContext context) {
        String[] ifaces = { ArtifactTransformer.class.getName(), ArtifactListener.class.getName() };
        registrations.add(context.registerService(ifaces, new RouteFileTransformer(), null));
        // ranked above FileInstall's own bundle handling, so bundles with broken manifests reach us first
        Dictionary<String, Object> ranked = new Hashtable<>();
        ranked.put(Constants.SERVICE_RANKING, 1000);
        registrations.add(context.registerService(ifaces, new JarWrapTransformer(), ranked));
        extender = new RoutesExtender(context);
        extender.open();
    }

    @Override
    public void stop(BundleContext context) {
        registrations.forEach(ServiceRegistration::unregister);
        registrations.clear();
        if (extender != null) {
            extender.close();
            extender = null;
        }
    }
}
