package com.isc.edrak.hypothesis;

import com.isc.edrak.challenge.EvidenceStance;

import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Whether a hypothesis's validated support is independent enough to establish it (ADR-103 part E, audit A-10; goal
 * §5.6: convergence is not truth, no self-confirmation). Pure.
 *
 * <p>Each validated, current stance that supports a hypothesis has one <em>source</em>: the person who recorded it
 * (a PERSON stance), or the person who validated it (a MODEL stance). Every stance validated under one of the owner's
 * standing rules ({@code validated_via = STANDING_RULE}) counts together as <b>one</b> source, whatever rule or
 * however many stances. A RULE stance is no source (it never supports). A source that is the pain's proposer, or the
 * person whose testimony the pain records, is not counted at all.
 *
 * <p>ESTABLISHED needs at least {@code minimum} distinct counted sources (never fewer than two).
 */
public final class IndependentSupport {

    /** The one source all standing-rule validations count as. */
    public static final String STANDING_RULE = "STANDING_RULE";

    /** Why understanding is not ESTABLISHED although standing and margin would allow it. */
    public static final String TOO_FEW_INDEPENDENT_VALIDATORS = "TOO_FEW_INDEPENDENT_VALIDATORS";

    private IndependentSupport() {
    }

    /** Who a supporting stance comes from; empty when it is no source (not validated, superseded, a rule). */
    public static Optional<String> source(EvidenceStance s) {
        if (s == null || !s.validated() || s.basis() == EvidenceStance.Basis.RULE) {
            return Optional.empty();
        }
        if (EvidenceStance.VIA_STANDING_RULE.equals(s.validatedVia())) {
            return Optional.of(STANDING_RULE);
        }
        var who = s.basis() == EvidenceStance.Basis.PERSON
                ? (s.recordedBy() != null ? s.recordedBy() : s.validatedBy())
                : s.validatedBy();
        return who == null || who.isBlank() ? Optional.empty() : Optional.of(who.strip());
    }

    /** The distinct sources of this support, those with a stake in the pain left out; sorted. */
    public static Set<String> sources(Collection<EvidenceStance> support, Set<String> excluded) {
        var out = new TreeSet<String>();
        if (support == null) {
            return out;
        }
        for (var s : support) {
            source(s).filter(who -> excluded == null || !excluded.contains(who)).ifPresent(out::add);
        }
        return out;
    }

    /** Whether the support comes from at least {@code minimum} (at least two) independent sources. */
    public static boolean suffices(Collection<EvidenceStance> support, Set<String> excluded, int minimum) {
        return sources(support, excluded).size() >= Math.max(2, minimum);
    }
}
