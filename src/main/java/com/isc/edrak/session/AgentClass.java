package com.isc.edrak.session;

/** The relationship classes of ARP-001 §3.1. */
public enum AgentClass {
    BUSINESS_AGENT,
    ENTERPRISE_AGENT,
    /** Phase 3: refused for a persistent relationship until the Agent Hub M0 provides real capability agents. */
    CAPABILITY_AGENT,
    /** The only class that may execute a governance decision, and only for an authenticated human (§7.5). */
    HUMAN_MEDIATED_AGENT
}
