package com.isc.edrak.enrichment.actor;

import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.javadsl.Behaviors;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The record-keeping half of the supervisor, on the blocking dispatcher:
 * deciding on automatic requests (which reads and writes the record) and
 * failing the requests the queue had no room for. One at a time, so the
 * hourly window and the "once per version and kind" check never race.
 */
final class EnrichmentIntakeActor {

    private EnrichmentIntakeActor() {
    }

    sealed interface Command permits Consider, ConsiderPain, ConsiderRank, WaitingPains, Gaps, FacetDraft, Background,
            Reject, Seed, ConsiderPersona, ConsiderRepairs, ConsiderAdaptation {
    }

    record Consider(UUID experienceId, long version) implements Command {
    }

    /** @param basis why it is weighed (ADR-090): NEW (or null), CONFIRMED, CATCHUP or DEMAND:n */
    record ConsiderPain(String painRef, long version, String basis) implements Command {
    }

    /** A pain was weighed (ADR-090): decide on ranking the pains competing with it. */
    record ConsiderRank(String painRef) implements Command {
    }

    /** A held pain names a persona nobody confirmed: decide on asking Helix to suggest it (PERSONA_DEFINITION). */
    record ConsiderPersona(String personaCode, String painRef, long painVersion) implements Command {
    }

    /** A pain weighed real and core: decide on asking how it was repaired elsewhere (REPAIRED_EXPERIENCES). */
    record ConsiderRepairs(String painRef, long painVersion) implements Command {
    }

    /** A repaired case filed: decide on asking how it adapts here (ADAPTATION). */
    record ConsiderAdaptation(String repairsRef) implements Command {
    }

    /** Time to ask again the weighings that waited for the pains' allowance. */
    record WaitingPains() implements Command {
    }

    /** A composed draft's gaps (fix 4, ADR-074): the answer goes back to whoever composed it. */
    record Gaps(UUID experienceId, long version, List<String> kinds,
                CompletableFuture<List<EnrichmentWork.Asked>> reply) implements Command {
    }

    /** The manufacturing engine's facets to draft (ADR-093): the answer goes back to the engine. */
    record FacetDraft(UUID experienceId, long version, List<String> facets, List<Map<String, String>> principleChoices,
                      CompletableFuture<List<EnrichmentWork.Asked>> reply) implements Command {
    }

    /** A conversation went on (ADR-053 amendment 3): decide what to ask in its background. */
    record Background(String sessionPublicId) implements Command {
    }

    record Reject(UUID requestId, String why) implements Command {
    }

    record Seed(List<Instant> automaticAt, List<Instant> backgroundAt, List<Instant> painWeightAt)
            implements Command {
    }

    /**
     * @param background the background share of {@code window}; null when there is none, and then a background ask
     *                   takes from {@code window} alone
     * @param painWeight the pains' allowance, apart from {@code window}; null when there is none, and then a weighing
     *                   takes from {@code window}
     */
    static Behavior<Command> create(EnrichmentWork work, RateWindow window, RateWindow background,
                                    RateWindow painWeight, ActorRef<EnrichmentSupervisor.Command> supervisor) {
        return create(work, window, background, painWeight, null, supervisor);
    }

    /**
     * @param personaDefinition the personas' allowance (PERSONA_DEFINITION); null when it takes from the pains'
     */
    static Behavior<Command> create(EnrichmentWork work, RateWindow window, RateWindow background,
                                    RateWindow painWeight, RateWindow personaDefinition,
                                    ActorRef<EnrichmentSupervisor.Command> supervisor) {
        return create(work, window, background, painWeight, personaDefinition, null, supervisor);
    }

