package com.isc.edrak.suggestion;

import com.isc.edrak.common.Classification;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * One Helix suggestion ({@code SUG-########}) as read: never a proposal, never confirmable. It reaches the
 * record only when a person says it in their own words and an agent proposes those words citing it.
 *
 * @param detail        the kind's own fields (an experience's intent and outcomes, a knowledge type), as Helix gave them
 * @param seenIn        where Helix says it saw this (its surveys, sources), as given
 * @param affirmedBy    distinct people who said it in their own words
 * @param declinedBy    distinct people who did not recognise it
 * @param notHeardBy    times it was raised and nobody answered to it
 * @param resultingRefs the PAIN-, EXP-, TXP- or KN- refs proposed from people's words citing it
 * @param legacyRef     the PAIN-/EXP- it was moved from (V100), when it was moved
 */
public record HelixSuggestionView(String ref, SuggestionKind kind, String areaCode, String experienceRef,
                                  String enrichmentRef, String text, String language, Map<String, Object> detail,
                                  List<String> seenIn, Classification classification, int affirmedBy,
                                  int declinedBy, int notHeardBy, List<String> resultingRefs, String legacyRef,
                                  Instant createdAt) {

    public HelixSuggestionView {
        detail = detail == null ? Map.of() : Map.copyOf(detail);
        seenIn = seenIn == null ? List.of() : List.copyOf(seenIn);
        resultingRefs = resultingRefs == null ? List.of() : List.copyOf(resultingRefs);
    }
}
