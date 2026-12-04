package com.isc.edrak.session.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * The telemetry of ARP-001 v1.1 §16 — WP8. Every series exists from start-up
 * so a dashboard can be drawn before the first event; the ones that belong
 * to a later phase (semantic interventions, ambiguities, capability agents)
 * exist at zero and say so in their description.
 *
 * <pre>
 *  sessions_active / opened_total / resumed_total      edrak.sessions.active / .opened / .resumed        (WP1)
 *  interventions_total{type,priority,phase}            edrak.interventions                               (activation step; registered here)
 *  interventions_acknowledged_total                    edrak.interventions.acknowledged
 *  interventions_suppressed_total{reason}              edrak.interventions.suppressed
 *  proposals_created/confirmed/rejected/deferred_total edrak.proposals.created / .confirmed / .rejected / .deferred   (from the audit record)
 *  contradictions_open                                 edrak.contradictions.open                         (gauge, from the record)
 *  ambiguities_open                                    edrak.ambiguities.open                            (Phase 2; zero)
 *  authority_blocks_total                              edrak.authority.blocks{action}                    (from denied audit rows)
 *  constitution_concerns_total{principle,severity}     edrak.constitution.concerns                       (from the critic)
 *  capability_interviews/profiles/negotiations         edrak.capability.*                                (Phase 3; zero)
 *  event_delivery_lag_ms                               edrak.session.event.delivery.lag                  (WP2)
 *  intervention_latency_ms                             edrak.intervention.latency                        (activation step; registered here)
 *  session_resume_gap_events                           edrak.session.resume.gap.events                   (summary of events replayed on resume)
 *  (ADR-066) unacknowledged asks, from the log         edrak.session.events.pending{sessions} / .outstanding (gauges, read from the database)
 *  (ADR-066) resume loops broken                       edrak.session.resume.loops / .loop.events{outcome}
 * </pre>
 */
@Component
public class RelationshipMetrics {

    public static final List<String> INTERVENTION_TYPES = List.of(
            "RELEVANT_KNOWLEDGE", "CONTRADICTION", "AMBIGUITY", "KNOWLEDGE_GAP", "CONFIRMATION_REQUIRED",
            "AUTHORITY_REQUIRED", "CONSTITUTION_CONCERN", "PREVIOUS_EXPERIENCE", "RELATIONSHIP_DISCOVERY",
            "SUPERSESSION_IMPACT", "CAPABILITY_OPPORTUNITY",
            // Fix 3: raised only at INFO, so their series exist from start-up like the others'.
            "ACQUISITION_REQUEST", "PAIN_WEIGHED", "PAIN_NOT_WEIGHED",
            // Owner, 30 Nov 2026: the agent is told whenever its pain is confirmed or ruled core.
            "PAIN_CONFIRMED",
            // Fix 4 (ADR-074): the negotiation's three notices to its parties.
            "OFFER", "COUNTER_OFFER", "AGREEMENT",
            // The line's gap 7 (19 Oct 2026): EdrakQi asks a party for the decision the critic requires.
            "DECISION_REQUEST",
            // Helix's suggestions (owner, 18 Oct 2026): what is worth asking people about in an area.
            "SUGGESTED_PROBE",
            // Owner, 19 Oct 2026: what a person said and nobody proposed; EdrakQi asks the agent to propose it.
            "UNRECORDED_WORDS",
            // ADR-106 (25 Nov 2026): EdrakQi delegates revealing the pain of a run that failed the customer.
            "PAIN_REVELATION_REQUEST",
            // ADR-089 (31 Oct 2026): the build request to the builder, raised under ARP-001 v1.1. It was raised on
            // production without a series of its own; ADR-094's tests were the first in the suite to raise one.
            "BUILD_REQUEST",
            // A withdrawn build request said once in each conversation it reached (V138).
            "BUILD_WITHDRAWN",
            // Owner, 22 Oct 2026 (ADR-077): an expert's pain offered to a customer conversation, as a question.
            "EXPERT_PAIN_NEARBY",
            // Owner, 7 Nov 2026: the declared area does not cover what the conversation states.
            "AREA_MISFIT");

    private final MeterRegistry registry;
    private final Counter acknowledged;
    private final Timer interventionLatency;
    private final DistributionSummary resumeGap;
    private final DistributionSummary previousExperienceSimilarity;
    private final DistributionSummary previousExperienceBlended;
    private final Counter proposalsCreated;
    private final Counter proposalsConfirmed;
    private final Counter proposalsRejected;
    private final Counter proposalsDeferred;

