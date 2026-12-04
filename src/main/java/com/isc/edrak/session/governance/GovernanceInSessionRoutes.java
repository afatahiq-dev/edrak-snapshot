package com.isc.edrak.session.governance;

import com.isc.edrak.session.context.DomainContextRoutes;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.stereotype.Component;

/**
 * WP4: a published governance change reaches the session that made the
 * proposal, as a GOVERNANCE_ACTION.
 *
 * <pre>
 *  seda:edrak.governance.fanout          every published change (multicast from the canonical ingress)
 *      → filter: a proposal, decision, deferral or resolution
 *          → GovernanceInSessionRefresher  proposer of the object → their open sessions → one GOVERNANCE_ACTION each
 *  dead letter → direct:edrak.governance.undeliverable
 * </pre>
 */
@Component
public class GovernanceInSessionRoutes extends RouteBuilder {

    public static final String UNDELIVERABLE = "direct:edrak.governance.undeliverable";

    @Override
    public void configure() {
        errorHandler(deadLetterChannel(UNDELIVERABLE).maximumRedeliveries(0).logExhausted(false));

        from(DomainContextRoutes.GOVERNANCE_FANOUT + "?concurrentConsumers=1").routeId("edrak.governance.fanout")
                .filter().method(GovernanceInSessionRefresher.class, "isGovernance")
                .bean(GovernanceInSessionRefresher.class, "fanOut");

        from(UNDELIVERABLE).routeId("edrak.governance.undeliverable")
                .bean(GovernanceInSessionRefresher.class, "undeliverable");
    }
}
