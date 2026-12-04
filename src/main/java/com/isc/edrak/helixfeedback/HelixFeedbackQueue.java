package com.isc.edrak.helixfeedback;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.suggestion.HelixSuggestionOutcomeRecorded;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What EdrakQi queues for Helix, and only that (owner, 18 October 2026). Three things, each built here field by
 * field so nothing else can ride along:
 *
 * <ul>
 *   <li>a pain ISC confirmed: its reference, version, statement, language, area and on what authority
 *       ({@code confirmedOn}: a person's, or Helix's own weighing by delegation);</li>
 *   <li>an experience a person confirmed: its reference, version, name, intent, outcomes and areas;</li>
 *   <li>a transaction pattern a person confirmed: its reference, version, name, summary, money flow, settlement and
 *       areas (not its evidence, parties' words or steps);</li>
 *   <li>how people answered a Helix suggestion: the suggestion's own text and ENR-, and how many people affirmed it,
 *       declined it, or did not answer to it.</li>
 * </ul>
 *
 * <p>Never: a person's quoted words (the evidence a pain or experience rests on), a person key, a session or turn
 * reference, who proposed or confirmed it, or anything above {@code edrak.helix.feedback.ceiling}. Something above
 * the ceiling is not queued at all; that it was withheld is audited, without its content.
 *
 * <p>Called after the confirming transaction committed, so each enqueue runs in a transaction of its own.
 */
@Service
public class HelixFeedbackQueue {

    private static final Logger log = LoggerFactory.getLogger(HelixFeedbackQueue.class);

    public static final String OBJECT = "HELIX_FEEDBACK";
    public static final String ACTION_QUEUED = "HELIX_FEEDBACK_QUEUED";
    /** Not queued: above the ceiling. The audit row names the subject and the classification, never the content. */
    public static final String ACTION_WITHHELD = "HELIX_FEEDBACK_WITHHELD";
    /** Who queues: EdrakQi itself. */
    public static final String SYSTEM_SUBJECT = "edrakqi";

    private final HelixFeedbackStore store;
    private final HelixFeedbackProperties properties;
    private final ObjectProvider<HelixSuggestionRegister> suggestions;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;

    public HelixFeedbackQueue(HelixFeedbackStore store, HelixFeedbackProperties properties,
                              ObjectProvider<HelixSuggestionRegister> suggestions, AuditService audit, JdbcTemplate jdbc,
                              PlatformTransactionManager transactions, Clock clock) {
        this.store = store;
        this.properties = properties;
        this.suggestions = suggestions;
        this.audit = audit;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    static CallerIdentity system() {
        return CallerIdentity.system(SYSTEM_SUBJECT);
    }

    /** Which pains' statements may go to the advisor (EOC-001 art. 11; ADR-090); null in a test built by hand. */
    private com.isc.edrak.pain.AdvisorDisclosure disclosure;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDisclosure(com.isc.edrak.pain.AdvisorDisclosure disclosure) {
        this.disclosure = disclosure;
    }

    /**
     * Held back by EdrakQi (EOC-001 art. 11; ADR-090): an expert's pain recorded HELD instead of QUEUED, a queued one
     * held as it was about to be sent, or a statement left out of what is sent. Audited once per row, as it changes.
     */
    public static final String ACTION_HELD_BACK = "HELIX_FEEDBACK_HELD_BACK";
    /** A row EdrakQi held back is queued again: the amended Article 11 now lets its statement go. */
    public static final String ACTION_RELEASED_BACK = "HELIX_FEEDBACK_RELEASED";
    /** Why EdrakQi holds a row: its {@code decision_reason}, and how {@link #releaseHeldBack} finds it again. */
    public static final String HELD_BACK_REASON = "EOC-001 Article 11: an expert's pain, before the amended article "
            + "lets its confirmed statement go";

    /** Whether the confirmed statement of {@code painRef} may go to Helix now (an expert's only as amended). */
    private boolean mayGo(String painRef) {
        return disclosure == null || disclosure.mayGoToAdvisor(painRef, true);
    }

    /** A pain version ISC confirmed (a person, or Helix's weighing by delegation); empty when not queued (off, above the ceiling, not CONFIRMED, or already). */
    public Optional<HelixFeedbackStore.Row> confirmedPain(UUID painId, long version) {
        if (!properties.queueEnabled()) {
            return Optional.empty();
        }
        return Optional.ofNullable(tx.execute(status -> {
            var found = jdbc.queryForList("""
                    SELECT p.public_id, v.statement, v.statement_language, v.area_code, v.classification, v.state,
                        (SELECT r.decided_by_function FROM validation_record r WHERE r.canonical_object_id = v.id
                            AND r.object_type = 'PAIN_VERSION' AND r.decision = 'APPROVE'
                            ORDER BY r.decided_at DESC LIMIT 1) AS decided_by_function
                    FROM pain p JOIN pain_version v ON v.pain_id = p.id WHERE p.id = ? AND v.version = ?
                    """, painId, version);
            if (found.isEmpty() || !"CONFIRMED".equals(found.getFirst().get("state"))) {
                return null;
            }
            var v = found.getFirst();
            var ref = (String) v.get("public_id");
            var area = (String) v.get("area_code");
            var classification = Classification.valueOf((String) v.get("classification"));
            if (withheld(FeedbackKind.CONFIRMED_PAIN, ref, version, classification)) {
                return null;
            }
            var payload = new LinkedHashMap<String, Object>();
            payload.put("kind", FeedbackKind.CONFIRMED_PAIN.name());
            payload.put("pain", ref);
            payload.put("version", version);
            payload.put("statement", v.get("statement"));
            payload.put("language", v.get("statement_language"));
            payload.put("areaCode", area);
            // ADR-103 amendment 2: on what authority ISC confirmed it — a person's, or Helix's own weighing by the
            // owner's delegation — so Helix never takes its own view back as a person's.
            payload.put("confirmedOn", com.isc.edrak.pain.ConfirmationBasis.of((String) v.get("decided_by_function")));
            if (!mayGo(ref)) {
                // EOC-001 art. 11: an expert's words never leave until the confirmed article carries the amendment.
                // Recorded HELD by EdrakQi, once: a restart's catch-up finds it there and audits nothing again;
                // releaseHeldBack queues it once the amendment is confirmed.
                store.holdConfirmation(FeedbackKind.CONFIRMED_PAIN, ref, version, area, classification, payload,
                        SYSTEM_SUBJECT, HELD_BACK_REASON, clock.instant()).ifPresent(held -> heldBack(held,
                        "an expert's pain, before the amended EOC-001 Article 11"));
                return null;
            }
            return queued(store.queueConfirmation(FeedbackKind.CONFIRMED_PAIN, ref, version, area, classification,
                    payload, clock.instant()).orElse(null));
        }));
    }

    /** An experience version a person confirmed; as {@link #confirmedPain}. */
    public Optional<HelixFeedbackStore.Row> confirmedExperience(UUID experienceId, long version) {
        if (!properties.queueEnabled()) {
            return Optional.empty();
        }
        return Optional.ofNullable(tx.execute(status -> {
            var found = jdbc.queryForList("""
                    SELECT e.public_id, v.name, v.intent, v.desired_human_outcome, v.desired_business_outcome,
                        v.domain_codes, v.classification, v.state
                    FROM experience e JOIN experience_version v ON v.experience_id = e.id
                    WHERE e.id = ? AND v.version = ?
                    """, experienceId, version);
            if (found.isEmpty() || !"CONFIRMED".equals(found.getFirst().get("state"))) {
                return null;
            }
            var v = found.getFirst();
            var ref = (String) v.get("public_id");
            var areas = areas(v.get("domain_codes"));
            var classification = Classification.valueOf((String) v.get("classification"));
            if (withheld(FeedbackKind.CONFIRMED_EXPERIENCE, ref, version, classification)) {
                return null;
            }
            var payload = new LinkedHashMap<String, Object>();
            payload.put("kind", FeedbackKind.CONFIRMED_EXPERIENCE.name());
            payload.put("experience", ref);
            payload.put("version", version);
            payload.put("name", v.get("name"));
            payload.put("intent", v.get("intent"));
            payload.put("desiredHumanOutcome", v.get("desired_human_outcome"));
            payload.put("desiredBusinessOutcome", v.get("desired_business_outcome"));
            payload.put("areaCodes", areas);
            return queued(store.queueConfirmation(FeedbackKind.CONFIRMED_EXPERIENCE, ref, version,
                    areas.isEmpty() ? null : areas.getFirst(), classification, payload, clock.instant()).orElse(null));
        }));
    }

    /** A transaction pattern version a person confirmed; as {@link #confirmedPain}. */
    public Optional<HelixFeedbackStore.Row> confirmedTransactionPattern(UUID patternId, long version) {
        if (!properties.queueEnabled()) {
            return Optional.empty();
        }
        return Optional.ofNullable(tx.execute(status -> {
            var found = jdbc.queryForList("""
                    SELECT p.public_id, v.name, v.summary, v.money_flow, v.settlement, v.domain_codes,
                        v.classification, v.state
                    FROM transaction_pattern p JOIN transaction_pattern_version v ON v.pattern_id = p.id
                    WHERE p.id = ? AND v.version = ?
                    """, patternId, version);
            if (found.isEmpty() || !"CONFIRMED".equals(found.getFirst().get("state"))) {
                return null;
            }
            var v = found.getFirst();
            var ref = (String) v.get("public_id");
            var areas = areas(v.get("domain_codes"));
            var classification = Classification.valueOf((String) v.get("classification"));
            if (withheld(FeedbackKind.CONFIRMED_TRANSACTION_PATTERN, ref, version, classification)) {
                return null;
            }
            var payload = new LinkedHashMap<String, Object>();
            payload.put("kind", FeedbackKind.CONFIRMED_TRANSACTION_PATTERN.name());
            payload.put("transactionPattern", ref);
            payload.put("version", version);
            payload.put("name", v.get("name"));
            payload.put("summary", v.get("summary"));
            payload.put("moneyFlow", v.get("money_flow"));
            payload.put("settlement", v.get("settlement"));
            payload.put("areaCodes", areas);
            return queued(store.queueConfirmation(FeedbackKind.CONFIRMED_TRANSACTION_PATTERN, ref, version,
                    areas.isEmpty() ? null : areas.getFirst(), classification, payload, clock.instant()).orElse(null));
        }));
    }

    /**
     * A person's answer to a suggestion was recorded: the suggestion's counts are queued, or the row waiting for it
     * refreshed. Read through the register as EdrakQi, for its classification and its text; nothing of the outcome
     * but the counts is kept (not the session, the turn, the person, or what was proposed from their words).
     */
    public Optional<HelixFeedbackStore.Row> suggestionOutcome(HelixSuggestionOutcomeRecorded recorded) {
        if (!properties.queueEnabled() || recorded == null || recorded.ref() == null) {
            return Optional.empty();
        }
        var register = suggestions.getIfAvailable();
        if (register == null) {
            log.warn("An outcome on {} was recorded and there is no suggestion register to read it from; not queued.",
                    recorded.ref());
            return Optional.empty();
        }
        return Optional.ofNullable(tx.execute(status -> {
            var s = register.require(recorded.ref(), system());
            if (withheld(FeedbackKind.SUGGESTION_OUTCOME, s.ref(), null, s.classification())) {
                return null;
            }
            var payload = new LinkedHashMap<String, Object>();
            payload.put("kind", FeedbackKind.SUGGESTION_OUTCOME.name());
            payload.put("suggestion", s.ref());
            payload.put("enrichment", s.enrichmentRef());
            payload.put("suggestionKind", s.kind() == null ? null : s.kind().name());
            payload.put("text", s.text());
            payload.put("areaCode", s.areaCode());
            payload.put("affirmedBy", s.affirmedBy());
            payload.put("declinedBy", s.declinedBy());
            payload.put("notHeardBy", s.notHeardBy());
            return queued(store.queueOutcome(s.ref(), s.areaCode(), s.classification(), payload, clock.instant()));
        }));
    }

    /**
     * A build outcome a person confirmed (ADR-089): whether the live build of an experience relieved a pain. Built
     * field by field: the experience's reference, version and name, the pain's reference and confirmed statement,
     * the relief and the areas. Never the people's words (the outcome's quotes), who said them, who proposed or
     * confirmed it, the build's address, or anything above the ceiling: the more sensitive of the experience version
     * and the pain decides. Empty when not queued (off, not CONFIRMED, above the ceiling, or already).
     */
    public Optional<HelixFeedbackStore.Row> experienceOutcome(String outcomeRef) {
        if (!properties.queueEnabled() || outcomeRef == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(tx.execute(status -> {
            var found = jdbc.queryForList("""
                    SELECT o.public_id, o.state, o.relief, o.experience_public_id, o.experience_version,
                        o.pain_public_id, v.name, v.domain_codes, v.classification AS experience_classification,
                        pv.statement, pv.area_code, pv.classification AS pain_classification
                    FROM build_outcome o
                    JOIN experience e ON e.public_id = o.experience_public_id
                    JOIN experience_version v ON v.experience_id = e.id AND v.version = o.experience_version
                    JOIN pain_version pv ON pv.pain_id = o.pain_id AND pv.version =
                        (SELECT max(version) FROM pain_version WHERE pain_id = o.pain_id AND state = 'CONFIRMED')
                    WHERE o.public_id = ?
                    """, outcomeRef);
            if (found.isEmpty() || !"CONFIRMED".equals(found.getFirst().get("state"))) {
                return null;
            }
            var o = found.getFirst();
            var experienceLevel = Classification.valueOf((String) o.get("experience_classification"));
            var painLevel = Classification.valueOf((String) o.get("pain_classification"));
            var classification = experienceLevel.isAtLeastAsSensitiveAs(painLevel) ? experienceLevel : painLevel;
            if (withheld(FeedbackKind.EXPERIENCE_OUTCOME, outcomeRef, null, classification)) {
                return null;
            }
            var areas = areas(o.get("domain_codes"));
            var payload = new LinkedHashMap<String, Object>();
            payload.put("kind", FeedbackKind.EXPERIENCE_OUTCOME.name());
            payload.put("outcome", outcomeRef);
            payload.put("experience", o.get("experience_public_id"));
            payload.put("experienceVersion", o.get("experience_version"));
            payload.put("experienceName", o.get("name"));
            payload.put("pain", o.get("pain_public_id"));
            // An expert's confirmed pain goes by reference only until the amended Article 11 lets its statement go.
            payload.put("painStatement", mayGo(String.valueOf(o.get("pain_public_id"))) ? o.get("statement") : null);
            payload.put("relief", o.get("relief"));
            payload.put("areaCodes", areas);
            var area = o.get("area_code") instanceof String a ? a : areas.isEmpty() ? null : areas.getFirst();
            return queued(store.queueExperienceOutcome(outcomeRef, area, classification, payload, clock.instant())
                    .orElse(null));
        }));
    }

    private void heldBack(HelixFeedbackStore.Row row, String reason) {
        audit.recordAllowed(system(), ACTION_HELD_BACK, OBJECT, row.id(), row.publicId(), row.subjectVersion(),
                Map.of("kind", row.kind().name(), "subject", row.subjectRef(), "reason", reason));
    }

    /** Whether version {@code version} of {@code painRef} is CONFIRMED now. */
    private boolean versionConfirmed(String painRef, Long version) {
        return version != null && Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT exists (SELECT 1 FROM pain p JOIN pain_version v ON v.pain_id = p.id
                               WHERE p.public_id = ? AND v.version = ? AND v.state = 'CONFIRMED')
                """, Boolean.class, painRef, version));
    }

    /**
     * EOC-001 art. 11 again, as an item is about to be sent (ADR-090): what was true when it was queued may not be now
     * (an item queued before this check, a person releasing a held one, the amendment withdrawn). Returns the item as
     * it may go, or empty when it may not go now.
     *
     * <ul>
     *   <li>CONFIRMED_PAIN of an expert, unless its version is CONFIRMED and the amendment stands: HELD by EdrakQi
     *       ({@link #HELD_BACK_REASON}), audited once, and queued again by {@link #releaseHeldBack};</li>
     *   <li>EXPERIENCE_OUTCOME and HELIX_PROPOSALS_DECIDED: an expert's pain statement that may not go is left out
     *       (the pain goes by reference, the decision without its words) and the stored payload replaced, so it stays
     *       exactly what is sent. A REJECTED wording of an expert's pain never goes;</li>
     *   <li>anything else as it is.</li>
     * </ul>
     *
     * Empty, too, when the row changed while it was checked: the next run takes it as it stands.
     */
    public Optional<HelixFeedbackStore.Row> asItMayGoNow(HelixFeedbackStore.Row item) {
        if (disclosure == null) {
            return Optional.of(item);
        }
        switch (item.kind()) {
            case CONFIRMED_PAIN -> {
                if (disclosure.mayGoToAdvisor(item.subjectRef(),
                        versionConfirmed(item.subjectRef(), item.subjectVersion()))) {
                    return Optional.of(item);
                }
                tx.executeWithoutResult(status -> {
                    if (store.holdIfUnchanged(item.id(), item.updatedAt(), SYSTEM_SUBJECT, HELD_BACK_REASON,
                            clock.instant())) {
                        heldBack(item, "held as it was to be sent: an expert's pain, before the amended EOC-001 "
                                + "Article 11 or its version no longer confirmed");
                    }
                });
                return Optional.empty();
            }
            case EXPERIENCE_OUTCOME, HELIX_PROPOSALS_DECIDED -> {
                var payload = withoutExpertsWords(item);
                if (payload == null) {
                    return Optional.of(item);
                }
                return Optional.ofNullable(tx.execute(status -> {
                    if (!store.replacePayloadIfUnchanged(item.id(), item.updatedAt(), payload, clock.instant())) {
                        return null;
                    }
                    heldBack(item, "an expert's pain statement left out: before the amended EOC-001 Article 11, "
                            + "or a wording no person confirmed");
                    return store.find(item.publicId()).orElse(null);
                }));
            }
            default -> {
                return Optional.of(item);
            }
        }
    }

    /** The payload with every expert's pain statement that may not go left out; null when nothing is left out. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> withoutExpertsWords(HelixFeedbackStore.Row item) {
        var payload = new LinkedHashMap<String, Object>(item.payload());
        if (item.kind() == FeedbackKind.EXPERIENCE_OUTCOME) {
            // The statement is the pain's newest CONFIRMED version (experienceOutcome).
            if (payload.get("painStatement") == null || !(payload.get("pain") instanceof String pain)
                    || disclosure.mayGo(Map.of(pain, true)).contains(pain)) {
                return null;
            }
            payload.put("painStatement", null);
            return payload;
        }
        if (!(payload.get("decisions") instanceof List<?> decisions)) {
            return null;
        }
        var worded = decidedPainWords(decisions);
        if (worded.isEmpty()) {
            return null;
        }
        var may = disclosure.mayGo(worded);
        if (may.containsAll(worded.keySet())) {
            return null;
        }
        var out = new java.util.ArrayList<Object>();
        for (var d : decisions) {
            if (d instanceof Map<?, ?> m && "PAIN".equals(m.get("objectKind")) && m.get("ref") instanceof String ref
                    && worded.containsKey(ref) && !may.contains(ref)) {
                var one = new LinkedHashMap<String, Object>((Map<String, Object>) m);
                one.put("name", null);
                out.add(one);
            } else {
                out.add(d);
            }
        }
        payload.put("decisions", out);
        return payload;
    }

    /** The pains of a decisions list that carry their words, each with whether its decision is CONFIRMED. */
    private static Map<String, Boolean> decidedPainWords(List<?> decisions) {
        var worded = new LinkedHashMap<String, Boolean>();
        for (var d : decisions) {
            if (d instanceof Map<?, ?> m && "PAIN".equals(m.get("objectKind")) && m.get("name") != null
                    && m.get("ref") instanceof String ref) {
                worded.merge(ref, "CONFIRMED".equals(m.get("decision")), Boolean::logicalAnd);
            }
        }
        return worded;
    }

    /**
     * The rows EdrakQi held back (EOC-001 art. 11) that may go now — the version still CONFIRMED and the amended
     * article confirmed — queued again, each audited; returns how many. A row a person held is never touched.
     */
    public int releaseHeldBack() {
        if (!properties.queueEnabled() || disclosure == null) {
            return 0;
        }
        var n = 0;
        for (var row : store.heldFor(SYSTEM_SUBJECT, HELD_BACK_REASON)) {
            if (row.kind() != FeedbackKind.CONFIRMED_PAIN
                    || !versionConfirmed(row.subjectRef(), row.subjectVersion())
                    || !disclosure.mayGoToAdvisor(row.subjectRef(), true)) {
                continue;
            }
            var released = tx.execute(status -> {
                if (!store.releaseIfHeld(row.id(), SYSTEM_SUBJECT, clock.instant())) {
                    return false;
                }
                audit.recordAllowed(system(), ACTION_RELEASED_BACK, OBJECT, row.id(), row.publicId(),
                        row.subjectVersion(), Map.of("kind", row.kind().name(), "subject", row.subjectRef(),
                                "from", "HELD", "to", "QUEUED",
                                "reason", "the amended EOC-001 Article 11 lets its confirmed statement go"));
                return true;
            });
            n += Boolean.TRUE.equals(released) ? 1 : 0;
        }
        return n;
    }

    private boolean withheld(FeedbackKind kind, String ref, Long version, Classification classification) {
        if (properties.admits(classification)) {
            return false;
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("kind", kind.name());
        detail.put("subject", ref);
        detail.put("classification", String.valueOf(classification));
        detail.put("ceiling", properties.ceiling().name());
        audit.recordAllowed(system(), ACTION_WITHHELD, OBJECT, null, null, version, detail);
        return true;
    }

    private HelixFeedbackStore.Row queued(HelixFeedbackStore.Row row) {
        if (row != null) {
            audit.recordAllowed(system(), ACTION_QUEUED, OBJECT, row.id(), row.publicId(), row.subjectVersion(),
                    Map.of("kind", row.kind().name(), "subject", row.subjectRef()));
        }
        return row;
    }

    private static List<String> areas(Object value) {
        try {
            if (value instanceof java.sql.Array array) {
                return Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
            }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException("The experience's areas could not be read: " + e.getMessage(), e);
        }
        return value instanceof String[] codes ? List.of(codes) : List.of();
    }
}
