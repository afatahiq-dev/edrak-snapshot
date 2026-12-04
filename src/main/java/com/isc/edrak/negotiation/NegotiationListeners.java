package com.isc.edrak.negotiation;

import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.delivery.SessionEventCommitted;
import com.isc.edrak.session.intervention.InterventionAcknowledged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.util.Set;

/**
 * What the negotiation hears (fix 4, ADR-074), and nothing else: it does not
 * listen to the events it raises, so it cannot feed itself (ADR-066).
 *
 * <ul>
 *   <li>{@link CandidateComposed}: EdrakQi composed a draft; the negotiation opens on it, after the composition
 *       committed.</li>
 *   <li>A session of a party opened or resumed: what any negotiation owes that agent lands in it, as an offered
 *       opportunity does ({@code OpportunityDelivery}).</li>
 *   <li>A party acknowledged an OFFER: its receipt, on the notice, in the acknowledging transaction.</li>
 * </ul>
 */
@Component
public class NegotiationListeners {

    private static final Logger log = LoggerFactory.getLogger(NegotiationListeners.class);
    private static final Set<String> ARRIVALS = Set.of("OPENED", "RESUMED");

    private final NegotiationService service;
    private final NegotiationDelivery delivery;
    private final NegotiationStore store;
    private final AgentSessionRepository sessions;
    private final Clock clock;

    public NegotiationListeners(NegotiationService service, NegotiationDelivery delivery, NegotiationStore store,
                                AgentSessionRepository sessions, Clock clock) {
        this.service = service;
        this.delivery = delivery;
        this.store = store;
        this.sessions = sessions;
        this.clock = clock;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onComposed(CandidateComposed composed) {
        try {
            service.openComposed(composed);
        } catch (RuntimeException failure) {
            // The draft is the composer's either way; a negotiation that could not open is said, not thrown.
            log.warn("A composed draft for {} did not open a negotiation: {}",
                    composed.draft() == null ? null : composed.draft().painRef(), failure.getMessage());
        }
    }

    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onSessionEvent(SessionEventCommitted committed) {
        var event = committed.event();
        if (!SessionEventType.SESSION_CONTROL.name().equals(event.eventType())
                || !ARRIVALS.contains(String.valueOf(event.payload().get("control")))) {
            return;
        }
        sessions.findByPublicId(event.sessionId()).ifPresent(delivery::deliverTo);
    }

    @EventListener
    public void onAcknowledged(InterventionAcknowledged acknowledged) {
        if (NegotiationDelivery.OFFER.equals(acknowledged.type()) && !acknowledged.knowledgeRefs().isEmpty()
                && acknowledged.knowledgeRefs().getFirst().startsWith(NegotiationStore.PREFIX + "-")) {
            store.offerAcknowledged(acknowledged.knowledgeRefs().getFirst(), acknowledged.agentId(), clock.instant());
        }
    }
}
