package com.isc.edrak.session.governance;

import com.isc.edrak.outbox.EventType;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.context.CanonicalChanged;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Turns a published governance change into a GOVERNANCE_ACTION for the
 * sessions of whoever proposed the object (§7.1's route back to the
 * proposer). A proposal event also carries the routing — which function
 * should decide — read from the authority registry (§7.1 route_to_authority,
 * §6 CONFIRMATION_REQUIRED in its deterministic form).
 */
@Component
public class GovernanceInSessionRefresher {

    private static final Logger log = LoggerFactory.getLogger(GovernanceInSessionRefresher.class);

    static final Set<EventType> GOVERNANCE = Set.of(
            EventType.KNOWLEDGE_PROPOSED, EventType.KNOWLEDGE_CONFIRMED, EventType.KNOWLEDGE_REJECTED,
            EventType.KNOWLEDGE_SUPERSEDED, EventType.KNOWLEDGE_ARCHIVED,
            EventType.EXPERIENCE_PROPOSED, EventType.EXPERIENCE_CONFIRMED, EventType.EXPERIENCE_REJECTED, EventType.EXPERIENCE_ARCHIVED,
            EventType.DECISION_RECORDED, EventType.DECISION_CONFIRMED,
            EventType.RELATIONSHIP_PROPOSED, EventType.RELATIONSHIP_CONFIRMED, EventType.RELATIONSHIP_REJECTED, EventType.RELATIONSHIP_ARCHIVED,
            EventType.REVIEW_DEFERRED);

    private final AgentSessionService sessions;
    private final GovernanceInSessionService governance;
    private final JdbcTemplate jdbc;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.intervention.InterventionTriggers> triggers;
    private final Counter pushed;
    private final Counter undeliverable;
    private final Counter elsewhere;
    private final Counter unattributed;

    public GovernanceInSessionRefresher(AgentSessionService sessions, GovernanceInSessionService governance, JdbcTemplate jdbc,
                                        MeterRegistry meters,
                                        org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.intervention.InterventionTriggers> triggers) {
        this.triggers = triggers;
        this.sessions = sessions;
        this.governance = governance;
        this.jdbc = jdbc;
        this.pushed = Counter.builder("edrak.session.governance.pushed").description("GOVERNANCE_ACTION events written for published changes (ARP-001 §7)").register(meters);
        this.undeliverable = Counter.builder("edrak.session.governance.undeliverable").description("Governance changes the routes could not fan out").register(meters);
        this.elsewhere = Counter.builder("edrak.session.governance.elsewhere").description("EXTERNAL_GOVERNANCE_NOTICE events: an act performed in another session, to a session that touched the object (R-C)").register(meters);
        this.unattributed = Counter.builder("edrak.session.governance.unattributed").description("Governed changes carrying no origin session, so reaching no conversation (R-C)").register(meters);
    }

    public boolean isGovernance(CanonicalChanged changed) {
        return changed != null && GOVERNANCE.contains(changed.eventType());
    }

    /** Domains are named by whoever proposed the object, so the sentence quotes them. */
    static String quotedDomains(java.util.Collection<String> domains) {
        return (domains == null ? List.<String>of() : domains).stream()
                .map(d -> com.isc.edrak.common.QuotedData.json(d, 100))
                .collect(java.util.stream.Collectors.joining(", ", "[", "]"));
    }

    public void fanOut(CanonicalChanged changed) {
        var about = objectOf(changed);
        if (about == null) {
            return;
        }
        // A decided object's deferral, if any, is over.
        if (changed.eventType() != EventType.REVIEW_DEFERRED && !changed.eventType().name().endsWith("_PROPOSED")
                && changed.eventType() != EventType.DECISION_RECORDED) {
            governance.clearDispositions(about.kind(), changed.aggregateId());
        }
        var action = actionOf(changed.eventType());
        var payload = new LinkedHashMap<String, Object>();
        payload.put("action", action);
        payload.put("objectType", about.kind());
        payload.put("publicId", changed.aggregatePublicId());
        if (changed.aggregateVersion() != null) {
            payload.put("version", changed.aggregateVersion());
        }
        payload.put("title", about.title());
        if (action.equals("PROPOSED")) {
            var route = governance.routing(about.domains());
            payload.put("awaiting", route.isEmpty() ? List.of("no single function holds authority over " + quotedDomains(about.domains()) + " — a validator assigns an owner") : route);
            payload.put("requiredAction", "CONFIRM | REJECT | DEFER by the function named; you may not decide your own proposal");
        } else if (about.validatedBy() != null) {
            payload.put("decidedBy", about.validatedBy());
        }
        var state = action.equals("DEFERRED") ? "PROPOSED" : action;
        // The activation step: the same change, as an intervention where one is due (§6.0).
        triggers.ifAvailable(t -> t.onChange(changed, about.proposer(), about.domains(), about.title()));
        deliver(changed, payload, state);
    }

