package com.isc.edrak.enrichment.actor;

import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.DispatcherSelector;
import org.apache.pekko.actor.typed.SupervisorStrategy;
import org.apache.pekko.actor.typed.javadsl.AbstractBehavior;
import org.apache.pekko.actor.typed.javadsl.ActorContext;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Receive;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The guardian of enrichment (ADR-053 amendment 1): a bounded queue in front
 * of a fixed number of Helix calls.
 *
 * <ul>
 *   <li>At most {@code concurrency} {@link EnrichmentJobActor}s run at once,
 *       each on the Helix dispatcher — a pool of its own, so a slow Helix
 *       holds Helix's threads and nobody else's.</li>
 *   <li>Up to {@code capacity} more wait, oldest first. One past that is
 *       failed at once ("queue full"): nobody is made to wait, and nothing
 *       is held in memory without bound.</li>
 *   <li>The same request offered twice (a restart's re-queue, say) is taken
 *       once.</li>
 *   <li>The record-keeping — automatic intake, failing what the queue refused
 *       — is the intake child's, on the blocking dispatcher, restarted if it
 *       crashes; the hourly window outlives a restart of the child.</li>
 * </ul>
 *
 * <p>Nobody asks this actor anything: every message is a {@code tell}. How
 * many wait and run is published through two counters the status reads
 * without a round trip.
 */
public final class EnrichmentSupervisor extends AbstractBehavior<EnrichmentSupervisor.Command> {

    /** The dispatcher every Helix call runs on; configured by {@code EnrichmentDispatcher}. */
    public static final String HELIX_DISPATCHER = "edrak-helix-dispatcher";
    public static final String QUEUE_FULL = "queue full: too many enrichment requests are waiting; ask again later.";

    public sealed interface Command permits Enqueue, Automatic, AutomaticPain, RankPains, WaitingPains, Gaps,
            FacetDraft, Background, Seed, JobDone, PersonaDefinition, Repairs, Adaptation {
    }

    /** A recorded PENDING request, to be run. */
    public record Enqueue(UUID requestId) implements Command {
    }

    /** An experience version was proposed or confirmed: decide on automatic requests. */
    public record Automatic(UUID experienceId, long version) implements Command {
    }

    /** A pain not on the list was proposed (ADR-053 amendment 2): decide on weighing it. */
    public record AutomaticPain(String painRef, long version, String basis) implements Command {

        public AutomaticPain(String painRef, long version) {
            this(painRef, version, null);
        }
    }

    /** A pain was weighed (ADR-090): decide on ranking the confirmed pains competing with it. */
    public record RankPains(String painRef) implements Command {
    }

    /** A held pain names a persona nobody confirmed (owner, 9 November 2026): decide on asking Helix to suggest it. */
    public record PersonaDefinition(String personaCode, String painRef, long painVersion) implements Command {
    }

    /** A pain weighed real and core (ADR-103 amendment 2, P3): decide on asking how it was repaired elsewhere. */
    public record Repairs(String painRef, long painVersion) implements Command {
    }

    /** A repaired case filed (ADR-103 amendment 2, P3): decide on asking how it adapts here. */
    public record Adaptation(String repairsRef) implements Command {
    }

    /** Ask again the weighings that waited for the pains' allowance, as far as it has room. */
    public record WaitingPains() implements Command {
    }

    /**
     * EdrakQi composed a draft with facets nothing fills (fix 4, ADR-074): ask
     * about them, by kind, and answer {@code reply} with the requests that
     * stand for them.
     */
    public record Gaps(UUID experienceId, long version, List<String> kinds,
                       CompletableFuture<List<EnrichmentWork.Asked>> reply) implements Command {
    }

    /**
     * The manufacturing engine asks Helix to draft the facets of a confirmed experience nothing fills (ADR-093), and,
     * among them, its outcome metric and principles: answer {@code reply} with the request that stands for them.
     */
    public record FacetDraft(UUID experienceId, long version, List<String> facets,
                             List<java.util.Map<String, String>> principleChoices,
                             CompletableFuture<List<EnrichmentWork.Asked>> reply) implements Command {
    }

    /** A relationship conversation went on (ADR-053 amendment 3): decide what to ask in its background. */
    public record Background(String sessionPublicId) implements Command {
    }

    /**
     * The automatic requests the record holds for the last hour, from before this start: those the hourly allowance
     * counts, those of them a conversation caused (the background share), and the pains weighed (their own).
     */
    public record Seed(List<Instant> automaticAt, List<Instant> backgroundAt, List<Instant> painWeightAt)
            implements Command {

        public Seed(List<Instant> automaticAt) {
            this(automaticAt, List.of(), List.of());
        }
    }

    private record JobDone(UUID requestId) implements Command {
    }

    /** The two numbers the status shows. */
    public record Gauges(AtomicInteger queued, AtomicInteger running) {

        public Gauges() {
            this(new AtomicInteger(), new AtomicInteger());
        }
    }

    private final EnrichmentWork work;
    private final int capacity;
    private final int concurrency;
    private final Gauges gauges;
    private final ArrayDeque<UUID> queue = new ArrayDeque<>();
    private final Map<UUID, ActorRef<EnrichmentJobActor.Run>> running = new HashMap<>();
    private final ActorRef<EnrichmentIntakeActor.Command> intake;

    public static Behavior<Command> create(EnrichmentWork work, int capacity, int concurrency, RateWindow window,
                                           Gauges gauges) {
        return create(work, capacity, concurrency, window, null, gauges);
    }

    /**
     * @param background the background share of {@code window} (ADR-053 amendment 3); null when there is none
     */
    public static Behavior<Command> create(EnrichmentWork work, int capacity, int concurrency, RateWindow window,
                                           RateWindow background, Gauges gauges) {
        return create(work, capacity, concurrency, window, background, null, gauges);
    }

    /**
     * @param background the background share of {@code window} (ADR-053 amendment 3); null when there is none
     * @param painWeight the pains' allowance, apart from {@code window} (ADR-053 amendment 2); null when a weighing
     *                   takes from {@code window}
     */
    public static Behavior<Command> create(EnrichmentWork work, int capacity, int concurrency, RateWindow window,
                                           RateWindow background, RateWindow painWeight, Gauges gauges) {
        return create(work, capacity, concurrency, window, background, painWeight, null, gauges);
    }

    /**
     * @param personaDefinition the personas' allowance (PERSONA_DEFINITION), apart from the others; null when a
     *                          persona asked about takes from the pains' allowance
     */
    public static Behavior<Command> create(EnrichmentWork work, int capacity, int concurrency, RateWindow window,
                                           RateWindow background, RateWindow painWeight,
                                           RateWindow personaDefinition, Gauges gauges) {
        return create(work, capacity, concurrency, window, background, painWeight, personaDefinition, null, gauges);
    }

    /**
     * @param repairs the repairs' allowance (REPAIRED_EXPERIENCES and ADAPTATION), apart from the others; null when
     *                they take from the pains'
     */
    public static Behavior<Command> create(EnrichmentWork work, int capacity, int concurrency, RateWindow window,
                                           RateWindow background, RateWindow painWeight,
                                           RateWindow personaDefinition, RateWindow repairs, Gauges gauges) {
        return Behaviors.setup(ctx -> new EnrichmentSupervisor(ctx, work, capacity, concurrency, window, background,
                painWeight, personaDefinition, repairs, gauges));
    }

    private EnrichmentSupervisor(ActorContext<Command> ctx, EnrichmentWork work, int capacity, int concurrency,
                                 RateWindow window, RateWindow background, RateWindow painWeight,
                                 RateWindow personaDefinition, RateWindow repairs, Gauges gauges) {
        super(ctx);
        this.work = work;
        this.capacity = capacity;
        this.concurrency = concurrency;
        this.gauges = gauges;
        this.intake = ctx.spawn(Behaviors.supervise(
                                EnrichmentIntakeActor.create(work, window, background, painWeight,
                                        personaDefinition, repairs, ctx.getSelf()))
                        .onFailure(SupervisorStrategy.restartWithBackoff(Duration.ofMillis(200), Duration.ofSeconds(10), 0.2)),
                "intake", DispatcherSelector.blocking());
    }

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Enqueue.class, this::onEnqueue)
                .onMessage(Automatic.class, m -> {
                    intake.tell(new EnrichmentIntakeActor.Consider(m.experienceId(), m.version()));
                    return this;
                })
                .onMessage(AutomaticPain.class, m -> {
                    intake.tell(new EnrichmentIntakeActor.ConsiderPain(m.painRef(), m.version(), m.basis()));
                    return this;
                })
                .onMessage(RankPains.class, m -> {
                    intake.tell(new EnrichmentIntakeActor.ConsiderRank(m.painRef()));
                    return this;
                })
                .onMessage(PersonaDefinition.class, m -> {
                    intake.tell(new EnrichmentIntakeActor.ConsiderPersona(m.personaCode(), m.painRef(),
                            m.painVersion()));
                    return this;
                })
                .onMessage(Repairs.class, m -> {
                    intake.tell(new EnrichmentIntakeActor.ConsiderRepairs(m.painRef(), m.painVersion()));
                    return this;
                })
                .onMessage(Adaptation.class, m -> {
                    intake.tell(new EnrichmentIntakeActor.ConsiderAdaptation(m.repairsRef()));
                    return this;
                })
                .onMessage(WaitingPains.class, m -> {
                    intake.tell(new EnrichmentIntakeActor.WaitingPains());
                    return this;
                })
                .onMessage(Gaps.class, m -> {
                    intake.tell(new EnrichmentIntakeActor.Gaps(m.experienceId(), m.version(), m.kinds(), m.reply()));
                    return this;
                })
                .onMessage(FacetDraft.class, m -> {
                    intake.tell(new EnrichmentIntakeActor.FacetDraft(m.experienceId(), m.version(), m.facets(),
                            m.principleChoices(), m.reply()));
                    return this;
                })
                .onMessage(Background.class, m -> {
                    intake.tell(new EnrichmentIntakeActor.Background(m.sessionPublicId()));
                    return this;
                })
                .onMessage(Seed.class, m -> {
                    intake.tell(new EnrichmentIntakeActor.Seed(m.automaticAt(), m.backgroundAt(), m.painWeightAt()));
                    return this;
                })
                .onMessage(JobDone.class, this::onJobDone)
                .build();
    }

    private Behavior<Command> onEnqueue(Enqueue m) {
        var id = m.requestId();
        if (running.containsKey(id) || queue.contains(id)) {
            return this;
        }
        if (running.size() < concurrency) {
            start(id);
        } else if (queue.size() < capacity) {
            queue.addLast(id);
        } else {
            getContext().getLog().warn("Enrichment queue full ({} waiting, {} running); request {} fails.",
                    queue.size(), running.size(), id);
            intake.tell(new EnrichmentIntakeActor.Reject(id, QUEUE_FULL));
        }
        publish();
        return this;
    }

    private Behavior<Command> onJobDone(JobDone m) {
        running.remove(m.requestId());
        while (running.size() < concurrency && !queue.isEmpty()) {
            start(queue.pollFirst());
        }
        publish();
        return this;
    }

    private void start(UUID id) {
        var child = getContext().spawn(EnrichmentJobActor.create(id, work), "job-" + id,
                DispatcherSelector.fromConfig(HELIX_DISPATCHER));
        getContext().watchWith(child, new JobDone(id));
        running.put(id, child);
    }

    private void publish() {
        gauges.queued().set(queue.size());
        gauges.running().set(running.size());
    }
}