    public RelationshipMetrics(MeterRegistry registry, JdbcTemplate jdbc) {
        this.registry = registry;
        for (var type : INTERVENTION_TYPES) {
            Counter.builder("edrak.interventions").tags("type", type, "priority", "INFO", "phase", "DETERMINISTIC")
                    .description("Interventions emitted (ARP-001 §6); semantic ones arrive with WP3").register(registry);
        }
        this.acknowledged = Counter.builder("edrak.interventions.acknowledged").description("Interventions the agent acknowledged").register(registry);
        for (var reason : List.of("duplicate", "not_material", "no_open_session", "phase_not_qualified")) {
            Counter.builder("edrak.interventions.suppressed").tag("reason", reason).description("Interventions withheld, by reason (§6.2)").register(registry);
        }
        this.proposalsCreated = Counter.builder("edrak.proposals.created").description("Governed proposals written (knowledge, experience, decision, learning, relationship)").register(registry);
        this.proposalsConfirmed = Counter.builder("edrak.proposals.confirmed").description("Proposals confirmed by an authority").register(registry);
        this.proposalsRejected = Counter.builder("edrak.proposals.rejected").description("Proposals rejected by an authority").register(registry);
        this.proposalsDeferred = Counter.builder("edrak.proposals.deferred").description("Proposals deferred — a disposition, still PROPOSED (§7.1)").register(registry);
        Gauge.builder("edrak.contradictions.open", () -> {
                    var n = jdbc.queryForObject("select count(*) from knowledge_relationship where relationship_type = 'CONTRADICTS' and state = 'CONFIRMED' and resolved_in_favour_of is null", Long.class);
                    return n == null ? 0 : n;
                }).description("Acknowledged contradictions not yet resolved (ADR-038)").register(registry);
        Gauge.builder("edrak.ambiguities.open", () -> 0).description("Open ambiguities — Phase 2 (WP3); zero until qualified").register(registry);
        for (var action : List.of("KNOWLEDGE_CONFIRMED", "KNOWLEDGE_REJECTED", "SESSION_REFUSED", "PROPOSAL_DEFERRED", "RELATIONSHIP_CONFIRMED")) {
            Counter.builder("edrak.authority.blocks").tag("action", action).description("Acts refused for want of authority (denied audit rows)").register(registry);
        }
        Counter.builder("edrak.capability.interviews").description("Capability-agent interviews — Phase 3; zero until the Hub M0").register(registry);
        for (var state : List.of("DISCOVERED", "PROFILE_PROPOSED", "CONFIRMED", "PUBLISHED", "ACTIVE", "RETIRED")) {
            Gauge.builder("edrak.capability.profiles", () -> 0).tag("state", state).description("Capability profiles by state — Phase 3").register(registry);
        }
        Counter.builder("edrak.capability.negotiations").description("Capability negotiations — Phase 3").register(registry);
        this.interventionLatency = Timer.builder("edrak.intervention.latency")
                .description("From the triggering change to the intervention on the record (§16 intervention_latency_ms)")
                .publishPercentileHistogram()   // buckets, so a p95 can be read with histogram_quantile (dashboard panel 4)
                .register(registry);
        // R4 (2026-09-15): the PREVIOUS_EXPERIENCE floor is a pilot calibration, tuned from evidence —
        // so every check records the top match's semantic factor and blended score, raised or not.
        this.previousExperienceSimilarity = DistributionSummary.builder("edrak.intervention.previous_experience.semantic")
                .description("Semantic factor of the top experience match at every synced-turn check, raised or not (R4 calibration evidence)")
                .publishPercentileHistogram().register(registry);
        this.previousExperienceBlended = DistributionSummary.builder("edrak.intervention.previous_experience.blended")
                .description("Blended score of the top experience match at every synced-turn check (R4 calibration evidence)")
                .publishPercentileHistogram().register(registry);
        this.resumeGap = DistributionSummary.builder("edrak.session.resume.gap.events").description("Events replayed to an agent on resume (§16 session_resume_gap_events)").register(registry);
        // ADR-066: read from the log on every scrape, so the series and the
        // database cannot disagree. Split by whether the session is still open,
        // because an unacknowledged ask in a closed conversation can no longer
        // be answered and is a different problem from one in a live one.
        for (var open : List.of(true, false)) {
            Gauge.builder("edrak.session.events.pending", () -> unacknowledged(jdbc, open))
                    .tag("sessions", open ? "open" : "closed")
                    .description("Interventions that ask for an acknowledgement and have none, read from agent_session_event (ADR-066)")
                    .register(registry);
        }
        Gauge.builder("edrak.session.events.outstanding", () -> outstanding(jdbc))
                .description("Interventions still asking for an acknowledgement that sit behind their session's replay floor "
                        + "and are named on resume instead of replayed (ADR-066 loop breaker), in sessions not closed")
                .register(registry);
        this.loopsBroken = Counter.builder("edrak.session.resume.loops")
                .description("Resumes on which the loop breaker stepped past events already replayed its limit of times (ADR-066)")
                .register(registry);
        this.loopDelivered = Counter.builder("edrak.session.resume.loop.events").tag("outcome", "delivered")
                .description("Events the loop breaker stepped past, by outcome (ADR-066)").register(registry);
        this.loopOutstanding = Counter.builder("edrak.session.resume.loop.events").tag("outcome", "outstanding")
                .description("Events the loop breaker stepped past, by outcome (ADR-066)").register(registry);
    }

