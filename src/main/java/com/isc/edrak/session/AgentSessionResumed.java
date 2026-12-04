package com.isc.edrak.session;

import java.util.List;

/**
 * An agent has just resumed a relationship, published after the resume commits, as {@link AgentSessionOpened} is
 * after an open. A listener that speaks into the session needs it readable and its state settled.
 */
public record AgentSessionResumed(String sessionPublicId, String agentId, AgentClass agentClass,
                                  List<String> domainScope) {
}
