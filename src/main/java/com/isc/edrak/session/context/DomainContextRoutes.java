package com.isc.edrak.session.context;

import org.apache.camel.builder.RouteBuilder;
import org.springframework.stereotype.Component;

/**
 * The refresh routes of ARP-001 v1.1 §8.2 — WP5, as explicit Camel routes.
 *
 * <pre>
 *  direct:edrak.canonical.changed        every published outbox event, after commit
 *      → seda:edrak.context.fanout       bounded hand-off, one consumer
 *          → filter: material to a domain context (confirmations, supersessions, archivals, resolutions)
 *              → DomainContextRefresher  resolves the domains touched, finds the open sessions in them,
 *                                        writes one CONTEXT_UPDATE per session — which WP2 delivers
 *      → seda:edrak.governance.fanout     the same change, to the governance-in-session route (WP4)
 *  dead letter → direct:edrak.context.undeliverable (counted, logged; the package is rebuilt on request)
 * </pre>
 */
@Component
public class DomainContextRoutes extends RouteBuilder {

    public static final String INGRESS = "direct:edrak.canonical.changed";
    public static final String FANOUT = "seda:edrak.context.fanout";
    public static final String UNDELIVERABLE = "direct:edrak.context.undeliverable";
    /** WP4: the same published change also reaches the governance-in-session route. */
    public static final String GOVERNANCE_FANOUT = "seda:edrak.governance.fanout";

    @Override
    public void configure() {
        errorHandler(deadLetterChannel(UNDELIVERABLE).maximumRedeliveries(0).logExhausted(false));

        from(INGRESS).routeId("edrak.canonical.changed")
                .multicast()
                    .to(FANOUT + "?size=20000&blockWhenFull=true",
                        GOVERNANCE_FANOUT + "?size=20000&blockWhenFull=true")
                .end();

        from(FANOUT + "?concurrentConsumers=1").routeId("edrak.context.fanout")
                .filter().method(DomainContextRefresher.class, "isMaterial")
                .bean(DomainContextRefresher.class, "fanOut");

        from(UNDELIVERABLE).routeId("edrak.context.undeliverable")
                .bean(DomainContextRefresher.class, "undeliverable");
    }
}
