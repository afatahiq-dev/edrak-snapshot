package com.isc.edrak.helixfeedback;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.suggestion.SuggestionMove;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * What the listeners cannot hear (ADR-053 amendment 4):
 *
 * <ul>
 *   <li>at start, what people confirmed before the queue existed (V101) or while it was off — the newest confirmed
 *       version of every pain, experience and transaction pattern, through the same queue methods, which queue a
 *       version once whatever became of it;</li>
 *   <li>at start and every {@code decided-every}, each confirmed build outcome (ADR-089) with no EXPERIENCE_OUTCOME
 *       row yet, so a confirmation whose after-commit listener failed still reaches Helix once;</li>
 *   <li>every {@code decided-every}, HELIX_PROPOSALS_DECIDED: of what each ENR- request proposed, which objects people
 *       confirmed and which they rejected. Queued when the decisions differ from the last row for that request, and
 *       refreshed while it waits. Each object's reference, kind, name and decision; never who decided or why; an
 *       object above the ceiling is left out. A version an agent withdrew on the person's word ({@code WITHDRAWN},
 *       ADR-081) is no decision on Helix's proposal: it is passed over, and the object is read at its latest version
 *       still standing — a confirmation before it stays a confirmation, and an object only ever withdrawn is not
 *       reported at all. The person took back their own words; Helix was not judged. A version EdrakQi moved into the suggestion
 *       register (rejected with {@link SuggestionMove#reason}) is no person's judgement either, and is left out the
 *       same way; a request Helix was once told about whose decisions are now none gets one correction with none.</li>
 * </ul>
 */
@Component
public class HelixFeedbackCatchUp {

    private static final Logger log = LoggerFactory.getLogger(HelixFeedbackCatchUp.class);

    private final HelixFeedbackQueue queue;
    private final HelixFeedbackStore store;
    private final HelixFeedbackProperties properties;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;

    public HelixFeedbackCatchUp(HelixFeedbackQueue queue, HelixFeedbackStore store, HelixFeedbackProperties properties,
                                AuditService audit, JdbcTemplate jdbc, PlatformTransactionManager transactions,
                                Clock clock) {
        this.queue = queue;
        this.store = store;
        this.properties = properties;
        this.audit = audit;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    /** Which pains' statements may go to the advisor (EOC-001 art. 11; ADR-090); null in a test built by hand. */
    private com.isc.edrak.pain.AdvisorDisclosure disclosure;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDisclosure(com.isc.edrak.pain.AdvisorDisclosure disclosure) {
        this.disclosure = disclosure;
    }

    @EventListener(ApplicationReadyEvent.class)
    void atStart() {
        try {
            var n = confirmedBefore();
            if (n > 0) {
                log.info("{} confirmations made before Helix feedback was queued are queued now.", n);
            }
        } catch (RuntimeException failure) {
            log.warn("Earlier confirmations were not queued for Helix: {}", failure.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${edrak.helix.feedback.decided-every:PT15M}",
            initialDelayString = "${edrak.helix.feedback.decided-initial-delay:PT2M}")
    void scheduled() {
        try {
            queue.releaseHeldBack();
        } catch (RuntimeException failure) {
            log.warn("Feedback held back by EOC-001 Article 11 was not looked at again: {}", failure.getMessage());
        }
        try {
            decided();
        } catch (RuntimeException failure) {
            log.warn("What people decided on Helix's proposals was not queued: {}", failure.getMessage());
        }
        try {
            confirmedOutcomes();
        } catch (RuntimeException failure) {
            log.warn("Confirmed build outcomes were not caught up for Helix: {}", failure.getMessage());
        }
    }

    /**
     * Queues the newest confirmed version of everything confirmed, and queues again what EdrakQi held back that the
     * amended Article 11 now lets go; returns how many were newly queued. An expert's pain held back is recorded HELD
     * once, so a restart neither queues nor audits it again.
     */
    public int confirmedBefore() {
        if (!properties.queueEnabled()) {
            return 0;
        }
        var n = queue.releaseHeldBack();
        for (var r : newestConfirmed("pain_version", "pain_id")) {
            n += queue.confirmedPain(r.id(), r.version()).isPresent() ? 1 : 0;
        }
        for (var r : newestConfirmed("experience_version", "experience_id")) {
            n += queue.confirmedExperience(r.id(), r.version()).isPresent() ? 1 : 0;
        }
        for (var r : newestConfirmed("transaction_pattern_version", "pattern_id")) {
            n += queue.confirmedTransactionPattern(r.id(), r.version()).isPresent() ? 1 : 0;
        }
        n += confirmedOutcomes();
        return n;
    }

    /**
     * ADR-089: every confirmed build outcome with no EXPERIENCE_OUTCOME row yet, queued through the same method the
     * after-commit listener calls (a confirmation whose listener failed, or one made while the queue was off). One
     * whose experience or pain is above the ceiling is left to the listener, which audits it as withheld once.
     */
    public int confirmedOutcomes() {
        if (!properties.queueEnabled()) {
            return 0;
        }
        var refs = jdbc.query("""
                SELECT o.public_id, v.classification AS e, pv.classification AS p
                FROM build_outcome o
                JOIN experience e ON e.public_id = o.experience_public_id
                JOIN experience_version v ON v.experience_id = e.id AND v.version = o.experience_version
                JOIN pain_version pv ON pv.pain_id = o.pain_id AND pv.version =
                    (SELECT max(version) FROM pain_version WHERE pain_id = o.pain_id AND state = 'CONFIRMED')
                WHERE o.state = 'CONFIRMED'
                  AND NOT EXISTS (SELECT 1 FROM helix_feedback f WHERE f.kind = 'EXPERIENCE_OUTCOME'
                                  AND f.subject_ref = o.public_id)
                ORDER BY o.decided_at""",
                (rs, i) -> properties.admits(Classification.valueOf(rs.getString("e")))
                        && properties.admits(Classification.valueOf(rs.getString("p"))) ? rs.getString(1) : null)
                .stream().filter(Objects::nonNull).toList();
        var n = 0;
        for (var ref : refs) {
            try {
                n += queue.experienceOutcome(ref).isPresent() ? 1 : 0;
            } catch (RuntimeException failure) {
                log.warn("The confirmed outcome {} was not queued for Helix: {}", ref, failure.getMessage());
            }
        }
        return n;
    }

    private record Confirmed(UUID id, long version) {
    }

    /**
     * The newest confirmed version of each, of a classification the ceiling admits: one above it is left to the
     * listener, which audits it as withheld once, rather than once at every start.
     */
    private List<Confirmed> newestConfirmed(String table, String idColumn) {
        return jdbc.query("SELECT " + idColumn + ", max(version), (array_agg(classification ORDER BY version DESC))[1] "
                        + "FROM " + table + " WHERE state = 'CONFIRMED' GROUP BY " + idColumn,
                (rs, i) -> properties.admits(Classification.valueOf(rs.getString(3)))
                        ? new Confirmed(rs.getObject(1, UUID.class), rs.getLong(2)) : null)
                .stream().filter(Objects::nonNull).toList();
    }

    /** One decided object of a request. */
    private record Decided(String enrichment, String enrichmentKind, String about, String area, String ref,
                           String objectKind, String name, String decision, Classification classification) {
    }

    /** Queues or refreshes HELIX_PROPOSALS_DECIDED per request whose decisions changed; returns how many. */
    public int decided() {
        if (!properties.queueEnabled()) {
            return 0;
        }
        var rows = jdbc.query("""
                WITH latest AS (
                    SELECT 'EXPERIENCE' AS k, e.public_id AS ref, v.name AS name, v.state, v.classification, v.id AS vid
                    FROM experience e JOIN experience_version v ON v.experience_id = e.id
                    WHERE v.version = (SELECT max(version) FROM experience_version WHERE experience_id = e.id
                                       AND state <> 'WITHDRAWN')
                    UNION ALL
                    SELECT 'PAIN', p.public_id, v.statement, v.state, v.classification, v.id
                    FROM pain p JOIN pain_version v ON v.pain_id = p.id
                    WHERE v.version = (SELECT max(version) FROM pain_version WHERE pain_id = p.id
                                       AND state <> 'WITHDRAWN')
                    UNION ALL
                    SELECT 'KNOWLEDGE', k.public_id, v.title, v.state, v.classification, v.id
                    FROM knowledge_entry k JOIN knowledge_version v ON v.knowledge_id = k.id
                    WHERE v.version = (SELECT max(version) FROM knowledge_version WHERE knowledge_id = k.id
                                       AND state <> 'WITHDRAWN')
                    UNION ALL
                    SELECT 'TRANSACTION_PATTERN', t.public_id, v.name, v.state, v.classification, v.id
                    FROM transaction_pattern t JOIN transaction_pattern_version v ON v.pattern_id = t.id
                    WHERE v.version = (SELECT max(version) FROM transaction_pattern_version WHERE pattern_id = t.id
                                       AND state <> 'WITHDRAWN')
                )
                SELECT r.public_id, r.kind, coalesce(e.public_id, r.input ->> 'painRef'), r.area_code,
                    l.ref, l.k, l.name, l.state, l.classification
                FROM enrichment_suggestion s
                JOIN enrichment_request r ON r.id = s.request_id
                LEFT JOIN experience e ON e.id = r.experience_id
                JOIN latest l ON l.k = s.object_kind AND l.ref = s.object_ref
                WHERE l.state IN ('CONFIRMED', 'REJECTED')
                  -- A version EdrakQi moved into the suggestion register is REJECTED on the record, but no person
                  -- judged it: Helix is never told it was rejected.
                  AND NOT (l.state = 'REJECTED' AND EXISTS (SELECT 1 FROM validation_record vr
                           WHERE vr.canonical_object_id = l.vid AND vr.reason LIKE ?))
                ORDER BY r.public_id, l.ref
                """, (rs, i) -> new Decided(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                Classification.valueOf(rs.getString(9))), SuggestionMove.PREFIX + "%");
        rows = withoutExpertsWords(rows);
        var byRequest = new LinkedHashMap<String, List<Decided>>();
        for (var d : rows) {
            if (properties.admits(d.classification())) {
                byRequest.computeIfAbsent(d.enrichment(), k -> new ArrayList<>()).add(d);
            }
        }
        var n = 0;
        for (var entry : byRequest.entrySet()) {
            n += queueIfChanged(entry.getKey(), entry.getValue()) ? 1 : 0;
        }
        n += correctEmptied(byRequest.keySet());
        return n;
    }

    /**
     * EOC-001 art. 11 (ADR-090): a Helix-proposed pain's name is its latest decided wording. An expert's pain keeps it
     * only when that wording is CONFIRMED and the amended article stands; otherwise the decision goes without its
     * words (name null) — the least that is lost: Helix still learns that its proposal was confirmed or rejected, by
     * reference, and a REJECTED expert's wording never goes. Checked again as it is sent.
     */
    private List<Decided> withoutExpertsWords(List<Decided> rows) {
        if (disclosure == null) {
            return rows;
        }
        var worded = new LinkedHashMap<String, Boolean>();
        for (var d : rows) {
            if ("PAIN".equals(d.objectKind()) && d.name() != null) {
                worded.merge(d.ref(), "CONFIRMED".equals(d.decision()), Boolean::logicalAnd);
            }
        }
        if (worded.isEmpty()) {
            return rows;
        }
        var may = disclosure.mayGo(worded);
        return rows.stream().map(d -> "PAIN".equals(d.objectKind()) && worded.containsKey(d.ref())
                && !may.contains(d.ref()) ? new Decided(d.enrichment(), d.enrichmentKind(), d.about(), d.area(),
                d.ref(), d.objectKind(), null, d.decision(), d.classification()) : d).toList();
    }

    /**
     * A request Helix was told about whose decisions are now none: until 24 October 2026 a proposal moved into the
     * suggestion register was reported as rejected. Its correction says, with the same request and area, that nothing
     * of it stands decided by a person, so Helix unlearns those rejections. Sent once: the next run finds it equal.
     */
    private int correctEmptied(java.util.Set<String> stillDecided) {
        var told = jdbc.queryForList("SELECT DISTINCT subject_ref FROM helix_feedback WHERE kind = 'HELIX_PROPOSALS_DECIDED'",
                String.class);
        var n = 0;
        for (var enrichment : told) {
            if (stillDecided.contains(enrichment)) {
                continue;
            }
            var last = store.latest(FeedbackKind.HELIX_PROPOSALS_DECIDED, enrichment).orElse(null);
            if (last == null || !(last.payload().get("decisions") instanceof List<?> was) || was.isEmpty()) {
                continue;
            }
            var payload = new LinkedHashMap<String, Object>(last.payload());
            payload.put("confirmed", 0);
            payload.put("rejected", 0);
            payload.put("decisions", List.of());
            var row = tx.execute(status -> {
                var queued = store.queueDecided(enrichment, last.areaCode(), last.classification(), payload,
                        clock.instant());
                audit.recordAllowed(HelixFeedbackQueue.system(), HelixFeedbackQueue.ACTION_QUEUED,
                        HelixFeedbackQueue.OBJECT, queued.id(), queued.publicId(), null,
                        Map.of("kind", queued.kind().name(), "subject", queued.subjectRef(),
                                "correction", "moved to suggestions, never rejected"));
                return queued;
            });
            n += row != null ? 1 : 0;
        }
        return n;
    }

    private boolean queueIfChanged(String enrichment, List<Decided> decided) {
        var decisions = new ArrayList<Map<String, Object>>();
        var classification = Classification.PUBLIC;
        var confirmed = 0;
        for (var d : decided) {
            var one = new LinkedHashMap<String, Object>();
            one.put("ref", d.ref());
            one.put("objectKind", d.objectKind());
            one.put("name", d.name());
            one.put("decision", d.decision());
            decisions.add(one);
            confirmed += "CONFIRMED".equals(d.decision()) ? 1 : 0;
            if (d.classification().isAtLeastAsSensitiveAs(classification)) {
                classification = d.classification();
            }
        }
        var last = store.latest(FeedbackKind.HELIX_PROPOSALS_DECIDED, enrichment);
        if (last.isPresent() && Objects.equals(last.get().payload().get("decisions"), decisions)) {
            return false;
        }
        var first = decided.getFirst();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("kind", FeedbackKind.HELIX_PROPOSALS_DECIDED.name());
        payload.put("enrichment", enrichment);
        payload.put("enrichmentKind", first.enrichmentKind());
        payload.put("about", first.about());
        payload.put("areaCode", first.area());
        payload.put("confirmed", confirmed);
        payload.put("rejected", decisions.size() - confirmed);
        payload.put("decisions", decisions);
        var fixed = classification;
        var row = tx.execute(status -> {
            var queued = store.queueDecided(enrichment, first.area(), fixed, payload, clock.instant());
            audit.recordAllowed(HelixFeedbackQueue.system(), HelixFeedbackQueue.ACTION_QUEUED, HelixFeedbackQueue.OBJECT,
                    queued.id(), queued.publicId(), null, Map.of("kind", queued.kind().name(),
                            "subject", queued.subjectRef()));
            return queued;
        });
        return row != null;
    }
}
