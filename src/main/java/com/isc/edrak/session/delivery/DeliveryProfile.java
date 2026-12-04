package com.isc.edrak.session.delivery;

/**
 * How a session held under a profile is reached over MCP (BAIP-001 §9.1;
 * ADR-055). A directed session's events go out as
 * {@value McpNotificationSink#METHOD_DIRECTIVE}; every other session's as
 * {@value McpNotificationSink#METHOD}. Same envelope either way.
 */
public interface DeliveryProfile {

    /** The notification method for this session, or null when this profile does not hold it. */
    String mcpMethodFor(String sessionPublicId);
}
