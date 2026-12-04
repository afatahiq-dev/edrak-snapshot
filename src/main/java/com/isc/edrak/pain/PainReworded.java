package com.isc.edrak.pain;

/**
 * A pending pain was reworded on the person's words: {@code edrak.revise_pain} (ADR-100 part B) or a correction that
 * supersedes it ({@code edrak.propose_pain} with {@code supersedes}, ADR-081). Published inside the transaction that
 * recorded the new wording; a listener that reaches outside hears it after that commits.
 *
 * <p>23 November 2026: STRENGTHEN_PAIN told the agent "the new wording is weighed again", and nothing weighed it — a
 * pain was weighed once, in any version. The new wording is now weighed as REVISED
 * ({@link com.isc.edrak.enrichment.AutomaticEnrichment#onPainReworded}).
 *
 * @param painRef    the pain, {@code PAIN-…}
 * @param version    the new wording's version, PROPOSED
 * @param areaCode   its governed area
 * @param sessionRef the session the words were said in; null when none
 */
public record PainReworded(String painRef, long version, String areaCode, String sessionRef) {
}
