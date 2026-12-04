package com.isc.edrak.recall;

/**
 * Two surviving candidates that appear to cover the same ground and disagree
 * (specification section 11, step 12; reported in the section 11.2 contract).
 *
 * <p>A conflict is surfaced, never resolved. Edrak does not decide which of two
 * confirmed claims is right — both passed the same governance gates, and
 * choosing between them on a similarity score would be exactly the "opaque
 * score overriding governance" that section 11.1 forbids. The agent, or the
 * person behind it, is told that the corpus disagrees with itself and given
 * both canonical identities to take to an authority.
 *
 * @param leftPublicId  one claim
 * @param rightPublicId the other
 * @param similarity    how strongly they appear to be about the same thing
 * @param detail        what a reader needs to understand the disagreement
 */
public record RecallConflict(String leftPublicId, long leftVersion,
                             String rightPublicId, long rightVersion,
                             double similarity, String detail) {
}
