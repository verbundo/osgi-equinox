package local.mocks;

import java.util.ArrayList;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.List;

import org.apache.camel.CamelContext;
import org.apache.camel.component.netty.http.DefaultNettySharedHttpServer;
import org.apache.camel.component.netty.http.NettySharedHttpServer;
import org.apache.camel.component.netty.http.NettySharedHttpServerBootstrapConfiguration;
import org.apache.camel.karaf.core.OsgiDefaultCamelContext;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.cm.ManagedService;
import org.osgi.service.cm.ManagedServiceFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Mock support for route files. Configured by etc/local.mocks.cfg; publishes, for use in any route:
 *   #mockHttpServer  shared HTTP server: netty-http:http://0.0.0.0:{port}/path?nettySharedHttpServer=#mockHttpServer
 *   bean "mock"      answers with a response file              (MockResponder)
 *   bean "jdbcMock"  answers the mock JDBC driver per SQL      (JdbcMockResponder)
 *   bean "jmsMock"   answers JMS requests / handles sent messages per rules.json/XPath (JmsMockResponder)
 *   bean "emsQueues" makes a TIBCO EMS queue refuse sends, over HTTP              (EmsQueues)
 *   bean "recorder"  writes received requests to recordings/   (Recorder)
 * and runs the SFTP mock server (SftpMockServer, settings sftp.*), which sends each operation to the
 * route direct-vm:sftp-mock;
 * and, for each etc/local.jms-<name>.cfg, a shared JMS connection #<name> (JmsConnections);
 * and, with etc/local.kafka.cfg, creates the Kafka topics of its topics file (KafkaTopics).
 * Beans are found by route files through the OSGi service registry (service property name / service.pid).
 */
public class Activator implements BundleActivator, ManagedService {

    private static final Logger LOG = LoggerFactory.getLogger(Activator.class);

    private final MockSettings settings = new MockSettings();
    private final List<ServiceRegistration<?>> registrations = new ArrayList<>();
    private BundleContext context;
    private ServiceRegistration<ManagedService> configRegistration;
    private ServiceRegistration<ManagedServiceFactory> jmsRegistration;
    private ServiceRegistration<ManagedService> kafkaRegistration;
    private KafkaTopics kafka;
    private JmsConnections jms;
    private SftpMockServer sftp;
    private CamelContext serverCamel;
    private DefaultNettySharedHttpServer server;
    private String serverAddress;

    @Override
    public void start(BundleContext context) {
        this.context = context;
        sftp = new SftpMockServer(context, settings);
        // ConfigAdmin calls JmsConnections.updated() for every etc/local.jms-<name>.cfg
        jms = new JmsConnections(context);
        Dictionary<String, Object> jmsProps = new Hashtable<>();
        jmsProps.put(Constants.SERVICE_PID, JmsConnections.FACTORY_PID);
        jmsRegistration = context.registerService(ManagedServiceFactory.class, jms, jmsProps);
        // ConfigAdmin calls KafkaTopics.updated() with etc/local.kafka.cfg (or null: nothing to do)
        kafka = new KafkaTopics();
        Dictionary<String, Object> kafkaProps = new Hashtable<>();
        kafkaProps.put(Constants.SERVICE_PID, KafkaTopics.PID);
        kafkaRegistration = context.registerService(ManagedService.class, kafka, kafkaProps);

        // ConfigAdmin calls updated() with etc/local.mocks.cfg (or null) and that starts everything;
        // after jms exists, as publish() hands it to the emsQueues bean
        Dictionary<String, Object> props = new Hashtable<>();
        props.put(Constants.SERVICE_PID, MockSettings.PID);
        configRegistration = context.registerService(ManagedService.class, this, props);
    }

    @Override
    public synchronized void stop(BundleContext context) {
        configRegistration.unregister();
        jmsRegistration.unregister();
        jms.close();
        kafkaRegistration.unregister();
        kafka.stop();
        unpublish();
        stopServer();
        sftp.stop();
    }

    @Override
    public synchronized void updated(Dictionary<String, ?> config) {
        settings.update(config);
        sftp.apply();
        String address = settings.httpHost + ":" + settings.httpPort;
        if (server != null && address.equals(serverAddress)) {
            LOG.info("Mock settings updated: {}", settings);
            return;
        }
        if (server != null) {
            LOG.warn("HTTP address changed to {}: restarting the mock HTTP server; re-deploy (touch) route files that use it", address);
        }
        unpublish();
        stopServer();
        startServer();
        publish();
        LOG.info("Mocks ready: {}", settings);
    }

    private void startServer() {
        try {
            serverCamel = new OsgiDefaultCamelContext(context);
            serverCamel.getCamelContextExtension().setName("mock-http-server");
            serverCamel.start();
            NettySharedHttpServerBootstrapConfiguration cfg = new NettySharedHttpServerBootstrapConfiguration();
            cfg.setHost(settings.httpHost);
            cfg.setPort(settings.httpPort);
            cfg.setProtocol("http");
            cfg.setBacklog(128);
            server = new DefaultNettySharedHttpServer();
            server.setNettyServerBootstrapConfiguration(cfg);
            server.setCamelContext(serverCamel);
            server.start();
            serverAddress = settings.httpHost + ":" + settings.httpPort;
            LOG.info("Mock HTTP server listening on {}", serverAddress);
        } catch (Exception e) {
            LOG.error("Could not start the mock HTTP server on {}:{}: {}", settings.httpHost, settings.httpPort, e.getMessage(), e);
            stopServer();
        }
    }

    private void stopServer() {
        try {
            if (server != null) {
                server.stop();
            }
            if (serverCamel != null) {
                serverCamel.stop();
            }
        } catch (Exception e) {
            LOG.warn("Error stopping the mock HTTP server", e);
        }
        server = null;
        serverCamel = null;
        serverAddress = null;
    }

    private void publish() {
        if (server != null) {
            register(NettySharedHttpServer.class.getName(), server, "mockHttpServer");
        }
        MockResponder mock = new MockResponder(settings);
        register(MockResponder.class.getName(), mock, "mock");
        register(JmsMockResponder.class.getName(), new JmsMockResponder(settings, mock), "jmsMock");
        register(JdbcMockResponder.class.getName(), new JdbcMockResponder(settings), "jdbcMock");
        register(Recorder.class.getName(), new Recorder(settings), "recorder");
        register(EmsQueues.class.getName(), new EmsQueues(jms), "emsQueues");
    }

    private void register(String iface, Object service, String name) {
        Dictionary<String, Object> props = new Hashtable<>();
        props.put("name", name);             // used by Camel for #name references with a type
        props.put(Constants.SERVICE_PID, name); // used by Camel for bean:name / ref lookups
        registrations.add(context.registerService(iface, service, props));
    }

    private void unpublish() {
        for (ServiceRegistration<?> r : registrations) {
            try {
                r.unregister();
            } catch (IllegalStateException ignored) {
                // already gone
            }
        }
        registrations.clear();
    }
}