    private final Counter loopsBroken;
    private final Counter loopDelivered;
    private final Counter loopOutstanding;

    /** The database count behind edrak_session_events_pending (ADR-066). */
    public static double unacknowledged(JdbcTemplate jdbc, boolean openSessions) {
        try {
            var n = jdbc.queryForObject("select count(*) from agent_session_event e join agent_session s on s.id = e.session_id "
                    + "where e.requires_ack and e.acknowledged_at is null and "
                    + (openSessions ? "s.state not in ('CLOSING', 'CLOSED')" : "s.state in ('CLOSING', 'CLOSED')"), Long.class);
            return n == null ? 0 : n;
        } catch (RuntimeException unreadable) {
            return Double.NaN;
        }
    }

    /** The database count behind edrak_session_events_outstanding (ADR-066). */
    public static double outstanding(JdbcTemplate jdbc) {
        try {
            var n = jdbc.queryForObject("select count(*) from agent_session_event e join agent_session s on s.id = e.session_id "
                    + "where e.requires_ack and e.acknowledged_at is null and e.sequence <= s.last_ack_sequence "
                    + "and s.state not in ('CLOSING', 'CLOSED')", Long.class);
            return n == null ? 0 : n;
        } catch (RuntimeException unreadable) {
            return Double.NaN;
        }
    }

    /** One resume on which the loop breaker engaged (ADR-066). */
    public void resumeLoopBroken(int delivered, int outstanding) {
        loopsBroken.increment();
        loopDelivered.increment(delivered);
        loopOutstanding.increment(outstanding);
    }

    /** Called by the audit service for every row: the §16 governance series are read off the record's own actions. */
    public void onAudit(String action, boolean denied) {
        if (denied) {
            Counter.builder("edrak.authority.blocks").tag("action", action).register(registry).increment();
            return;
        }
        switch (action) {
            case "KNOWLEDGE_PROPOSED", "EXPERIENCE_PROPOSED", "DECISION_RECORDED", "LEARNING_PROPOSED", "RELATIONSHIP_PROPOSED" -> proposalsCreated.increment();
            case "KNOWLEDGE_CONFIRMED", "EXPERIENCE_CONFIRMED", "DECISION_CONFIRMED", "LEARNING_CONFIRMED", "RELATIONSHIP_CONFIRMED" -> proposalsConfirmed.increment();
            case "KNOWLEDGE_REJECTED", "EXPERIENCE_REJECTED", "DECISION_REJECTED", "LEARNING_REJECTED", "RELATIONSHIP_REJECTED" -> proposalsRejected.increment();
            case "PROPOSAL_DEFERRED" -> proposalsDeferred.increment();
            default -> {
                // BAIP-001 §18 (ADR-058): the opportunity's lifecycle and certification, read off the record's own
                // actions like every governance series here: edrak.opportunity{event}, edrak.certification{event}.
                if (action.startsWith("OPPORTUNITY_")) {
                    Counter.builder("edrak.opportunity").tag("event", action.substring("OPPORTUNITY_".length()))
                            .description("Opportunity lifecycle acts (BAIP-001 §12A.2)").register(registry).increment();
                } else if (action.startsWith("CERTIFICATION_")) {
                    Counter.builder("edrak.certification").tag("event", action.substring("CERTIFICATION_".length()))
                            .description("Certification acts (BAIP-001 §17)").register(registry).increment();
                }
            }
        }
    }

    public void constitutionConcern(String principle, String severity) {
        Counter.builder("edrak.constitution.concerns").tags("principle", principle, "severity", severity)
                .description("Critic findings by principle and severity").register(registry).increment();
    }

    public void intervention(String type, String priority, String phase) {
        Counter.builder("edrak.interventions").tags("type", type, "priority", priority, "phase", phase).register(registry).increment();
    }

    public void interventionAcknowledged() {
        acknowledged.increment();
    }

    public void interventionSuppressed(String reason) {
        Counter.builder("edrak.interventions.suppressed").tag("reason", reason).register(registry).increment();
    }

    public Timer interventionLatency() {
        return interventionLatency;
    }

    public void resumed(int replayed) {
        resumeGap.record(replayed);
    }

    /** One observation per synced-turn check of the existing experience retrieval (R4). */
    public void previousExperienceChecked(double semantic, double blended) {
        previousExperienceSimilarity.record(semantic);
        previousExperienceBlended.record(blended);
    }

    /**
     * A synced-turn check that produced no judgement at all, and why. Counted
     * rather than silent: after the 2026-10-01 rulings the retrieval declines
     * to speak in several distinct situations — no semantic evidence, a corpus
     * too small to have a background distribution, a turn that carries no
     * business evidence — and an operator needs to tell "nothing was near" from
     * "nothing could be judged".
     */
    public void previousExperienceSkipped(String reason) {
        Counter.builder("edrak.interventions.previous_experience.skipped").tag("reason", reason)
                .register(registry).increment();
    }
}
