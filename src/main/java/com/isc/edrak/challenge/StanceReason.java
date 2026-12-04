package com.isc.edrak.challenge;

import com.isc.edrak.challenge.EvidenceStance.Basis;
import com.isc.edrak.challenge.EvidenceStance.Stance;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Why an item takes the stance it does (ADR-102 part B): a short code, never free text from Helix, an expert or a
 * model. Each code belongs to one stance and to the bases that may give it.
 */
public enum StanceReason {

    /** A confirmed record recall returned inside an open recorded contradiction (ADR-038; ADR-100 §3). */
    OPEN_RECORDED_CONTRADICTION(Stance.CONTRADICTING, EnumSet.of(Basis.RULE)),
    /** Recall returned it; nobody has said what it shows. Similarity, recorded as exactly that. */
    RECALLED_NOT_JUDGED(Stance.INCONCLUSIVE, EnumSet.of(Basis.RULE)),
    /** A facet the suggestion touches that the readiness shows with no evidence. */
    FACET_MISSING(Stance.MISSING, EnumSet.of(Basis.RULE, Basis.PERSON)),

    /** It states the hypothesis, or a case of it. */
    ASSERTS_IT(Stance.SUPPORTING, EnumSet.of(Basis.MODEL, Basis.PERSON)),
    /** It does not state it, but what it states is what the hypothesis would lead one to expect. */
    CONSISTENT_WITH_IT(Stance.SUPPORTING, EnumSet.of(Basis.MODEL, Basis.PERSON)),
    /** It states the opposite, or a case that cannot be if the hypothesis holds. */
    DENIES_IT(Stance.CONTRADICTING, EnumSet.of(Basis.MODEL, Basis.PERSON)),
    /** It does not deny it, but what it states sits badly with it. */
    INCONSISTENT_WITH_IT(Stance.CONTRADICTING, EnumSet.of(Basis.MODEL, Basis.PERSON)),
    /** The same subject, and nothing that bears on whether the hypothesis holds. */
    SAME_TOPIC_NO_BEARING(Stance.INCONCLUSIVE, EnumSet.of(Basis.MODEL, Basis.PERSON)),
    /** It speaks to a different scope, place, time or population than the hypothesis. */
    DIFFERENT_SCOPE(Stance.INCONCLUSIVE, EnumSet.of(Basis.MODEL, Basis.PERSON));

    private final Stance stance;
    private final Set<Basis> bases;

    StanceReason(Stance stance, Set<Basis> bases) {
        this.stance = stance;
        this.bases = bases;
    }

    public Stance stance() {
        return stance;
    }

    /** Whether {@code basis} may give this reason for {@code s}. */
    public boolean fits(Stance s, Basis basis) {
        return stance == s && bases.contains(basis);
    }

    /** The code, read leniently (case, surrounding space); empty for one that is not a code. */
    public static Optional<StanceReason> of(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(code.strip().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException unknown) {
            return Optional.empty();
        }
    }

    /** Why a person validates or rejects a model's stance: codes, never prose. */
    public enum Validation {
        /** They read the record and it says what the model said it says. */
        CONFIRMED_ON_READING(true),
        /** The model misread the record. */
        MISREADS_THE_RECORD(false),
        /** The stance is about another hypothesis than the one named. */
        WRONG_HYPOTHESIS(false),
        /** The record has no bearing on the hypothesis. */
        NO_BEARING(false),
        /** The record no longer stands (superseded, archived, or withdrawn). */
        RECORD_SUPERSEDED(false);

        private final boolean validates;

        Validation(boolean validates) {
            this.validates = validates;
        }

        public boolean validates() {
            return validates;
        }

        public static Optional<Validation> of(String code) {
            if (code == null || code.isBlank()) {
                return Optional.empty();
            }
            try {
                return Optional.of(valueOf(code.strip().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException unknown) {
                return Optional.empty();
            }
        }
    }
}
