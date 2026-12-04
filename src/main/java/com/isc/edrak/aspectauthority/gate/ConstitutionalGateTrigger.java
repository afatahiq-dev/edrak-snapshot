package com.isc.edrak.aspectauthority.gate;

import com.isc.edrak.aspectauthority.CapabilityAuthorityProperties;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxEventRecorded;
import org.apache.pekko.actor.typed.ActorSystem;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * When EdrakQi's constitutional gate is evaluated on its own (ADR-068), modelled on the opportunity evaluator: on an
 * actor of its own ({@code edrak-constitutional-gate}), after the change that matters is committed, so nothing a
 * person, an agent or a directive waits on runs here.
 *
 * <ul>
 *   <li>knowledge is confirmed: every experience it is bound to (tagged {@code experience:<EXP>}, or cited);</li>
 *   <li>an experience or its assembly is confirmed: that experience;</li>
 *   <li>an opportunity becomes a candidate or is taken up: the experiences it rests on;</li>
 *   <li>a persona, an outcome, a decision or a principle is confirmed (a vision statement is a principle in the
 *       vision scope): a sweep, since any experience may rest on it;</li>
 *   <li>and a scheduled sweep every {@code sweepInterval} over confirmed experiences with a confirmed assembly and no
 *       open build request, at most {@code sweepCap} per run, the longest unevaluated first. In dry run (ADR-089)
 *       the sweep takes every confirmed experience with no open build request, assembly or not, so each carries a
 *       verdict for the dry-run review.</li>
 * </ul>
 *
 * <p>Inert unless ADR-068 is switched on: off, nothing is evaluated automatically (a person may still ask).
 * Requests are coalesced: what arrives while a run is going is answered by the next one.
 */