    /**
     * @param repairs the repairs' allowance (REPAIRED_EXPERIENCES and ADAPTATION, ADR-103 amendment 2, P3); null
     *                when they take from the pains'
     */
    static Behavior<Command> create(EnrichmentWork work, RateWindow window, RateWindow background,
                                    RateWindow painWeight, RateWindow personaDefinition, RateWindow repairs,
                                    ActorRef<EnrichmentSupervisor.Command> supervisor) {
        var pains = painWeight == null ? window : painWeight;
        var personas = personaDefinition == null ? pains : personaDefinition;
        var repaired = repairs == null ? pains : repairs;
        return Behaviors.receive(Command.class)
                .onMessage(Consider.class, m -> {
                    for (var id : work.admitAutomatic(m.experienceId(), m.version(), window)) {
                        supervisor.tell(new EnrichmentSupervisor.Enqueue(id));
                    }
                    return Behaviors.same();
                })
                .onMessage(ConsiderPain.class, m -> {
                    for (var id : work.admitPainWeight(m.painRef(), m.version(), m.basis(), pains)) {
                        supervisor.tell(new EnrichmentSupervisor.Enqueue(id));
                    }
                    return Behaviors.same();
                })
                .onMessage(ConsiderRank.class, m -> {
                    for (var id : work.admitPainRank(m.painRef(), pains)) {
                        supervisor.tell(new EnrichmentSupervisor.Enqueue(id));
                    }
                    return Behaviors.same();
                })
                .onMessage(ConsiderPersona.class, m -> {
                    for (var id : work.admitPersonaDefinition(m.personaCode(), m.painRef(), m.painVersion(),
                            personas)) {
                        supervisor.tell(new EnrichmentSupervisor.Enqueue(id));
                    }
                    return Behaviors.same();
                })
                .onMessage(ConsiderRepairs.class, m -> {
                    for (var id : work.admitRepairs(m.painRef(), m.painVersion(), repaired)) {
                        supervisor.tell(new EnrichmentSupervisor.Enqueue(id));
                    }
                    return Behaviors.same();
                })
                .onMessage(ConsiderAdaptation.class, m -> {
                    for (var id : work.admitAdaptation(m.repairsRef(), repaired)) {
                        supervisor.tell(new EnrichmentSupervisor.Enqueue(id));
                    }
                    return Behaviors.same();
                })
                .onMessage(WaitingPains.class, m -> {
                    for (var id : work.admitWaitingPainWeights(pains)) {
                        supervisor.tell(new EnrichmentSupervisor.Enqueue(id));
                    }
                    return Behaviors.same();
                })
                .onMessage(Gaps.class, m -> {
                    try {
                        var asked = work.admitGaps(m.experienceId(), m.version(), m.kinds(), window);
                        for (var a : asked) {
                            if (a.admitted()) {
                                supervisor.tell(new EnrichmentSupervisor.Enqueue(a.requestId()));
                            }
                        }
                        m.reply().complete(asked);
                    } catch (RuntimeException failed) {
                        m.reply().completeExceptionally(failed);
                    }
                    return Behaviors.same();
                })
                .onMessage(FacetDraft.class, m -> {
                    try {
                        var asked = work.admitFacetDraft(m.experienceId(), m.version(), m.facets(),
                                m.principleChoices(), window);
                        for (var a : asked) {
                            if (a.admitted()) {
                                supervisor.tell(new EnrichmentSupervisor.Enqueue(a.requestId()));
                            }
                        }
                        m.reply().complete(asked);
                    } catch (RuntimeException failed) {
                        m.reply().completeExceptionally(failed);
                    }
                    return Behaviors.same();
                })
                .onMessage(Background.class, m -> {
                    for (var id : work.admitBackground(m.sessionPublicId(), window, background)) {
                        supervisor.tell(new EnrichmentSupervisor.Enqueue(id));
                    }
                    return Behaviors.same();
                })
                .onMessage(Reject.class, m -> {
                    work.reject(m.requestId(), m.why());
                    return Behaviors.same();
                })
                .onMessage(Seed.class, m -> {
                    window.seed(m.automaticAt());
                    if (background != null && m.backgroundAt() != null) {
                        background.seed(m.backgroundAt());
                    }
                    if (painWeight != null && m.painWeightAt() != null) {
                        painWeight.seed(m.painWeightAt());
                    }
                    return Behaviors.same();
                })
                .build();
    }
}
