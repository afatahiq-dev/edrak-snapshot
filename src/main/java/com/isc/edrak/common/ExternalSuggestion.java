package com.isc.edrak.common;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/**
 * Something an external agent suggested, and the request it came from (the
 * owner's decision of 13 October 2026, "External enrichment").
 *
 * <p>What an outside agent says about experiences elsewhere is a proposal,
 * never ISC's knowledge, so it enters the record at a fixed, visible
 * {@link #CONFIDENCE} and keeps it when a person adopts it: adopting says the
 * area's authority accepts the suggestion as worth holding, not that ISC's
 * own people have evidenced it. Raising it from people's evidence is a later
 * decision, not something a confirmation does quietly.
 *
 * <p>Carried as a value rather than a flag so the write paths that accept an
 * external origin can insist on the {@code ENR-} reference that lets a
 * validator open the question and the answer before deciding.
 *
 * @param enrichmentRef the {@code ENR-########} request the suggestion came from
 */
public record ExternalSuggestion(String enrichmentRef) {

    /** The confidence every external suggestion carries, proposed and adopted alike. */
    public static final BigDecimal CONFIDENCE = new BigDecimal("0.5000");

    private static final Pattern REF = Pattern.compile("^ENR-\\d{8}$");

    public ExternalSuggestion {
        if (enrichmentRef == null || !REF.matcher(enrichmentRef).matches()) {
            throw new IllegalArgumentException(
                    "An external suggestion names the ENR- request it came from, not " + enrichmentRef + ".");
        }
    }
}
