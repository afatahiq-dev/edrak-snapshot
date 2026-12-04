package com.isc.edrak.directed;

/**
 * The closed set of moves (BAIP-001 §7.3). An agent may not invent one.
 *
 * <p>EdrakQi issues OPEN, ASK, PROBE, REFLECT, REDIRECT, PARK, PAUSE, CLOSE and
 * HOLD deterministically (ADR-055, ADR-056), and OFFER_TO_RECORD when every exit
 * criterion is met and an experience the expert evidenced is not yet on the
 * record (ADR-060). The conversation model may compose
 * ASK, PROBE, REFLECT, GROUND, CONTRAST, PUT_SUGGESTION, REVEAL,
 * OFFER_TO_RECORD, REDIRECT and PARK ({@link DirectiveSchema#COMPOSABLE}).
 * PUT_SUGGESTION (ADR-057) only when the session's suggestion pool holds one
 * not yet put to the expert, at most once per ten expert turns.
 */
public enum Move {
    OPEN,
    ASK,
    PROBE,
    REFLECT,
    GROUND,
    CONTRAST,
    PUT_SUGGESTION,
    REVEAL,
    OFFER_TO_RECORD,
    REDIRECT,
    PARK,
    PAUSE,
    CLOSE,
    HOLD
}
