package com.isc.edrak.challenge;

import com.isc.edrak.common.Classification;

import java.time.Instant;
import java.util.Map;

/**
 * The stance of one item toward one hypothesis in a challenge assessment (ADR-102 part B; V163, {@code EVS-}): a record
 * recall returned, or a facet the suggestion touches, judged SUPPORTING, CONTRADICTING, INCONCLUSIVE or MISSING toward
 * the challenged pain version ({@code PAIN-…@n}) or the suggestion itself ({@code SUG-…}); by a rule, a model or a
 * person; with its confidence, its provenance and whether it has been validated. References and codes only, never
 * anyone's words.
 *
 * @param towardRef  the hypothesis: {@code PAIN-…@n} or {@code SUG-…}
 * @param towardKind PAIN, CHALLENGE, ALTERNATIVE or EXPERIMENT
 * @param itemKind   KNOWLEDGE, EXPERIENCE or FACET
 * @param itemRef    the record's ref, or the facet code
 * @param confidence 0–1; null for a rule
 * @param reason     a {@link StanceReason} code
 * @param provenance what was read (the recall, the relationships, the records and spans a model was shown, the model and
 *                   the prompt version); {@code disputedGround: true} when the record is in an open recorded
 *                   contradiction with another record that is not the pain's own ground (ADR-103 E, A-4)
 * @param supersededBy the EVS- that replaced this stance (ADR-103 E, A-6): a superseded stance counts nowhere, and is
 *                   never deleted, so a snapshot that names it still resolves; null while it is current
 */
public record EvidenceStance(String ref, String assessmentRef, String suggestionRef, String painRef, long painVersion,
                             String areaCode, String towardRef, String towardKind, String itemKind, String itemRef,
                             Long itemVersion, Stance stance, Basis basis, Double confidence, String reason,
                             Map<String, Object> provenance, Validation validation, String validatedVia,
                             String validatedBy, String validationReason, Instant validatedAt, String recordedBy,
                             Classification classification, Instant createdAt, String supersededBy,
                             Instant supersededAt) {

    public EvidenceStance {
        provenance = provenance == null ? Map.of() : provenance;
    }

    /** A current stance (never superseded). */
    public EvidenceStance(String ref, String assessmentRef, String suggestionRef, String painRef, long painVersion,
                          String areaCode, String towardRef, String towardKind, String itemKind, String itemRef,
                          Long itemVersion, Stance stance, Basis basis, Double confidence, String reason,
                          Map<String, Object> provenance, Validation validation, String validatedVia,
                          String validatedBy, String validationReason, Instant validatedAt, String recordedBy,
                          Classification classification, Instant createdAt) {
        this(ref, assessmentRef, suggestionRef, painRef, painVersion, areaCode, towardRef, towardKind, itemKind,
                itemRef, itemVersion, stance, basis, confidence, reason, provenance, validation, validatedVia,
                validatedBy, validationReason, validatedAt, recordedBy, classification, createdAt, null, null);
    }

    /** What an item says of a hypothesis. */
    public enum Stance { SUPPORTING, CONTRADICTING, INCONCLUSIVE, MISSING }

    /** Who or what judged it. */
    public enum Basis { RULE, MODEL, PERSON }

    /** Whether it may count in a conclusion: only VALIDATED does. */
    public enum Validation { ADVISORY, VALIDATED, REJECTED }

    public static final String ITEM_KNOWLEDGE = "KNOWLEDGE";
    public static final String ITEM_EXPERIENCE = "EXPERIENCE";
    public static final String ITEM_FACET = "FACET";
    public static final String TOWARD_PAIN = "PAIN";

    public static final String VIA_CONSTRUCTION = "CONSTRUCTION";
    public static final String VIA_PERSON = "PERSON";
    /** Reserved since V163: validated under one of the owner's standing rules. All such count as one source. */
    public static final String VIA_STANDING_RULE = "STANDING_RULE";
    /** Provenance flag: a recalled record disputed by a recorded contradiction that is not the pain's (A-4). */
    public static final String DISPUTED_GROUND = "disputedGround";

    /** Whether it counts in the record's conclusions. */
    public boolean validated() {
        return validation == Validation.VALIDATED && !superseded();
    }

    /** Whether a later stance replaced it: then it counts nowhere (ADR-103 E, A-6). */
    public boolean superseded() {
        return supersededBy != null;
    }

    /** Whether the rule recorded it as disputed ground elsewhere (ADR-103 E, A-4): INCONCLUSIVE, never refutation. */
    public boolean disputedGround() {
        return Boolean.TRUE.equals(provenance.get(DISPUTED_GROUND));
    }

    /** The (item, hypothesis) pair it speaks to: what the tallies count. */
    public String pair() {
        return itemKind + "|" + itemRef + "|" + towardRef;
    }

    /** The hypothesis {@code PAIN-…@n} of a pain version. */
    public static String painHypothesis(String painRef, long version) {
        return painRef + "@" + version;
    }
}
