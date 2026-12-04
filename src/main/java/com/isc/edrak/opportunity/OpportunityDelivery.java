package com.isc.edrak.opportunity;

import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.delivery.SessionEventCommitted;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Set;

/**
 * An offered opportunity waits for Labeeb (BAIP-001 §12A.2 OFFERED; ADR-057),
 * exactly as a build request does (ELCP-001 §6A, {@code BuildRequestDelivery}):
 * when a session of the agent it is addressed to opens or resumes, every
 * opportunity not yet delivered to that session is raised into it as an
 * {@code OPPORTUNITY_OFFERED} intervention, until it is acknowledged.
 */
@Component
public class OpportunityDelivery {

    private static final Set<String> ARRIVALS = Set.of("OPENED", "RESUMED");

    private final OpportunityStore store;
    private final OpportunityService service;
    private final AgentSessionRepository sessions;

    public OpportunityDelivery(OpportunityStore store, OpportunityService service, AgentSessionRepository sessions) {
        this.store = store;
        this.service = service;
        this.sessions = sessions;
    }

    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onSessionEvent(SessionEventCommitted committed) {
        var event = committed.event();
        if (!SessionEventType.SESSION_CONTROL.name().equals(event.eventType())
                || !ARRIVALS.contains(String.valueOf(event.payload().get("control")))) {
            return;
        }
        sessions.findByPublicId(event.sessionId()).ifPresent(session -> {
            if (session.getAgentId() == null || !session.getAgentId().equalsIgnoreCase(service.properties().addressedTo())) {
                return;
            }
            for (var row : store.notYetDeliveredTo(session.getAgentId(), session.getPublicId())) {
                service.deliver(row, session.getPublicId());
            }
        });
    }
}
