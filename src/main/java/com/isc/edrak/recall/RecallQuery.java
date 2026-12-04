package com.isc.edrak.recall;

import java.time.LocalDate;
import java.util.List;

/**
 * What a caller asked for.
 *
 * @param question    the natural-language question
 * @param domains     optional domain restriction, narrowing what is searched
 * @param asOf        the date the answer should be true on; defaults to today
 * @param includeSuperseded explicit intent to reach outside default recall
 *                          (section 6.2), which is authorized separately
 * @param limit       maximum grounded objects to return
 * @param includeProposed explicit intent to reach work that is not yet
 *                        institutional truth. The mirror of
 *                        {@code includeSuperseded}: one reaches behind the
 *                        current answer, the other reaches in front of it, and
 *                        neither is what "what does ISC know" means. Honoured
 *                        only for a caller entitled to see proposals.
 */
public record RecallQuery(
        String question,
        List<String> domains,
        LocalDate asOf,
        boolean includeSuperseded,
        Integer limit,
        boolean includeProposed) {

    public RecallQuery {
        domains = domains == null ? List.of() : List.copyOf(domains);
    }

    /** Ordinary recall: confirmed truth only, which is the default and the point. */
    public RecallQuery(String question, List<String> domains, LocalDate asOf,
                       boolean includeSuperseded, Integer limit) {
        this(question, domains, asOf, includeSuperseded, limit, false);
    }
}
