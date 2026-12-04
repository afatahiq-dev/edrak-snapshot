package com.isc.edrak.knowledge;

/**
 * Where a knowledge version came from, when it was not a person (V072).
 *
 * <p>Null is a person or an extraction, as every version before this was.
 * Only {@link #EXTERNAL_AGENT} exists: an outside agent's suggestion, with the
 * {@code ENR-} request as its reference and confidence fixed at
 * {@link com.isc.edrak.common.ExternalSuggestion#CONFIDENCE} — the rule
 * experiences and pains follow (ADR-053).
 */
public enum KnowledgeOrigin {
    EXTERNAL_AGENT
}
