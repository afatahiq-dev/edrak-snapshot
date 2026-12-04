package com.isc.edrak.governance;

/**
 * Section 2: "AI proposal != enterprise truth". PROPOSE_ONLY is the governed
 * default and the only mode Sprint 1 supports for agent callers.
 */
public enum AgentWriteMode {
    PROPOSE_ONLY,
    PROPOSE_AND_VALIDATE
}
