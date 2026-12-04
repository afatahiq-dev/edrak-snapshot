package com.isc.edrak.solution;

/**
 * Where a solution was proposed from (ADR-071, V096).
 *
 * <p>{@link #PERSON} and {@link #AGENT} follow the caller: a person over REST,
 * an agent (Labeeb, with the person who met the pain) over MCP.
 * {@link #EXTERNAL_AGENT} is an outside agent's suggestion: only Java writes
 * it, it names its {@code ENR-} request and carries
 * {@code ExternalSuggestion.CONFIDENCE}, as ADR-070's objects do.
 */
public enum SolutionOrigin {
    PERSON,
    AGENT,
    EXTERNAL_AGENT
}
