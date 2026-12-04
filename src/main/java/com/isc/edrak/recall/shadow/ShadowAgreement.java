package com.isc.edrak.recall.shadow;

/**
 * The 2x2 of live measure vs shadow measure (Architecture ruling R-A4-02,
 * 2026-10-02).
 *
 * <p>The live measure is {@code semantic-contrast/1}: query-local, does the
 * best candidate stand out from the pool this query returned. The shadow
 * measure is corpus-relative semantic distinctiveness: how unusual the
 * candidate's similarity is against the background of the corpus as a whole.
 * Neither is a measure of comprehension. {@code PASS} means only that the
 * measure said the question is answerable — it does not mean the candidate
 * answers it, and nothing here licenses that reading.
 *
 * <p>The diagonal ({@link #PASS_PASS}, {@link #FAIL_FAIL}) is agreement and is
 * cheap to look at. The off-diagonal is the whole point of recording this:
 * {@link #PASS_FAIL} is a case production admitted that a corpus-relative view
 * finds unremarkable, {@link #FAIL_PASS} a case production withheld that a
 * corpus-relative view finds distinctive. Which of the two measures was right
 * in any given case is not derivable from this enum — it needs the human
 * judgement recorded in
 * {@link ShadowDistinctivenessObservation#getExpectedAnswerability()}.
 *
 * <p>The shadow measure has no effect on live decisions during the shadow
 * period. This value is evidence, never a verdict.
 */
public enum ShadowAgreement {

    /** Both measures said answerable. */
    PASS_PASS,

    /** Live said answerable, the corpus-background measure would not have. */
    PASS_FAIL,

    /** Live said not answerable, the corpus-background measure would have. */
    FAIL_PASS,

    /** Neither measure said answerable. */
    FAIL_FAIL;

    /**
     * @param live   did {@code semantic-contrast/1} pass
     * @param shadow did the corpus-background measure pass
     * @return the cell of the 2x2 these two verdicts fall in
     */
    public static ShadowAgreement of(boolean live, boolean shadow) {
        if (live) {
            return shadow ? PASS_PASS : PASS_FAIL;
        }
        return shadow ? FAIL_PASS : FAIL_FAIL;
    }

    /** True for the off-diagonal: the population the shadow period exists to review. */
    public boolean isDisagreement() {
        return this == PASS_FAIL || this == FAIL_PASS;
    }
}
