package com.example.hellocamel;

import org.apache.camel.CamelContext;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.karaf.core.OsgiDefaultCamelContext;
import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;

/** Starts a CamelContext with one route when the bundle starts, stops it when the bundle stops. */
public class Activator implements BundleActivator {

    private CamelContext camel;

    @Override
    public void start(BundleContext context) throws Exception {
        camel = new OsgiDefaultCamelContext(context);
        camel.getCamelContextExtension().setName("hello-camel");
        camel.addRoutes(new RouteBuilder() {
            @Override
            public void configure() {
                from("timer:hello?period=5000&includeMetadata=true")
                    .routeId("hello-route")
                    .setBody(simple("Hello from Camel in Equinox! (tick ${header.CamelTimerCounter})"))
                    .to("log:hello-camel");
            }
        });
        camel.start();
    }

    @Override
    public void stop(BundleContext context) throws Exception {
        if (camel != null) {
            camel.stop();
            camel = null;
        }
    }
}
