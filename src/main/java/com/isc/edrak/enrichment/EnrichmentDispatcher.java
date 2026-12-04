package com.isc.edrak.enrichment;

import com.isc.edrak.enrichment.actor.EnrichmentSupervisor;
import com.isc.edrak.enrichment.actor.EnrichmentWork;
import com.isc.edrak.enrichment.actor.RateWindow;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;
import org.apache.pekko.actor.typed.ActorSystem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Where enrichment hands over to the actors (ADR-053 amendment 1). Owns the
 * enrichment actor system for the service's lifetime, as
 * {@code IngestionDispatcher} owns ingestion's.
 *
 * <p>Every method a caller reaches is a {@code tell} and returns at once: no
 * request thread, chat turn, tool call or outbox transaction ever waits here
 * for Helix. The Helix calls themselves run on {@value EnrichmentSupervisor#HELIX_DISPATCHER},
 * a fixed pool configured below — never Spring's executors, never the common
 * pool, never the caller's thread.
 */
@Component
public class EnrichmentDispatcher implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(EnrichmentDispatcher.class);

    private final ActorSystem<EnrichmentSupervisor.Command> system;
    private final EnrichmentSupervisor.Gauges gauges = new EnrichmentSupervisor.Gauges();
    private final EnrichmentWorker worker;
    private final EnrichmentProperties properties;
    private final ExternalAdvisor advisor;

    /**
     * @param personaDefinitionPerHour personas Helix is asked to suggest automatically per rolling hour
     *                                 (PERSONA_DEFINITION; the owner, 9 November 2026), an allowance of their own
     * @param repairsPerHour           asks of how a pain was repaired elsewhere and how a case adapts here
     *                                 (REPAIRED_EXPERIENCES, ADAPTATION; ADR-103 amendment 2, P3), together, per
     *                                 rolling hour
     */
    public EnrichmentDispatcher(EnrichmentWorker worker, EnrichmentProperties properties, ExternalAdvisor advisor,
                                Clock clock,
                                @org.springframework.beans.factory.annotation.Value(
                                        "${edrak.enrichment.persona-definition-per-hour:5}")
                                int personaDefinitionPerHour,
                                @org.springframework.beans.factory.annotation.Value(
                                        "${edrak.enrichment.repairs-per-hour:10}")
                                int repairsPerHour) {
        this.worker = worker;
        this.properties = properties;
        this.advisor = advisor;
        this.system = ActorSystem.create(
                EnrichmentSupervisor.create(worker, properties.queue(), properties.concurrency(),
                        new RateWindow(properties.autoPerHour(), clock),
                        new RateWindow(properties.backgroundPerHour(), clock),
                        new RateWindow(properties.painWeightPerHour(), clock),
                        new RateWindow(Math.max(0, personaDefinitionPerHour), clock),
                        new RateWindow(Math.max(0, repairsPerHour), clock), gauges),
                "edrak-enrichment", config(properties.helixThreads()));
    }

    /**
     * The actor system's configuration: the application's own, plus the Helix
     * dispatcher — a fixed pool of {@code threads}, one message at a time per
     * actor, so a blocked Helix call holds one of these threads and nothing
     * else.
     */
    public static Config config(int threads) {
        return ConfigFactory.parseString("""
                %s {
                  type = Dispatcher
                  executor = "thread-pool-executor"
                  thread-pool-executor { fixed-pool-size = %d }
                  throughput = 1
                }
                """.formatted(EnrichmentSupervisor.HELIX_DISPATCHER, threads)).withFallback(ConfigFactory.load());
    }

    /** A recorded PENDING request, committed: queue it. */
    public void enqueue(UUID requestId) {
        system.tell(new EnrichmentSupervisor.Enqueue(requestId));
    }

    /**
     * An experience version was proposed or confirmed and that is committed:
     * the actors decide whether to ask about it. Nothing is read or written
     * here; when automatic enrichment is off or Helix is not configured,
     * nothing is even told.
     */
    public void automatic(UUID experienceId, long version) {
        if (!automaticOn()) {
            return;
        }
        system.tell(new EnrichmentSupervisor.Automatic(experienceId, version));
    }

    /**
     * A pain not on the list was proposed and that is committed (ADR-053
     * amendment 2): the actors decide whether to ask for its weight, under the
     * pains' own allowance. As for an experience, nothing is told when
     * automatic enrichment is off.
     */
    public void painWeight(String painRef, long version) {
        painWeight(painRef, version, null);
    }

    /**
     * A pain is to be weighed on a basis (ADR-090): CONFIRMED, CATCHUP or DEMAND:n; null or NEW as
     * {@link #painWeight(String, long)}. The actors decide, under the pains' allowance.
     */
    public void painWeight(String painRef, long version, String basis) {
        if (!automaticOn()) {
            return;
        }
        system.tell(new EnrichmentSupervisor.AutomaticPain(painRef, version, basis));
    }

    /**
     * A pain's confirmation on Helix's weighing was held back by a persona nobody confirmed, and that is committed
     * (the owner, 9 November 2026): the actors decide whether to ask Helix to suggest the persona, under the personas'
     * own allowance. Nothing is told when automatic enrichment is off or Helix is not configured.
     */
    public void personaDefinition(String personaCode, String painRef, long painVersion) {
        if (!automaticOn() || personaCode == null || painRef == null) {
            return;
        }
        system.tell(new EnrichmentSupervisor.PersonaDefinition(personaCode, painRef, painVersion));
    }

    /**
     * A pain was weighed real and core and that is committed (ADR-103 amendment 2, P3): the actors decide whether to
     * ask how experiences elsewhere that failed the same way were repaired, under the repairs' allowance.
     */
    public void repairs(String painRef, long painVersion) {
        if (!automaticOn() || painRef == null) {
            return;
        }
        system.tell(new EnrichmentSupervisor.Repairs(painRef, painVersion));
    }

    /**
     * Repaired cases were filed ({@code repairsRef}, the REPAIRED_EXPERIENCES ENR-) and that is committed: the actors
     * decide whether to ask how the strongest adapts here.
     */
    public void adaptation(String repairsRef) {
        if (!automaticOn() || repairsRef == null) {
            return;
        }
        system.tell(new EnrichmentSupervisor.Adaptation(repairsRef));
    }

    /** A pain was weighed (ADR-090): the actors decide whether to rank the confirmed pains competing with it. */
    public void rankPains(String painRef) {
        if (!automaticOn() || painRef == null) {
            return;
        }
        system.tell(new EnrichmentSupervisor.RankPains(painRef));
    }

    /**
     * The weighings that waited for the pains' allowance are asked again, as
     * far as the hour has room. On a schedule of its own, so a weighing waits
     * for the next hour rather than being lost, and the record is what is
     * read: a weighing that waited through a restart is still asked.
     */
    @Scheduled(fixedDelayString = "${edrak.enrichment.pain-weight-retry-every:PT5M}",
            initialDelayString = "${edrak.enrichment.pain-weight-retry-every:PT5M}")
    public void waitingPainWeights() {
        if (!automaticOn()) {
            return;
        }
        system.tell(new EnrichmentSupervisor.WaitingPains());
    }

    /**
     * EdrakQi composed a draft whose facets nothing fills (fix 4, ADR-074):
     * Helix is asked about them, by kind, under the same switch, ceiling and
     * hourly allowance as every automatic request, once per experience version
     * and kind. Returns the requests that stand for the kinds — asked now or
     * before — as soon as the intake actor has decided, waiting at most
     * {@code patience}; Helix's answers arrive later, PROPOSED at 0.5, as
     * they always do. Empty when automatic enrichment is off, or when the
     * decision did not come in time (the requests are still recorded).
     */
    public List<EnrichmentWork.Asked> fillGaps(UUID experienceId, long version, List<EnrichmentKind> kinds,
                                               Duration patience) {
        if (!automaticOn() || kinds == null || kinds.isEmpty()) {
            return List.of();
        }
        var reply = new CompletableFuture<List<EnrichmentWork.Asked>>();
        system.tell(new EnrichmentSupervisor.Gaps(experienceId, version,
                kinds.stream().map(Enum::name).distinct().toList(), reply));
        try {
            return reply.get(patience.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (ExecutionException | TimeoutException notInTime) {
            log.warn("The gaps of a draft for {} v{} were not decided in time: {}", experienceId, version,
                    notInTime.getMessage());
            return List.of();
        }
    }

    /**
     * The manufacturing engine (ADR-093): Helix is asked to draft the facets of a confirmed experience that nothing on
     * the record and no suggestion it already made fills, under the same switch, ceiling and hourly allowance as every
     * automatic request, once per experience version and facet set. Returns the request that stands for them, waiting
     * at most {@code patience} for the intake actor's decision; empty when automatic enrichment is off or the decision
     * did not come in time (the request is still recorded, and the next sweep finds it).
     *
     * @param facets           facet codes, with {@code outcome-metric} and {@code principles} when they are wanted
     * @param principleChoices ISC's confirmed principles to choose from: {@code {code, title}} each, nothing else
     */
    public List<EnrichmentWork.Asked> draftFacets(UUID experienceId, long version, List<String> facets,
                                                  List<java.util.Map<String, String>> principleChoices,
                                                  Duration patience) {
        if (!automaticOn() || facets == null || facets.isEmpty()) {
            return List.of();
        }
        var reply = new CompletableFuture<List<EnrichmentWork.Asked>>();
        system.tell(new EnrichmentSupervisor.FacetDraft(experienceId, version,
                facets.stream().distinct().sorted().toList(),
                principleChoices == null ? List.of() : List.copyOf(principleChoices), reply));
        try {
            return reply.get(patience.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (ExecutionException | TimeoutException notInTime) {
            log.warn("The facet draft for {} v{} was not decided in time: {}", experienceId, version,
                    notInTime.getMessage());
            return List.of();
        }
    }

    /**
     * A relationship conversation went on and that is committed (ADR-053 amendment 3): the actors decide what to ask
     * Helix in its background. Nothing is read or written here; nothing is told when automatic or background
     * enrichment is off, or Helix is not configured.
     */
    public void background(String sessionPublicId) {
        if (!backgroundOn() || sessionPublicId == null || sessionPublicId.isBlank()) {
            return;
        }
        system.tell(new EnrichmentSupervisor.Background(sessionPublicId));
    }

    /** Background enrichment is on only when automatic enrichment is, and its own switch too. */
    public boolean backgroundOn() {
        return properties.backgroundOn() && advisor.readiness().configured();
    }

    /** Automatic enrichment is on only when switched on and Helix is configured. */
    public boolean automaticOn() {
        return properties.auto() && advisor.readiness().configured();
    }

    /** Whether one more request would be refused for want of room; checked before a request is recorded. */
    public boolean full() {
        return gauges.queued().get() >= properties.queue() && gauges.running().get() >= properties.concurrency();
    }

    public int queued() {
        return gauges.queued().get();
    }

    public int running() {
        return gauges.running().get();
    }

    /**
     * After a start: what the last run left open is picked up — PENDING
     * requests queued again, RUNNING ones failed as interrupted (an automatic
     * one asked again once) — and the hourly allowance is seeded from the
     * record. Only when Helix is configured: otherwise every request would
     * fail for a reason the next configured start does not have.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStart() {
        if (!properties.recoverOnStart() || !advisor.readiness().configured()) {
            return;
        }
        recover();
    }

    /** {@link #recoverOnStart()}'s work, callable on its own. */
    public void recover() {
        try {
            var recovery = worker.recover();
            system.tell(new EnrichmentSupervisor.Seed(recovery.automaticLastHour(), recovery.backgroundLastHour(),
                    recovery.painWeightLastHour()));
            recovery.toQueue().forEach(this::enqueue);
            if (!recovery.toQueue().isEmpty()) {
                log.info("Enrichment picked up {} request(s) left open by the last stop.", recovery.toQueue().size());
            }
        } catch (RuntimeException failure) {
            log.warn("Enrichment could not pick up what the last stop left open: {}", failure.getMessage());
        }
    }

    @Override
    public void destroy() {
        system.terminate();
    }
}
