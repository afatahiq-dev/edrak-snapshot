package com.isc.edrak.attention;

import java.time.Instant;
import java.util.Optional;

/**
 * Whether any conversation holds statements its record does not: words the
 * person said in the transcript that the relationship's turns never got.
 *
 * <p>The transcripts live with the console, and attention stands without one,
 * so attention owns this question and the console answers it. Where nothing
 * answers, there is no transcript to disagree with its record and nothing to
 * report.
 */
public interface StatementsOffTheRecord {

    /**
     * @param conversations how many conversations hold words their record lacks
     * @param statements    how many statements are missing across them
     * @param oldest        when the oldest of those conversations was opened; null when unknown
     */
    record Gap(long conversations, long statements, Instant oldest) {
    }

    /** The gap across every conversation, or empty when every transcript agrees with its record. */
    Optional<Gap> gap();
}
