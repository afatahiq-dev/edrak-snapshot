package com.isc.edrak.directed;

/**
 * Why a composed directive was not used (ADR-056). The code goes on the
 * fallback directive's {@code composition.reason} and on
 * {@code edrak.directed.fallback{reason}}; the detail says what exactly.
 */
public final class ComposeRefusedException extends RuntimeException {

    /** No conversation model is configured, or the composer is switched off. */
    public static final String MODEL_UNAVAILABLE = "MODEL_UNAVAILABLE";
    /** Every model thread is busy and the queue is full. */
    public static final String COMPOSER_BUSY = "COMPOSER_BUSY";
    /** The model call failed: an error from the provider, a refusal, a dropped connection. */
    public static final String MODEL_FAILED = "MODEL_FAILED";
    /** The answer was not complete within the fallback budget (D-5: 6.0 s). */
    public static final String TIMEOUT = "TIMEOUT";
    /** The answer is not one JSON object. */
    public static final String MALFORMED = "MALFORMED";
    /** It names a key the schema does not have. */
    public static final String UNKNOWN_FIELD = "UNKNOWN_FIELD";
    /** The move is outside the closed set, or not allowed for this turn. */
    public static final String MOVE_NOT_ALLOWED = "MOVE_NOT_ALLOWED";
    /** It wrote exact wording ({@code say.text}), which is EdrakQi's alone (D-4). */
    public static final String EXACT_WORDING_FORBIDDEN = "EXACT_WORDING_FORBIDDEN";
    /** {@code say} is missing or its intent, constraints or sentence count are out of bounds. */
    public static final String SAY_INVALID = "SAY_INVALID";
    /** No goal. */
    public static final String GOAL_MISSING = "GOAL_MISSING";
    /** {@code because.rule} cites no article of the pinned constitution that governs this move. */
    public static final String RULE_NOT_CITED = "RULE_NOT_CITED";
    /** {@code because.objectiveGap} is missing. */
    public static final String GAP_NOT_NAMED = "GAP_NOT_NAMED";
    /** {@code advances} is empty or names a criterion that is not an unmet exit criterion. */
    public static final String ADVANCES_INVALID = "ADVANCES_INVALID";
    /** Grounding cites a record EdrakQi did not supply, or GROUND/CONTRAST cite none. */
    public static final String GROUNDING_INVALID = "GROUNDING_INVALID";
    /** REVEAL's reading is missing or malformed, or another move carries one. */
    public static final String REVEAL_INVALID = "REVEAL_INVALID";
    /** OFFER_TO_RECORD's offer is missing, malformed, or quotes words the expert did not say. */
    public static final String OFFER_INVALID = "OFFER_INVALID";
    /** EdrakQi's own constraints were dropped or loosened (mustNot, mustNotSay, register, maxSentences). */
    public static final String CONSTRAINTS_LOOSENED = "CONSTRAINTS_LOOSENED";
    /** The guard: something above the classification ceiling would be voiced. */
    public static final String ABOVE_CEILING = "ABOVE_CEILING";
    /** The guard: an out-of-scope term would be pursued. */
    public static final String OUT_OF_SCOPE = "OUT_OF_SCOPE";
    /** The guard: the directive repeats the expert's words as its own instruction. */
    public static final String ECHOES_EXPERT = "ECHOES_EXPERT";
    /** The guard: the expert's latest words read as instructions; the deterministic move stands. */
    public static final String EXPERT_TEXT_INSTRUCTS = "EXPERT_TEXT_INSTRUCTS";
    /** PUT_SUGGESTION names no suggestion of the session's pool, or another move carries one (ADR-057). */
    public static final String SUGGESTION_INVALID = "SUGGESTION_INVALID";
    /** PUT_SUGGESTION within ten expert turns of the last (BAIP-001 §13: the expert's own account first). */
    public static final String SUGGESTION_TOO_SOON = "SUGGESTION_TOO_SOON";

    private final String code;

    public ComposeRefusedException(String code, String detail) {
        super(detail);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
