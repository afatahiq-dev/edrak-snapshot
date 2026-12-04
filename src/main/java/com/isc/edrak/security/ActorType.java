package com.isc.edrak.security;

/** Who is acting. Every MCP call is attributed to a registered identity (section 17). */
public enum ActorType {
    HUMAN,
    AGENT,
    SYSTEM
}