@Component
public class ConstitutionalGateTrigger implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ConstitutionalGateTrigger.class);

    /** Changes any experience may rest on: answered by a sweep. */
    static final Set<EventType> SWEEP_EVENTS = Set.of(EventType.PERSONA_CONFIRMED, EventType.OUTCOME_CONFIRMED,
            EventType.DECISION_CONFIRMED, EventType.PRINCIPLE_CONFIRMED);
    /** Changes of one object, resolved to the experiences it bears on. */
    static final Set<EventType> TARGETED_EVENTS = Set.of(EventType.KNOWLEDGE_CONFIRMED, EventType.EXPERIENCE_CONFIRMED,
            EventType.ASSEMBLY_CONFIRMED, EventType.OPPORTUNITY_PROPOSED, EventType.OPPORTUNITY_MOVED);

    private record Run(String because) {
    }

    private final ConstitutionalGate gate;
    private final ConstitutionalGateVerdicts verdicts;
    private final CapabilityAuthorityProperties switches;
    private final ConstitutionalGateProperties properties;
    private final JdbcTemplate jdbc;
    private final Set<OutboxEventRecorded> pending = new LinkedHashSet<>();
    private final AtomicBoolean sweep = new AtomicBoolean();
    private final AtomicInteger completed = new AtomicInteger();
    private volatile ActorSystem<Run> system;

    public ConstitutionalGateTrigger(ConstitutionalGate gate, ConstitutionalGateVerdicts verdicts,
                                     CapabilityAuthorityProperties switches, ConstitutionalGateProperties properties,
                                     JdbcTemplate jdbc) {
        this.gate = gate;
        this.verdicts = verdicts;
        this.switches = switches;
        this.properties = properties;
        this.jdbc = jdbc;
    }

    /** Runs finished since start: what a test waits on. */
    public int completed() {
        return completed.get();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRecorded(OutboxEventRecorded changed) {
        if (!switches.on()) {
            return;
        }
        if (SWEEP_EVENTS.contains(changed.eventType())) {
            requestSweep(changed.eventType().name().toLowerCase());
        } else if (TARGETED_EVENTS.contains(changed.eventType())) {
            synchronized (pending) {
                pending.add(changed);
            }
            system().tell(new Run(changed.eventType().name().toLowerCase()));
        }
    }

    @Scheduled(fixedDelayString = "${edrak.capability-authority.gate.sweep-interval:PT1H}",
            initialDelayString = "${edrak.capability-authority.gate.sweep-initial-delay:PT5M}")
    public void scheduledSweep() {
        if (switches.on()) {
            requestSweep("scheduled sweep");
        }
    }

    /** Ask for a sweep; returns at once. Does nothing while ADR-068 is off. */
    public void requestSweep(String because) {
        if (!switches.on()) {
            return;
        }
        sweep.set(true);
        system().tell(new Run(because));
    }

    private Behavior<Run> behaviour() {
        return Behaviors.receive(Run.class).onMessage(Run.class, m -> {
            try {
                run(m.because());
            } catch (RuntimeException failed) {
                log.warn("Constitutional gate run failed ({}): {}", m.because(), failed.getMessage());
            } finally {
                completed.incrementAndGet();
            }
            return Behaviors.same();
        }).build();
    }

    /** One run: the targeted experiences first, then a sweep if one was asked for. */
    void run(String because) {
        List<OutboxEventRecorded> events;
        synchronized (pending) {
            events = List.copyOf(pending);
            pending.clear();
        }
        var refs = new LinkedHashSet<String>();
        for (var e : events) {
            refs.addAll(experiencesOf(e));
        }
        if (sweep.getAndSet(false)) {
            // Dry run (ADR-089): every confirmed experience, with or without a confirmed assembly, so each has a
            // verdict saying why it would not pass yet.
            refs.addAll(switches.dryRun() ? verdicts.sweepCandidates(properties.sweepCap(), true)
                    : verdicts.sweepCandidates(properties.sweepCap()));
        }
        for (var ref : refs) {
            if (!confirmed(ref)) {
                continue;
            }
            try {
                gate.evaluate(ref, null, because, true).ifPresent(v -> {
                    if (v.passed() || !v.reasons().isEmpty()) {
                        log.debug("Constitutional gate on {} v{}: {} {}", ref, v.experienceVersion(), v.verdict(), v.reasons());
                    }
                });
            } catch (RuntimeException failed) {
                log.warn("Constitutional gate could not evaluate {} ({}): {}", ref, because, failed.getMessage());
            }
        }
    }

    /** The experiences one committed change bears on. */
    List<String> experiencesOf(OutboxEventRecorded e) {
        var ref = e.aggregatePublicId();
        if (ref == null) {
            return List.of();
        }
        return switch (e.eventType()) {
            case EXPERIENCE_CONFIRMED -> List.of(ref);
            case ASSEMBLY_CONFIRMED -> jdbc.queryForList("SELECT e.public_id FROM assembly a JOIN experience e "
                    + "ON e.id = a.experience_id WHERE a.public_id = ?", String.class, ref);
            case KNOWLEDGE_CONFIRMED -> jdbc.queryForList("""
                    SELECT substring(c FROM 12) FROM knowledge_version kv JOIN knowledge_entry k ON k.id = kv.knowledge_id,
                           unnest(kv.concept_codes) c
                    WHERE k.public_id = ? AND kv.state = 'CONFIRMED' AND c LIKE 'experience:%'
                    UNION
                    SELECT e.public_id FROM experience e JOIN experience_version v ON v.experience_id = e.id
                    WHERE v.state = 'CONFIRMED' AND ? = ANY(v.knowledge_refs)""", String.class, ref, ref);
            case OPPORTUNITY_PROPOSED, OPPORTUNITY_MOVED -> jdbc.queryForList("""
                    SELECT unnest(array_prepend(experience_public_id, folded_experiences)) FROM opportunity
                    WHERE public_id = ? AND state IN ('CANDIDATE', 'TAKEN_UP')""", String.class, ref);
            default -> List.of();
        };
    }

    private boolean confirmed(String ref) {
        var n = jdbc.queryForObject("SELECT count(*) FROM experience e JOIN experience_version v ON v.experience_id = e.id "
                + "WHERE e.public_id = ? AND v.state = 'CONFIRMED'", Long.class, ref);
        return n != null && n > 0;
    }

    private ActorSystem<Run> system() {
        var s = system;
        if (s == null) {
            synchronized (this) {
                s = system;
                if (s == null) {
                    s = ActorSystem.create(behaviour(), "edrak-constitutional-gate");
                    system = s;
                }
            }
        }
        return s;
    }

    @Override
    public void destroy() {
        var s = system;
        if (s != null) {
            s.terminate();
        }
    }
}
