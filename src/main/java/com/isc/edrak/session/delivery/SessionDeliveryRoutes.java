package com.isc.edrak.session.delivery;

import org.apache.camel.builder.RouteBuilder;
import org.springframework.stereotype.Component;

/**
 * The delivery routes of ARP-001 v1.1 WP2, as explicit Camel routes.
 *
 * <pre>
 *  direct:edrak.session.event          the ingress, called after the writing transaction commits
 *      → seda:edrak.session.deliver    an in-memory hand-off, bounded, one consumer so arrival order is kept
 *          → SessionDeliveryDispatcher the session's actor takes it from here, in mailbox order
 *  direct:edrak.session.undeliverable  the dead-letter channel: counted and logged, never lost —
 *                                      the durable log replays on resume (§13)
 * </pre>
 */
@Component
public class SessionDeliveryRoutes extends RouteBuilder {

    public static final String INGRESS = "direct:edrak.session.event";
    public static final String DELIVER = "seda:edrak.session.deliver";
    public static final String UNDELIVERABLE = "direct:edrak.session.undeliverable";

    @Override
    public void configure() {
        errorHandler(deadLetterChannel(UNDELIVERABLE).maximumRedeliveries(0).logExhausted(false));

        from(INGRESS).routeId("edrak.session.event")
                .to(DELIVER + "?size=20000&blockWhenFull=true");

        from(DELIVER + "?concurrentConsumers=1").routeId("edrak.session.deliver")
                .bean(SessionDeliveryDispatcher.class, "dispatch");

        from(UNDELIVERABLE).routeId("edrak.session.undeliverable")
                .bean(SessionDeliveryDispatcher.class, "undeliverable");
    }
}
