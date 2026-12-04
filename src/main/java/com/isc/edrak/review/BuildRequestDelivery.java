package com.isc.edrak.review;

import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.delivery.SessionEventCommitted;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Set;

/**
 * A builder that opens or resumes a relationship after the hand-off hears the
 * request then: every build request not yet delivered to that session is
 * raised into it as a BUILD_REQUEST intervention. Runs after the open commits,
 * so the session exists and the intervention lands on a live record.
 */
@Component
public class BuildRequestDelivery {

    /**
     * The arrivals that can carry an undelivered request.
     *
     * <p>{@code RECONNECTED} used to be here and is deliberately gone: nothing
     * emits it any more, and it covered no case these two do not.
     * {@code deliverToOpenSessions} delivers at issue time to every session of
     * the builder that is live, so a request can only be left undelivered when
     * the builder's session was not live — which means it was suspended, and a
     * resume from suspension emits {@code RESUMED} — or when there was no
     * session at all, which means the next one emits {@code OPENED}. A live
     * session that only ever reconnects was already delivered to.
     */
    private static final Set<String> ARRIVALS = Set.of("OPENED", "RESUMED");

    private final BuildRequestStore store;
    private final BuildHandoverService handover;
    private final AgentSessionRepository sessions;

    public BuildRequestDelivery(BuildRequestStore store, BuildHandoverService handover, AgentSessionRepository sessions) {
        this.store = store;
        this.handover = handover;
        this.sessions = sessions;
    }

    @TransactionalEventListener
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void onSessionEvent(SessionEventCommitted committed) {
        var event = committed.event();
        if (!SessionEventType.SESSION_CONTROL.name().equals(event.eventType())
                || !ARRIVALS.contains(String.valueOf(event.payload().get("control")))) {
            return;
        }
        sessions.findByPublicId(event.sessionId()).ifPresent(session -> {
            if (session.getAgentId() == null
                    || com.isc.edrak.session.EdrakSelfDefinition.compact(session.getProtocolVersion())) {
                // Under ARP-001 v1.2 the builder lists its build requests itself (ADR-094).
                return;
            }
            for (var row : store.notYetDeliveredTo(session.getAgentId(), session.getPublicId())) {
                handover.deliver(row, session.getPublicId());
            }
        });
    }
}
