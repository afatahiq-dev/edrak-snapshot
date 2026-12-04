package com.isc.edrak.negotiation;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.opportunity.OpportunityState;
import com.isc.edrak.opportunity.OpportunityStore;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxEventRecorded;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * When an opportunity becomes a candidate, EdrakQi composes (fix 4, ADR-074):
 * the draft for the candidate's experience and its core pain — the weightiest
 * confirmed pain it rests on (ADR-088), no longer the lowest id — published as {@link CandidateComposed} so the negotiation opens on
 * it. This class does not open the negotiation; whoever listens does.
 *
 * <p>The hook is the outbox event the candidate's own transaction wrote —
 * {@code OPPORTUNITY_PROPOSED}, version 1, which is the candidate's first
 * version — heard after that transaction committed, on the evaluator's thread,
 * which is never a person's, an agent's or a directive's. A revision of a
 * candidate (version 2 and on) composes nothing: the negotiation already open
 * on it is where what changed is taken up.
 *
 * <p>Nothing here may fail the evaluation that made the candidate: a pain no
 * longer confirmed, an experience no longer readable, or any other refusal is
 * logged and the candidate stands as it is.
 */
@Component
public class ComposeOnCandidate {

    private static final Logger log = LoggerFactory.getLogger(ComposeOnCandidate.class);

    /** Who composes on a candidate: EdrakQi itself, as the opportunity's own proposer. */
    public static final String COMPOSED_BY = "edrakqi";

    private final OpportunityStore opportunities;
    private final CandidateComposer composer;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    /** Which pain is the core pain (ADR-088); none in a test that builds this by hand: the shape's order, as before. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.CorePain> corePain;

    public ComposeOnCandidate(OpportunityStore opportunities, CandidateComposer composer,
                              ApplicationEventPublisher events, PlatformTransactionManager transactions) {
        this.opportunities = opportunities;
        this.composer = composer;
        this.events = events;
        this.tx = new TransactionTemplate(transactions);
        // After the candidate's commit its resources may still be bound: the draft is published in a transaction
        // of our own, so a listener that waits for a commit hears it when ours commits. (The composer suspends
        // whatever is bound while it reads.)
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCorePain(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.CorePain> corePain) {
        this.corePain = corePain;
    }

    /** The candidate's pains weighed, the core pain first; in the shape's order when they cannot be weighed. */
    private List<com.isc.edrak.pain.CorePain.Weighed> ranked(List<String> refs) {
        var weigher = corePain == null ? null : corePain.getIfAvailable();
        if (weigher == null) {
            return refs.stream().distinct().map(r -> new com.isc.edrak.pain.CorePain.Weighed(r, null, 0, 0)).toList();
        }
        return weigher.rank(refs);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRecorded(OutboxEventRecorded changed) {
        if (changed.eventType() != EventType.OPPORTUNITY_PROPOSED
                || !OutboxRecorder.AGGREGATE_OPPORTUNITY.equals(changed.aggregateType())
                || changed.aggregateId() == null || changed.aggregateVersion() == null
                || changed.aggregateVersion() != 1L) {
            return;
        }
        composeFor(changed.aggregateId());
    }

    /**
     * Composes the draft for a candidate and publishes it. Empty when the
     * opportunity is not a candidate, rests on no confirmed pain, or could not
     * be composed.
     */
    public Optional<CandidateComposed> composeFor(UUID opportunityId) {
        try {
            return Optional.ofNullable(compose(opportunityId));
        } catch (RuntimeException failed) {
            log.warn("EdrakQi could not compose a draft for opportunity {}: {}", opportunityId, failed.getMessage());
            return Optional.empty();
        }
    }

    private CandidateComposed compose(UUID opportunityId) {
        var row = opportunities.findById(opportunityId).orElse(null);
        if (row == null || row.state() != OpportunityState.CANDIDATE) {
            return null;
        }
        var caller = CallerIdentity.system(COMPOSED_BY);
        // ADR-088: the core pain first — Helix core, Helix importance, distinct people, then id — read now, so a
        // weighing that landed since the candidate was shaped counts. Each pain that cannot be composed gives way to
        // the next by weight, and the draft says which pain it took and why.
        var ranked = ranked(painRefs(row));
        for (var i = 0; i < ranked.size(); i++) {
            if (ranked.get(i).excluded()) {
                // Contested, with exclusion on (ADR-095 §6.3): never composed from as the core pain.
                continue;
            }
            var painRef = ranked.get(i).ref();
            CandidateDraft draft;
            try {
                draft = composer.compose(painRef, row.experiencePublicId(), caller);
            } catch (RefusedException | com.isc.edrak.pain.PainNotFoundException notComposable) {
                // The next pain the candidate rests on, if any.
                continue;
            }
            draft = draft.withCorePain(com.isc.edrak.pain.CorePain.choice(ranked.subList(i, ranked.size())));
            var composed = new CandidateComposed(draft, row.publicId(), COMPOSED_BY);
            tx.executeWithoutResult(status -> events.publishEvent(composed));
            log.info("{} is a candidate: EdrakQi composed a draft for {} on {} ({} facet(s) missing).",
                    row.publicId(), painRef, row.experiencePublicId(), draft.missingFacets().size());
            return composed;
        }
        log.info("{} is a candidate, and rests on no confirmed pain EdrakQi can compose from.", row.publicId());
        return null;
    }

    /** The pains the candidate rests on, as its shape keeps them: confirmed, by public id. */
    private static List<String> painRefs(OpportunityStore.Row row) {
        var refs = row.pain() == null ? null : row.pain().get("refs");
        if (!(refs instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(java.util.Objects::nonNull).map(String::valueOf).toList();
    }
}
