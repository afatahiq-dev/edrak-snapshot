package com.isc.edrak.transaction;

/**
 * Where a transaction pattern or a service was proposed from (ADR-070, V089).
 *
 * <p>{@link #PERSON} and {@link #AGENT} follow the caller: a person proposing
 * at the console or over REST, an agent (Nawaar with its experts) over MCP.
 * {@link #EXTERNAL_AGENT} is an outside agent's suggestion (Helix, ADR-053):
 * only the enrichment path writes it, it names its {@code ENR-} request and it
 * carries {@code ExternalSuggestion.CONFIDENCE}, proposed and adopted alike.
 */
public enum TransactionOrigin {
    PERSON,
    AGENT,
    EXTERNAL_AGENT
}
