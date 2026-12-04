package com.isc.edrak.pain.semantic;

import com.isc.edrak.common.Classification;

import java.time.Instant;

/**
 * What one intake did (ADR-046 amendment 4), published by {@link com.isc.edrak.pain.PainIntake} for a pain brought new
 * or matched (never a correction or a corroboration): the shadow asks the pain index, after the intake commits, what it
 * would have done with the same words.
 *
 * @param pain          the pain the words now stand on: the matched one, or the one just proposed
 * @param verdict       MATCHED or NOT_ON_LIST
 * @param lexicalBest   the best word overlap intake found
 * @param weighed       whether the pain was offered to Helix to weigh
 */
public record PainIntakeHeard(String pain, int version, String area, String statement, Classification classification,
                              String verdict, double lexicalBest, boolean weighed, String sessionRef, Instant at) {
}