    /**
     * Who learns about a governed act, and as what (ruling R-C, 2026-10-01).
     *
     * <pre>
     *   the session it was performed in   GOVERNANCE_ACTION          (its own act)
     *   a session that touched the object EXTERNAL_GOVERNANCE_NOTICE (named as elsewhere)
     *   every other open session          nothing
     * </pre>
     *
     * <p>The second row is what keeps §7.1 whole. A validator confirming,
     * rejecting or deferring a proposal does it from the review queue, in no
     * session — so that change has no origin, and under the first row alone it
     * would reach nobody. The conversation that made the proposal has touched
     * the object, so it hears the outcome; it hears it as news from elsewhere,
     * which is what it is, rather than as an act of its own.</p>
     *
     * <p>This used to be one loop over every open session of the proposer's
     * credential subject, writing a local GOVERNANCE_ACTION into each. On
     * 1 October that put one proposal into 414 sessions, 204 of which had never
     * carried a turn, and told each of them it was their own. The subject is
     * the principal; the conversation is the session; ADR-049 keeps those
     * apart, and so does this.
     *
     * <p>An act with no origin session reaches no conversation at all. It is
     * still on the review queue and in the audit log, which is where a
     * proposal waiting for its authority is actually worked; writing it into a
     * conversation that did not make it would be a guess.
     */
    private void deliver(CanonicalChanged changed, Map<String, Object> payload, String state) {
        var refs = List.of(changed.aggregatePublicId());
        var origin = changed.originSessionPublicId();
        if (changed.hasOriginSession()) {
            try {
                // The conversation that made it keeps hold of it. Without this,
                // the decision a validator later takes — which happens in no
                // session at all — would reach nobody, and §7.1's route back to
                // the proposer would be lost along with the broadcast it was
                // riding on. Touching is how a session stays in the loop about
                // an object without anyone claiming its acts as their own.
                sessions.noteTouched(origin, refs);
                sessions.pushGovernanceAction(origin, payload, state, refs);
                pushed.increment();
            } catch (RuntimeException failure) {
                log.warn("Governance action for {} not written to its own session {}: {}",
                        changed.aggregatePublicId(), origin, failure.getMessage());
            }
        } else {
            unattributed.increment();
            log.info("Governance change {} was performed in no named session; it reaches the review queue and "
                    + "the audit log, and no conversation.", changed.aggregatePublicId());
        }
        for (var session : sessions.openSessions()) {
            if (session.getPublicId().equals(origin) || !session.hasTouched(changed.aggregatePublicId())) {
                continue;
            }
            try {
                if (sessions.pushExternalGovernanceNotice(session.getPublicId(), payload, origin, state, refs) != null) {
                    elsewhere.increment();
                }
            } catch (RuntimeException failure) {
                log.warn("External governance notice for {} not written to session {}: {}",
                        changed.aggregatePublicId(), session.getPublicId(), failure.getMessage());
            }
        }
    }

    public void undeliverable(CanonicalChanged changed) {
        undeliverable.increment();
        log.warn("Governance change {} could not be fanned out to sessions.", changed == null ? "?" : changed.aggregatePublicId());
    }

    record About(String kind, String title, String proposer, String validatedBy, List<String> domains) {
    }

    private About objectOf(CanonicalChanged c) {
        try {
            return switch (c.aggregateType()) {
                case "KNOWLEDGE" -> {
                    var rows = c.aggregateVersion() == null
                            ? jdbc.queryForList("select title, created_by, validated_by, domain_codes from knowledge_version where knowledge_id = ? order by version desc limit 1", c.aggregateId())
                            : jdbc.queryForList("select title, created_by, validated_by, domain_codes from knowledge_version where knowledge_id = ? and version = ?", c.aggregateId(), c.aggregateVersion());
                    yield rows.isEmpty() ? null : about("KNOWLEDGE", rows.getFirst());
                }
                case "EXPERIENCE" -> {
                    var rows = c.aggregateVersion() == null
                            ? jdbc.queryForList("select name as title, created_by, validated_by, domain_codes from experience_version where experience_id = ? order by version desc limit 1", c.aggregateId())
                            : jdbc.queryForList("select name as title, created_by, validated_by, domain_codes from experience_version where experience_id = ? and version = ?", c.aggregateId(), c.aggregateVersion());
                    yield rows.isEmpty() ? null : about("EXPERIENCE", rows.getFirst());
                }
                case "DECISION" -> {
                    var rows = jdbc.queryForList("select title, created_by, validated_by, domain_codes from decision_record where id = ?", c.aggregateId());
                    yield rows.isEmpty() ? null : about("DECISION", rows.getFirst());
                }
                case "RELATIONSHIP" -> {
                    var rows = jdbc.queryForList("select relationship_type as title, created_by, validated_by, domain_codes from knowledge_relationship where id = ?", c.aggregateId());
                    yield rows.isEmpty() ? null : about("RELATIONSHIP", rows.getFirst());
                }
                default -> null;
            };
        } catch (RuntimeException failure) {
            log.debug("Could not describe {} {}: {}", c.aggregateType(), c.aggregateId(), failure.getMessage());
            return null;
        }
    }

    private static About about(String kind, Map<String, Object> row) {
        var domains = row.get("domain_codes");
        List<String> codes = List.of();
        try {
            if (domains instanceof java.sql.Array a) {
                codes = java.util.Arrays.stream((Object[]) a.getArray()).map(String::valueOf).toList();
            }
        } catch (java.sql.SQLException ignored) {
            // no domains → no routing
        }
        return new About(kind, String.valueOf(row.get("title")), String.valueOf(row.get("created_by")),
                row.get("validated_by") == null ? null : String.valueOf(row.get("validated_by")), codes);
    }

    private static String actionOf(EventType type) {
        var name = type.name();
        if (type == EventType.DECISION_RECORDED) {
            return "PROPOSED";
        }
        if (type == EventType.REVIEW_DEFERRED) {
            return "DEFERRED";
        }
        return name.substring(name.lastIndexOf('_') + 1);
    }

    static UUID id(String s) {
        return UUID.fromString(s);
    }
}
