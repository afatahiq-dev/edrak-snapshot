package com.isc.edrak.experience;

/**
 * Where an experience version came from, when it was not a person.
 *
 * <p>Null is a person — every version written before external enrichment, and
 * every one a person or the conversation proposes now.
 *
 * <ul>
 *   <li>{@link #EXTERNAL_AGENT}: an outside agent's suggestion, with the
 *       {@code ENR-} request as its reference and confidence fixed at
 *       {@link com.isc.edrak.common.ExternalSuggestion#CONFIDENCE}.</li>
 *   <li>{@link #SYSTEM}: EdrakQi's own composition, agreed by the agents in a
 *       negotiation (fix 4, ADR-074), with the {@code NEG-} as its reference
 *       and no confidence fixed on it. Still a proposal: a person confirms it.</li>
 *   <li>{@link #COMPOSED}: EdrakQi composed it from the confirmed record around a core pain (ADR-107), with the
 *       {@code CPS-} composition as its reference, which says what it was made from and what is still open. No
 *       confidence fixed on it. Still a proposal.</li>
 * </ul>
 */
public enum ExperienceOrigin {
    EXTERNAL_AGENT,
    SYSTEM,
    COMPOSED
}
