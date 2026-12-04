package com.isc.edrak.challenge;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.TextSimilarity;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.recall.RecallEngine;
import com.isc.edrak.recall.RecallQuery;
import com.isc.edrak.recall.RecallResponse;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.suggestion.SuggestionKind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * EdrakQi checks Helix's challenge against its memory before it is put to the expert (ADR-100 part A, step 3 of the
 * manufacturing chain).
 *
 * <p>Helix's weighing of a pain offers alternatives, challenges and experiments, each filed as a suggestion (SUG-,
 * ADR-053 amendment 7). Before any of them becomes a move, this compares it with what ISC holds and records the
 * comparison once, as a {@code CHA-}:
 * <ul>
 *   <li>recall ({@link RecallEngine}, read-only and unchanged: no ranking, threshold or embedding is touched) is run
 *       over the suggestion's words in the pain's area, by a system caller cleared to the pain's own classification
 *       and to confirmed records only. The recall's query id is kept: its audit row is the evidence of what was read;</li>
 *   <li>each confirmed record recall returned is CONTRADICTING when recall reported it in an open recorded
 *       contradiction (ADR-038; the REL- and its other side are kept) — ISC's own memory disputes the ground the
 *       challenge stands on, which is what the expert must answer — and RELATED otherwise. No judgement is invented:
 *       recall makes no "supports" judgement on free text;</li>
 *   <li>since ADR-102 part B (V163) each item is also given a stance toward a hypothesis ({@link EvidenceStances}):
 *       by rule here, in the same transaction (CONTRADICTING, INCONCLUSIVE for what recall merely returned, MISSING
 *       for a facet with no evidence); by a model afterwards, advisory; by a person with authority over the area.
 *       Only validated stances count ({@link Assessment#contradictingRefs}, {@link Assessment#evidence}). Silence is
 *       no longer a classification of evidence: {@code silent} is no longer written (old rows keep theirs);</li>
 *   <li>the facets of the pain's experience its readiness shows MISSING or CONTRADICTED and whose words the
 *       suggestion's share a significant word with are noted as touched.</li>
 * </ul>
 *
 * <p>Nothing is sent anywhere: Helix's answer is already on the record, and this only reads ISC's memory about it
 * (Article 11 governs what leaves; nothing does here). An assessment is never testimony and changes no pain.
 */
@Service
public class ChallengeAssessments {

    private static final Logger log = LoggerFactory.getLogger(ChallengeAssessments.class);

    /** The system identity that runs the check. */
    public static final String CHECKED_BY = "edrakqi-challenge-check";
    public static final String OBJECT_CHALLENGE_ASSESSMENT = "CHALLENGE_ASSESSMENT";
    public static final String ACTION_ASSESSED = "CHALLENGE_ASSESSED";
    public static final String ACTION_READ = "CHALLENGE_ASSESSMENT_READ";

    public static final String CONTRADICTING = "CONTRADICTING";
    public static final String RELATED = "RELATED";
    public static final String SILENT = "SILENT";

    /** How many records recall is asked for. */
    static final int RECALL_LIMIT = 10;
    /** How much of the suggestion's words is asked, in characters. */
    static final int QUESTION_CHARS = 600;
    /** At most this many assessments in one listing. */
    static final int MOST_LISTED = 200;

    private static final Pattern REL = Pattern.compile("Recorded contradiction (REL-[0-9A-Za-z]+)");

    /** One assessment as read: references only, never the records' text. */
    public record Assessment(String ref, String suggestionRef, String suggestionKind, String enrichmentRef,
                             String areaCode, String painRef, long painVersion, String painState,
                             String experienceRef, String recallQueryId, String recallAnswerability,
                             List<Map<String, Object>> supporting, List<Map<String, Object>> contradicting,
                             List<Map<String, Object>> related, List<Map<String, Object>> silent,
                             List<Map<String, Object>> facetsTouched, Classification classification,
                             String contestRef, Instant createdAt, EvidenceStances.Evidence evidence,
                             boolean recallFailed) {

        /** As before ADR-103 E: recall ran. */
        public Assessment(String ref, String suggestionRef, String suggestionKind, String enrichmentRef,
                          String areaCode, String painRef, long painVersion, String painState,
                          String experienceRef, String recallQueryId, String recallAnswerability,
                          List<Map<String, Object>> supporting, List<Map<String, Object>> contradicting,
                          List<Map<String, Object>> related, List<Map<String, Object>> silent,
                          List<Map<String, Object>> facetsTouched, Classification classification,
                          String contestRef, Instant createdAt, EvidenceStances.Evidence evidence) {
            this(ref, suggestionRef, suggestionKind, enrichmentRef, areaCode, painRef, painVersion, painState,
                    experienceRef, recallQueryId, recallAnswerability, supporting, contradicting, related, silent,
                    facetsTouched, classification, contestRef, createdAt, evidence, false);
        }

        public Assessment {
            supporting = supporting == null ? List.of() : List.copyOf(supporting);
            contradicting = contradicting == null ? List.of() : List.copyOf(contradicting);
            related = related == null ? List.of() : List.copyOf(related);
            silent = silent == null ? List.of() : List.copyOf(silent);
            facetsTouched = facetsTouched == null ? List.of() : List.copyOf(facetsTouched);
            evidence = evidence == null ? EvidenceStances.Evidence.NONE : evidence;
        }

        /** The same, with each record above {@code ceiling} left out: never named to a reader not cleared for it. */
        Assessment within(Classification ceiling) {
            return new Assessment(ref, suggestionRef, suggestionKind, enrichmentRef, areaCode, painRef, painVersion,
                    painState, experienceRef, recallQueryId, recallAnswerability, cleared(supporting, ceiling),
                    cleared(contradicting, ceiling), cleared(related, ceiling), cleared(silent, ceiling),
                    facetsTouched, classification, contestRef, createdAt, evidence.within(ceiling), recallFailed);
        }

        Assessment withEvidence(EvidenceStances.Evidence e) {
            return new Assessment(ref, suggestionRef, suggestionKind, enrichmentRef, areaCode, painRef, painVersion,
                    painState, experienceRef, recallQueryId, recallAnswerability, supporting, contradicting, related,
                    silent, facetsTouched, classification, contestRef, createdAt, e, recallFailed);
        }

        /** The challenged hypothesis: {@code PAIN-…@n}. */
        public String painHypothesis() {
            return EvidenceStance.painHypothesis(painRef, painVersion);
        }

        /**
         * The records whose validated stance toward the pain version is CONTRADICTING (ADR-102 part B): the rule's
         * open recorded contradictions, unless a person decided otherwise, and a model's only once a person validated
         * it. What the INVESTIGATE move names and a contest is opened on; never an advisory stance.
         */
        public List<String> contradictingRefs() {
            return evidence.validatedRefs(painHypothesis(), EvidenceStance.Stance.CONTRADICTING);
        }

        /** The model's stances toward the pain version no person has decided: to ask about, never established. */
        public List<EvidenceStance> advisoryOnPain() {
            return evidence.advisoryToward(painHypothesis());
        }
    }

    /**
     * An assessed suggestion a conversation may be directed to put to the expert: the assessment within the
     * conversation's ceiling, and the suggestion's words and Helix's reason as Helix gave them.
     *
     * @param because Helix's evidence (a challenge), why (an alternative) or what it would show (an experiment); null
     *                when it gave none
     */
    public record Open(Assessment assessment, String text, String because, int sources) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ObjectProvider<RecallEngine> recall;
    private final ObjectProvider<ExperienceJourneyService> journeys;
    private final EvidenceStances stances;
    private final AuditService audit;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final EvidenceStanceProperties properties;

    public ChallengeAssessments(JdbcTemplate jdbc, ObjectMapper json, ObjectProvider<RecallEngine> recall,
                                ObjectProvider<ExperienceJourneyService> journeys, EvidenceStances stances,
                                AuditService audit, Clock clock, PlatformTransactionManager transactions,
                                EvidenceStanceProperties properties) {
        this.jdbc = jdbc;
        this.json = json;
        this.recall = recall;
        this.journeys = journeys;
        this.stances = stances;
        this.audit = audit;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.properties = properties == null
                ? new EvidenceStanceProperties(null, null, null, null, null, null, null) : properties;
    }

    public static final String ACTION_REASSESSED = "CHALLENGE_REASSESSED";

    /** What recall gave the check: the hits sorted, or that it did not run (ADR-103 E, A-12). */
    private record Recalled(String queryId, String answerability, List<Map<String, Object>> contradicting,
                            List<Map<String, Object>> related, boolean failed) {
    }

    private Recalled recallOver(Suggestion s, PainAt pain, String question, Classification ceiling,
                                Set<String> ownGround) {
        var contradicting = new ArrayList<Map<String, Object>>();
        var related = new ArrayList<Map<String, Object>>();
        var engine = recall.getIfAvailable();
        if (engine == null) {
            return new Recalled(null, null, contradicting, related, false);
        }
        try {
            var response = engine.recall(new RecallQuery(question, List.of(pain.areaCode()), null, false,
                    RECALL_LIMIT, false), checker(ceiling));
            sort(response, ceiling, contradicting, related, new HashSet<>());
            // ADR-103 E (A-4): a record disputed only with some other record is not against the pain. It is filed as
            // related, keeping its REL- and other side, flagged disputedGround; contradicting keeps the pain's own.
            var own = new ArrayList<Map<String, Object>>();
            for (var h : contradicting) {
                if (EvidenceStances.involvesOwnGround(h, ownGround)) {
                    own.add(h);
                } else {
                    var flagged = new LinkedHashMap<>(h);
                    flagged.put(EvidenceStance.DISPUTED_GROUND, true);
                    related.add(flagged);
                }
            }
            return new Recalled(response.queryId(),
                    response.answerability() == null ? null : response.answerability().name(), own, related, false);
        } catch (RuntimeException failed) {
            // The check is recorded with what it could not read, marked so the sweep runs it again (A-12).
            log.warn("{}: recall over Helix's words did not run; the assessment is marked recall_failed: {}",
                    s.ref(), failed.getMessage());
            return new Recalled(null, null, List.of(), List.of(), true);
        }
    }

    /**
     * The pain's own ground (ADR-103 E, A-4): the pain and each of its versions, its experience, the records its
     * revisions and reaffirmations cite, and the records and recorded contradictions its experience's readiness
     * shows. A recorded contradiction that involves none of these is not the pain's.
     */
    private Set<String> ownGround(String painRef, String experience,
                                  ExperienceJourneyService.Readiness readiness) {
        var out = new HashSet<String>();
        out.add(painRef);
        if (experience != null) {
            out.add(experience);
        }
        jdbc.queryForList("""
                        select jsonb_array_elements_text(caused_by) from pain_version_cause where pain_public_id = ?
                        union select jsonb_array_elements_text(evidence_refs) from pain_reaffirmation
                         where pain_public_id = ? and jsonb_typeof(evidence_refs) = 'array'
                        union select jsonb_array_elements_text(caused_by) from pain_reaffirmation
                         where pain_public_id = ? and jsonb_typeof(caused_by) = 'array'""",
                String.class, painRef, painRef, painRef).forEach(out::add);
        if (readiness != null && readiness.facets() != null) {
            for (var f : readiness.facets()) {
                if (f.evidence() != null) {
                    f.evidence().stream().map(ExperienceJourneyService.Item::id)
                            .filter(java.util.Objects::nonNull).forEach(out::add);
                }
                for (var c : f.contradictions()) {
                    if (c.covering() != null) {
                        out.add(c.covering());
                    }
                    if (!c.withheld() && c.other() != null) {
                        out.add(c.other());
                    }
                }
            }
        }
        out.removeIf(r -> r == null || r.isBlank());
        return out;
    }

    private ExperienceJourneyService.Readiness readiness(String experience, Classification ceiling) {
        var source = journeys.getIfAvailable();
        if (experience == null || source == null) {
            return null;
        }
        try {
            var journey = source.journeyAsRecorded(experience, checker(ceiling));
            return journey == null ? null : journey.readiness();
        } catch (RuntimeException unread) {
            log.debug("{}: the readiness was not read for a challenge's check: {}", experience, unread.getMessage());
            return null;
        }
    }

    // =========================================================================
    // the check
    // =========================================================================

    private record Suggestion(UUID id, String ref, SuggestionKind kind, String text, Map<String, Object> detail,
                              Classification classification, String areaCode, String experienceRef,
                              String enrichmentRef) {
    }

    private record PainAt(String ref, long version, String state, Classification classification, String areaCode) {
    }

    /**
     * Checks one suggestion against memory and records it, once; the assessment already recorded when it was. Empty
     * for a suggestion that is not an alternative, a challenge or an experiment about a pain on the record.
     * Not in a caller's transaction: recall runs in its own read-only one, and the row is written in another.
     */
    public Optional<Assessment> assess(String suggestionRef) {
        if (suggestionRef == null || suggestionRef.isBlank()) {
            return Optional.empty();
        }
        var known = byRef("a.suggestion_ref = ?", suggestionRef.strip());
        if (known.isPresent()) {
            return known;
        }
        var s = suggestion(suggestionRef.strip());
        if (s == null || !com.isc.edrak.suggestion.SuggestionKind.QUESTION_A_PAIN.contains(s.kind())) {
            return Optional.empty();
        }
        var pain = painOf(s);
        if (pain == null) {
            return Optional.empty();
        }
        var experience = s.experienceRef() != null ? s.experienceRef() : experienceOf(pain.ref());
        var ceiling = pain.classification();
        var because = because(s);
        var question = clip(s.text() + (because == null ? "" : " — " + because), QUESTION_CHARS);

        var readiness = readiness(experience, ceiling);
        var own = ownGround(pain.ref(), experience, readiness);
        var recalled = recallOver(s, pain, question, ceiling, own);
        var contradicting = recalled.contradicting();
        var related = recalled.related();
        var queryId = recalled.queryId();
        // Silence is no classification of evidence (ADR-102 part B): what recall did not return is given no stance.
        var facets = facetsTouched(readiness, question);
        var classification = s.classification().isAtLeastAsSensitiveAs(ceiling) ? s.classification() : ceiling;
        var ref = nextRef();
        var at = clock.instant();
        var recordedQueryId = queryId;
        var recordedAnswerability = recalled.answerability();
        var rules = EvidenceStances.ruleStances(new EvidenceStances.RuleInput(pain.ref(), pain.version(), s.ref(),
                s.kind().name(), queryId, experience, classification, contradicting, related, facets, own));
        var written = tx.execute(status -> {
            var id = UUID.randomUUID();
            var n = jdbc.update("""
                            insert into challenge_assessment (id, public_id, suggestion_id, suggestion_ref,
                                suggestion_kind, enrichment_ref, area_code, pain_ref, pain_version, pain_state,
                                experience_ref, recall_query_id, recall_answerability, supporting, contradicting,
                                related, silent, facets_touched, classification, created_at, recall_failed)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '[]'::jsonb, ?::jsonb, ?::jsonb,
                                '[]'::jsonb, ?::jsonb, ?, ?, ?)
                            on conflict (suggestion_id) do nothing""",
                    id, ref, s.id(), s.ref(), s.kind().name(), s.enrichmentRef(), pain.areaCode(), pain.ref(),
                    pain.version(), pain.state(), experience,
                    recordedQueryId == null ? null : UUID.fromString(recordedQueryId), recordedAnswerability,
                    json.writeValueAsString(contradicting), json.writeValueAsString(related),
                    json.writeValueAsString(facets), classification.name(), Timestamp.from(at), recalled.failed());
            if (n == 0) {
                return false;
            }
            stances.write(id, ref, pain.areaCode(), pain.ref(), pain.version(), s.ref(), rules, at);
            var detail = new LinkedHashMap<String, Object>();
            detail.put("suggestion", s.ref());
            detail.put("kind", s.kind().name());
            detail.put("pain", pain.ref());
            detail.put("painVersion", pain.version());
            if (experience != null) {
                detail.put("experience", experience);
            }
            if (recordedQueryId != null) {
                detail.put("recallQueryId", recordedQueryId);
            }
            detail.put("contradicting", contradicting.stream().map(h -> h.get("ref")).distinct().toList());
            detail.put("related", related.size());
            detail.put("recallFailed", recalled.failed());
            detail.put("stances", rules.size());
            detail.put("facetsTouched", facets.stream().map(f -> f.get("code")).toList());
            audit.recordAllowed(CallerIdentity.system(CHECKED_BY), ACTION_ASSESSED, OBJECT_CHALLENGE_ASSESSMENT, id,
                    ref, null, detail);
            return true;
        });
        if (!Boolean.TRUE.equals(written)) {
            // Another check of the same suggestion won the race: its record stands.
            return byRef("a.suggestion_ref = ?", s.ref());
        }
        return byRef("a.public_id = ?", ref);
    }

    /**
     * The checks whose recall failed and that the sweep may run again (fewer than {@code recall-retries} retries),
     * oldest first, at most {@code sweep-cap} (ADR-103 E, A-12).
     */
    public List<String> recallFailed() {
        return jdbc.queryForList("""
                        select public_id from challenge_assessment where recall_failed and recall_retries < ?
                         order by created_at, public_id limit ?""", String.class, properties.recallRetries(),
                properties.sweepCap());
    }

    /**
     * Runs the memory check of an assessment whose recall failed again (ADR-103 E, A-12): when recall answers now, the
     * row takes what it returned, {@code recall_failed} is cleared and the rule stances of the records are written
     * (the facets' were written the first time); when it fails again, one retry is counted. Audited
     * {@value #ACTION_REASSESSED} either way. Empty for an assessment that is unknown or did not fail.
     */
    public Optional<Assessment> reassess(String assessmentRef) {
        var row = jdbc.query("""
                        select id, suggestion_ref, pain_ref, pain_version, experience_ref, classification, area_code
                          from challenge_assessment where public_id = ? and recall_failed""",
                (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getLong(4),
                        rs.getString(5), classificationOf(rs.getString(6), Classification.RESTRICTED),
                        rs.getString(7)}, assessmentRef);
        if (row.isEmpty()) {
            return Optional.empty();
        }
        var r = row.getFirst();
        var id = (UUID) r[0];
        var s = suggestion((String) r[1]);
        var painRef = (String) r[2];
        var version = (Long) r[3];
        var experience = (String) r[4];
        var classification = (Classification) r[5];
        var painRows = jdbc.query("""
                        select p.public_id, v.version, v.state, v.classification, v.area_code from pain p
                        join pain_version v on v.pain_id = p.id where p.public_id = ? and v.version = ?""",
                (rs, n) -> painAt(rs), painRef, version);
        if (s == null || painRows.isEmpty()) {
            return Optional.empty();
        }
        var pain = painRows.getFirst();
        var ceiling = pain.classification();
        var because = because(s);
        var question = clip(s.text() + (because == null ? "" : " — " + because), QUESTION_CHARS);
        var readiness = readiness(experience, ceiling);
        var own = ownGround(pain.ref(), experience, readiness);
        var recalled = recallOver(s, pain, question, ceiling, own);
        var at = clock.instant();
        tx.executeWithoutResult(status -> {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("suggestion", s.ref());
            detail.put("recallFailed", recalled.failed());
            if (recalled.failed()) {
                jdbc.update("update challenge_assessment set recall_retries = recall_retries + 1, reassessed_at = ? "
                        + "where id = ? and recall_failed", Timestamp.from(at), id);
            } else {
                var n = jdbc.update("""
                                update challenge_assessment set recall_failed = false,
                                    recall_retries = recall_retries + 1, reassessed_at = ?, recall_query_id = ?,
                                    recall_answerability = ?, contradicting = ?::jsonb, related = ?::jsonb
                                 where id = ? and recall_failed""", Timestamp.from(at),
                        recalled.queryId() == null ? null : UUID.fromString(recalled.queryId()),
                        recalled.answerability(), json.writeValueAsString(recalled.contradicting()),
                        json.writeValueAsString(recalled.related()), id);
                if (n == 0) {
                    return; // another sweep got there first
                }
                var rules = EvidenceStances.ruleStances(new EvidenceStances.RuleInput(pain.ref(), pain.version(),
                        s.ref(), s.kind().name(), recalled.queryId(), experience, classification,
                        recalled.contradicting(), recalled.related(), List.of(), own));
                stances.write(id, assessmentRef, (String) r[6], pain.ref(), pain.version(), s.ref(), rules, at);
                detail.put("recallQueryId", recalled.queryId());
                detail.put("stances", rules.size());
            }
            audit.recordAllowed(CallerIdentity.system(CHECKED_BY), ACTION_REASSESSED, OBJECT_CHALLENGE_ASSESSMENT, id,
                    assessmentRef, null, detail);
        });
        return byRef("a.public_id = ?", assessmentRef);
    }

    /** The system caller recall is asked as: confirmed records only, cleared to the pain's classification. */
    private static CallerIdentity checker(Classification ceiling) {
        return new CallerIdentity(CHECKED_BY, ActorType.SYSTEM, null, "PLATFORM", ceiling,
                Set.of(CallerIdentity.SCOPE_READ));
    }

    /** Each confirmed record recall returned, contradicting or related; never a judgement recall did not make. */
    private static void sort(RecallResponse response, Classification ceiling, List<Map<String, Object>> contradicting,
                             List<Map<String, Object>> related, Set<String> returned) {
        // Recall's remembered contradictions (ADR-038) name the returned side first and the REL- in their detail.
        var disputed = new LinkedHashMap<String, List<String[]>>();
        for (var c : response.conflicts() == null ? List.<com.isc.edrak.recall.RecallConflict>of()
                : response.conflicts()) {
            var m = c.detail() == null ? null : REL.matcher(c.detail());
            if (m == null || !m.find()) {
                continue;
            }
            disputed.computeIfAbsent(c.leftPublicId(), k -> new ArrayList<>())
                    .add(new String[]{m.group(1), c.rightPublicId()});
        }
        for (var k : response.knowledge() == null ? List.<RecallResponse.RecalledKnowledge>of()
                : response.knowledge()) {
            if (!"CONFIRMED".equals(k.state()) || !k.institutionalAuthority()) {
                continue;
            }
            returned.add(k.canonicalPublicId());
            var classification = classificationOf(k.classification(), ceiling);
            var against = disputed.get(k.canonicalPublicId());
            if (against == null) {
                related.add(hit(k.canonicalPublicId(), k.version(), "KNOWLEDGE", classification, null, null));
            } else {
                for (var a : against) {
                    contradicting.add(hit(k.canonicalPublicId(), k.version(), "KNOWLEDGE", classification, a[0],
                            a[1]));
                }
            }
        }
        for (var e : response.experiences() == null
                ? List.<com.isc.edrak.experience.ExperienceRecallService.SimilarExperience>of()
                : response.experiences()) {
            if (e.canonicalPublicId() == null || !returned.add(e.canonicalPublicId())) {
                continue;
            }
            // Recall returned it to a caller cleared to the ceiling: it is at most that.
            related.add(hit(e.canonicalPublicId(), e.version(), "EXPERIENCE", ceiling, null, null));
        }
    }

    private static Classification classificationOf(String said, Classification fallback) {
        try {
            return said == null ? fallback : Classification.valueOf(said);
        } catch (IllegalArgumentException unknown) {
            return fallback;
        }
    }

    private static Map<String, Object> hit(String ref, Long version, String kind, Classification classification,
                                           String relationship, String other) {
        var out = new LinkedHashMap<String, Object>();
        out.put("ref", ref);
        if (version != null) {
            out.put("version", version);
        }
        out.put("kind", kind);
        out.put("classification", classification.name());
        if (relationship != null) {
            out.put("relationship", relationship);
        }
        if (other != null) {
            out.put("other", other);
        }
        return out;
    }

    /**
     * How far a suggestion's words overlap a facet's (ADR-103 E, A-5): the significant words they share, and their
     * share of the facet's own significant words.
     */
    record FacetOverlap(List<String> matched, double ratio, boolean touches) {
    }

    /**
     * Whether a suggestion's words touch a facet (pure): at least {@code minShared} significant words in common AND
     * those covering at least {@code minRatio} of the facet's own significant words. One shared word ("evening") is a
     * topic, not a claim about the facet, and never makes it the question (A-5). The matched words are kept, sorted,
     * so a reader sees why.
     */
    static FacetOverlap facetOverlap(String facetText, String words, int minShared, double minRatio) {
        var facet = new java.util.TreeSet<>(TextSimilarity.significantTokens(facetText));
        var shared = new java.util.TreeSet<>(facet);
        shared.retainAll(TextSimilarity.significantTokens(words));
        var ratio = facet.isEmpty() ? 0.0 : (double) shared.size() / facet.size();
        return new FacetOverlap(List.copyOf(shared), Math.round(ratio * 10_000.0) / 10_000.0,
                shared.size() >= Math.max(2, minShared) && ratio >= minRatio);
    }

    /**
     * The facets of the experience its readiness shows MISSING or CONTRADICTED that the suggestion's words touch, by
     * {@link #facetOverlap} over the facet's title, what it covers and its question; each with the words matched and
     * the ratio. Empty when the readiness cannot be read.
     */
    private List<Map<String, Object>> facetsTouched(ExperienceJourneyService.Readiness readiness, String words) {
        if (readiness == null || readiness.facets() == null) {
            return List.of();
        }
        var out = new ArrayList<Map<String, Object>>();
        for (var f : readiness.facets()) {
            if (!"MISSING".equals(f.status()) && !ExperienceJourneyService.CONTRADICTED.equals(f.status())) {
                continue;
            }
            var overlap = facetOverlap(String.join(" ", nonNull(f.title()), nonNull(f.covers()),
                    nonNull(f.question())), words, properties.facetMinShared(), properties.facetMinOverlap());
            if (!overlap.touches()) {
                continue;
            }
            var one = new LinkedHashMap<String, Object>();
            one.put("code", f.code());
            one.put("title", f.title());
            one.put("status", f.status());
            one.put("matched", overlap.matched());
            one.put("overlap", overlap.ratio());
            out.add(one);
        }
        return out;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    @SuppressWarnings("unchecked")
    private Suggestion suggestion(String ref) {
        var rows = jdbc.query("""
                        select id, public_id, kind, text, detail::text as detail, classification, area_code,
                               experience_ref, enrichment_ref
                          from helix_suggestion where public_id = ?""",
                (rs, n) -> {
                    Map<String, Object> detail;
                    try {
                        detail = rs.getString("detail") == null ? Map.of()
                                : json.readValue(rs.getString("detail"), Map.class);
                    } catch (RuntimeException unreadable) {
                        detail = Map.of();
                    }
                    SuggestionKind kind;
                    try {
                        kind = SuggestionKind.valueOf(rs.getString("kind"));
                    } catch (IllegalArgumentException unknown) {
                        return null;
                    }
                    return new Suggestion(rs.getObject("id", UUID.class), rs.getString("public_id"), kind,
                            rs.getString("text"), detail,
                            classificationOf(rs.getString("classification"), Classification.INTERNAL),
                            rs.getString("area_code"), rs.getString("experience_ref"),
                            rs.getString("enrichment_ref"));
                }, ref);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** The pain version the suggestion speaks to ({@code detail.aboutPain}, {@code detail.painVersion}). */
    private PainAt painOf(Suggestion s) {
        if (!(s.detail().get("aboutPain") instanceof String painRef) || painRef.isBlank()) {
            return null;
        }
        Long version = null;
        if (s.detail().get("painVersion") instanceof Number n) {
            version = n.longValue();
        } else if (s.detail().get("painVersion") instanceof String v && v.matches("\\d+")) {
            version = Long.parseLong(v);
        }
        var rows = version == null
                ? jdbc.query("""
                        select p.public_id, v.version, v.state, v.classification, v.area_code from pain p
                        join pain_version v on v.pain_id = p.id where p.public_id = ?
                        order by v.version desc limit 1""", (rs, n) -> painAt(rs), painRef)
                : jdbc.query("""
                        select p.public_id, v.version, v.state, v.classification, v.area_code from pain p
                        join pain_version v on v.pain_id = p.id where p.public_id = ? and v.version = ?""",
                (rs, n) -> painAt(rs), painRef, version);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static PainAt painAt(ResultSet rs) throws SQLException {
        return new PainAt(rs.getString(1), rs.getLong(2), rs.getString(3),
                classificationOf(rs.getString(4), Classification.INTERNAL), rs.getString(5));
    }

    /** The experience the pain lives in: a live relationship (confirmed first), else the latest observation's. */
    private String experienceOf(String painRef) {
        var related = jdbc.queryForList("""
                select e.public_id from pain_relationship r join pain p on p.id = r.pain_id
                join experience e on e.id = r.experience_id
                where p.public_id = ? and r.state in ('CONFIRMED', 'PROPOSED')
                order by (r.state = 'CONFIRMED') desc, r.proposed_at desc limit 1""", String.class, painRef);
        if (!related.isEmpty()) {
            return related.getFirst();
        }
        var observed = jdbc.queryForList("""
                select experience_ref from pain_observation where pain_public_id = ? and experience_ref is not null
                order by observed_at desc limit 1""", String.class, painRef);
        return observed.isEmpty() ? null : observed.getFirst();
    }

    /** Helix's reason as it gave it, for the kind: evidence, why, or what the experiment would show. */
    private static String because(Suggestion s) {
        var key = switch (s.kind()) {
            case CHALLENGE -> "evidence";
            case ALTERNATIVE -> "why";
            case EXPERIMENT -> "whatItWouldShow";
            default -> null;
        };
        return key != null && s.detail().get(key) instanceof String said && !said.isBlank() ? said.strip() : null;
    }

    private String nextRef() {
        var n = jdbc.queryForObject("select nextval('challenge_assessment_public_id_seq')", Long.class);
        return "CHA-%08d".formatted(n);
    }

    // =========================================================================
    // reads
    // =========================================================================

    private static final String COLUMNS = """
            a.public_id, a.suggestion_ref, a.suggestion_kind, a.enrichment_ref, a.area_code, a.pain_ref,
            a.pain_version, a.pain_state, a.experience_ref, a.recall_query_id, a.recall_answerability,
            a.supporting::text as supporting, a.contradicting::text as contradicting, a.related::text as related,
            a.silent::text as silent, a.facets_touched::text as facets_touched, a.classification, a.contest_ref,
            a.created_at, a.recall_failed""";

    private Optional<Assessment> byRef(String where, Object value) {
        var rows = withEvidence(jdbc.query("select " + COLUMNS + " from challenge_assessment a where " + where,
                (rs, n) -> assessment(rs), value));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /** One assessment as recorded, with all its stances; no reader's clearance applies. Internal: no audit. */
    public Optional<Assessment> find(String ref) {
        return ref == null || ref.isBlank() ? Optional.empty() : byRef("a.public_id = ?", ref.strip());
    }

    /** Each with its stances (ADR-102 part B). */
    private List<Assessment> withEvidence(List<Assessment> assessments) {
        var refs = assessments.stream().map(Assessment::ref).toList();
        if (refs.isEmpty()) {
            return assessments;
        }
        var held = stances.ofAssessments(refs);
        return assessments.stream()
                .map(a -> a.withEvidence(EvidenceStances.Evidence.of(held.getOrDefault(a.ref(), List.of())))).toList();
    }

    private Assessment assessment(ResultSet rs) throws SQLException {
        var query = rs.getObject("recall_query_id", UUID.class);
        return new Assessment(rs.getString("public_id"), rs.getString("suggestion_ref"),
                rs.getString("suggestion_kind"), rs.getString("enrichment_ref"), rs.getString("area_code"),
                rs.getString("pain_ref"), rs.getLong("pain_version"), rs.getString("pain_state"),
                rs.getString("experience_ref"), query == null ? null : query.toString(),
                rs.getString("recall_answerability"), maps(rs.getString("supporting")),
                maps(rs.getString("contradicting")), maps(rs.getString("related")), maps(rs.getString("silent")),
                maps(rs.getString("facets_touched")),
                classificationOf(rs.getString("classification"), Classification.RESTRICTED),
                rs.getString("contest_ref"), rs.getTimestamp("created_at").toInstant(), null,
                rs.getBoolean("recall_failed"));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> maps(String array) {
        try {
            if (array == null) {
                return List.of();
            }
            var out = new ArrayList<Map<String, Object>>();
            for (var item : (List<Object>) json.readValue(array, List.class)) {
                if (item instanceof Map<?, ?> m) {
                    out.add((Map<String, Object>) m);
                }
            }
            return out;
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }

    private static List<Map<String, Object>> cleared(List<Map<String, Object>> hits, Classification ceiling) {
        return hits.stream().filter(h -> ceiling.isAtLeastAsSensitiveAs(
                classificationOf(h.get("classification") == null ? null : String.valueOf(h.get("classification")),
                        Classification.RESTRICTED))).toList();
    }

    /**
     * The assessments of a pain or of an experience, newest first, those the person may read and, in each, only the
     * records they are cleared for. A person's read: an agent reads them only as its own conversation's moves.
     */
    public List<Assessment> list(String painRef, String experienceRef, CallerIdentity caller) {
        requirePerson(caller);
        if ((painRef == null || painRef.isBlank()) == (experienceRef == null || experienceRef.isBlank())) {
            throw new IllegalArgumentException("Name one of pain or experience: the assessments of a PAIN- or of an "
                    + "EXP-.");
        }
        var byPain = painRef != null && !painRef.isBlank();
        var rows = withEvidence(jdbc.query("select " + COLUMNS + " from challenge_assessment a where "
                        + (byPain ? "a.pain_ref = ?" : "a.experience_ref = ?")
                        + " order by a.created_at desc, a.public_id desc limit " + MOST_LISTED,
                (rs, n) -> assessment(rs), (byPain ? painRef : experienceRef).strip()));
        return rows.stream().filter(a -> caller.mayRead(a.classification())).map(a -> a.within(caller.clearance()))
                .toList();
    }

    /** One assessment, for a person cleared for it; not found otherwise, alike. */
    public Assessment require(String ref, CallerIdentity caller) {
        requirePerson(caller);
        var found = ref == null ? Optional.<Assessment>empty() : byRef("a.public_id = ?", ref.strip());
        if (found.isEmpty() || !caller.mayRead(found.get().classification())) {
            throw new ChallengeAssessmentNotFoundException(ref);
        }
        return found.get().within(caller.clearance());
    }

    private void requirePerson(CallerIdentity caller) {
        if (caller == null || caller.isAgent()) {
            if (caller != null) {
                audit.recordDenied(caller, ACTION_READ, OBJECT_CHALLENGE_ASSESSMENT, null, null, null,
                        Map.of("reason", "an agent reads challenges only as its own conversation's moves"));
            }
            throw new NotAuthorizedException("Challenge assessments are read by people. An agent is given the ones "
                    + "about its own conversation's pains as INVESTIGATE moves.");
        }
    }

    /**
     * The assessed suggestions about these pains that this conversation has not yet answered (no outcome recorded
     * from it), challenges first, oldest first; only those within {@code ceiling}, and in each only the records within
     * it. What the INVESTIGATE move is built from.
     */
    @SuppressWarnings("unchecked")
    public List<Open> openFor(String sessionPublicId, List<String> painRefs, Classification ceiling) {
        if (painRefs == null || painRefs.isEmpty()) {
            return List.of();
        }
        var limit = ceiling == null ? Classification.INTERNAL : ceiling;
        var rows = jdbc.query("select " + COLUMNS + """
                        , s.text as s_text, s.detail::text as s_detail, s.classification as s_classification
                        from challenge_assessment a join helix_suggestion s on s.id = a.suggestion_id
                        where a.pain_ref = any(?)
                          and not exists (select 1 from helix_suggestion_outcome o
                                          where o.suggestion_id = s.id and o.session_public_id = ?)
                        order by (a.suggestion_kind = 'CHALLENGE') desc, a.created_at, a.public_id
                        limit 40""",
                (rs, n) -> {
                    var a = assessment(rs);
                    var sc = classificationOf(rs.getString("s_classification"), Classification.RESTRICTED);
                    if (!limit.isAtLeastAsSensitiveAs(a.classification()) || !limit.isAtLeastAsSensitiveAs(sc)) {
                        return null;
                    }
                    Map<String, Object> detail;
                    try {
                        detail = rs.getString("s_detail") == null ? Map.of()
                                : json.readValue(rs.getString("s_detail"), Map.class);
                    } catch (RuntimeException unreadable) {
                        detail = Map.of();
                    }
                    var key = switch (a.suggestionKind()) {
                        case "CHALLENGE" -> "evidence";
                        case "ALTERNATIVE" -> "why";
                        default -> "whatItWouldShow";
                    };
                    var because = detail.get(key) instanceof String said && !said.isBlank() ? said.strip() : null;
                    var sources = detail.get("sources") instanceof List<?> l ? l.size() : 0;
                    return new Open(a, rs.getString("s_text"), because, sources);
                }, (Object) painRefs.toArray(String[]::new), sessionPublicId);
        var open = rows.stream().filter(java.util.Objects::nonNull).toList();
        var held = stances.ofAssessments(open.stream().map(o -> o.assessment().ref()).toList());
        return open.stream().map(o -> new Open(o.assessment()
                .withEvidence(EvidenceStances.Evidence.of(held.getOrDefault(o.assessment().ref(), List.of())))
                .within(limit), o.text(), o.because(), o.sources())).toList();
    }

    /** Records the contest an assessment opened. */
    void contested(String assessmentRef, String contestRef) {
        jdbc.update("update challenge_assessment set contest_ref = ? where public_id = ? and contest_ref is null",
                contestRef, assessmentRef);
    }

    private static String clip(String s, int most) {
        var flat = s == null ? "" : s.strip().replaceAll("\\s+", " ");
        return flat.length() <= most ? flat : flat.substring(0, most - 1) + "…";
    }
}
