package com.isc.edrak.pain.association;

import com.isc.edrak.common.Classification;

import java.util.List;
import java.util.Set;

/**
 * What the association scorer compares of one pain version: its words and area as the record holds them, who feels it,
 * where it is felt and what Helix said of it. Read from Postgres at association time; nothing here is stored or
 * indexed elsewhere (ruling M(c)).
 *
 * @param ref            {@code PAIN-…}
 * @param version        the version compared
 * @param statement      the person's words, verbatim
 * @param language       the statement's BCP-47 tag
 * @param areaCode       the governed area
 * @param personas       persona codes (lower case); empty when none named
 * @param classification the version's classification
 * @param experiences    the {@code EXP-…} the pain is tied to by a live pain_relationship (PROPOSED or CONFIRMED)
 * @param patterns       the {@code TXP-…} whose newest live version names one of those experiences
 * @param helix          Helix's words about this pain ({@code pain_relation}): SIMILAR and MAY_BE_SYMPTOM_OF
 */
public record PainFacts(String ref, long version, String statement, String language, String areaCode,
                        Set<String> personas, Classification classification, Set<String> experiences,
                        Set<String> patterns, List<HelixWords> helix) {

    public PainFacts {
        personas = personas == null ? Set.of() : Set.copyOf(personas);
        experiences = experiences == null ? Set.of() : Set.copyOf(experiences);
        patterns = patterns == null ? Set.of() : Set.copyOf(patterns);
        helix = helix == null ? List.of() : List.copyOf(helix);
        classification = classification == null ? Classification.INTERNAL : classification;
    }

    /**
     * One {@code pain_relation} row: what Helix said of the pain when it weighed it.
     *
     * @param kind           SIMILAR or MAY_BE_SYMPTOM_OF
     * @param text           Helix's words
     * @param relatedPainRef the pain on the record the words fold equal to (V173), or null
     * @param sourceRef      the weighing's {@code ENR-…}
     * @param suggestionRef  the ALTERNATIVE's {@code SUG-…}, or null
     */
    public record HelixWords(String kind, String text, String relatedPainRef, String sourceRef,
                             String suggestionRef) {

        public static final String SIMILAR = "SIMILAR";
        public static final String MAY_BE_SYMPTOM_OF = "MAY_BE_SYMPTOM_OF";
    }
}
