package com.isc.edrak.session;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * ADR-106 stage 1: whether EdrakQi reads an agent's conversation. The owner, 25 November 2026: <i>"EdrakQi should
 * delegate labeeb and nawaar to reveal pains in a broken experiences, not to get the conversation and reveal it
 * itself"</i>, Labeeb first (Q3).
 *
 * <p>For an agent named in {@code edrak.session.reading.off-for} (empty by default), EdrakQi still records the turns it
 * is sent, but does not read them: no topic is followed, nothing settled is digested, no unrecorded words are looked
 * for, no previous experience is matched to a turn, no Helix conversation focus is taken, no area misfit is told on
 * open or resume, no Helix probe or expert pain is offered, no missing facet is insisted on, and a sync answers with no
 * EdrakQi turn. What the agent itself files (pains, knowledge, answers) and Helix's verdicts on them are unchanged.
 */
@Component
public class ConversationReading {

    private final Set<String> offFor;
    private final AgentSessionRepository sessions;
    private final Map<String, String> agentOf = new ConcurrentHashMap<>();

    public ConversationReading(@Value("${edrak.session.reading.off-for:}") List<String> offFor,
                               AgentSessionRepository sessions) {
        this.offFor = offFor == null ? Set.of() : offFor.stream().filter(a -> a != null && !a.isBlank())
                .map(a -> a.strip().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        this.sessions = sessions;
    }

    /** The agents whose conversations EdrakQi does not read. */
    public Set<String> offFor() {
        return offFor;
    }

    /** Whether EdrakQi leaves this agent's conversations unread. */
    public boolean offForAgent(String agentId) {
        return agentId != null && !offFor.isEmpty() && offFor.contains(agentId.strip().toLowerCase(Locale.ROOT));
    }

    /** Whether EdrakQi leaves this session's conversation unread. */
    public boolean offFor(AgentSession session) {
        return session != null && offForAgent(session.getAgentId());
    }

    /** Whether EdrakQi leaves this session's conversation unread, by its SES- id; false for a session not found. */
    public boolean offForSession(String sessionPublicId) {
        if (offFor.isEmpty() || sessionPublicId == null || sessionPublicId.isBlank()) {
            return false;
        }
        var id = sessionPublicId.strip();
        var agent = agentOf.get(id);
        if (agent == null) {
            agent = sessions.findByPublicId(id).map(AgentSession::getAgentId).orElse(null);
            if (agent == null) {
                return false;
            }
            if (agentOf.size() > 50_000) {
                agentOf.clear();
            }
            agentOf.put(id, agent);
        }
        return offForAgent(agent);
    }

    /** Null-safe: a component built without the switch (a unit test) reads every conversation, as before. */
    public static boolean off(ConversationReading reading, String sessionPublicId) {
        return reading != null && reading.offForSession(sessionPublicId);
    }

    /** Null-safe, by the session itself. */
    public static boolean off(ConversationReading reading, AgentSession session) {
        return reading != null && reading.offFor(session);
    }
}
