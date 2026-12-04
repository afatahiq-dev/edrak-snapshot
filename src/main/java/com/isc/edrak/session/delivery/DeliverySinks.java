package com.isc.edrak.session.delivery;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The sinks attached to each session: an MCP session bound at open or
 * resume, and any SSE streams open right now. Read by the session's actor
 * on every flush, so a sink attached after an event was written still
 * receives it.
 */
@Component
public class DeliverySinks {

    private final Map<String, List<DeliverySink>> bySession = new ConcurrentHashMap<>();

    /** How many MCP channels' bindings are remembered; the oldest is forgotten first. */
    static final int MOST_CHANNELS = 10_000;

    /**
     * Which session each MCP channel was last bound to, by open or resume,
     * kept after its sink detaches: the wire names the session of a call that
     * names none by the channel it came on ({@code McpFailureSaidOnce}), and a
     * listening stream that died does not unbind the channel the calls still
     * arrive on.
     */
    private final Map<String, String> byChannel = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MOST_CHANNELS;
                }
            });

    /** The MCP channel {@code mcpSessionId} now carries the session {@code sessionId}. */
    public void bound(String mcpSessionId, String sessionId) {
        if (mcpSessionId != null && sessionId != null) {
            byChannel.put(mcpSessionId, sessionId);
        }
    }

    /** The session the MCP channel was last bound to, or null. */
    public String boundTo(String mcpSessionId) {
        return mcpSessionId == null ? null : byChannel.get(mcpSessionId);
    }

    public void attach(String sessionId, DeliverySink sink) {
        bySession.computeIfAbsent(sessionId, k -> new CopyOnWriteArrayList<>()).add(sink);
    }

    public void detach(String sessionId, DeliverySink sink) {
        var list = bySession.get(sessionId);
        if (list != null) {
            list.remove(sink);
            if (list.isEmpty()) {
                bySession.remove(sessionId);
            }
        }
    }

    /** Replaces every sink of one channel for a session — an MCP rebind on resume. */
    public void replace(String sessionId, String channel, DeliverySink sink) {
        var list = bySession.computeIfAbsent(sessionId, k -> new CopyOnWriteArrayList<>());
        list.removeIf(s -> s.channel().equals(channel));
        list.add(sink);
    }

    public List<DeliverySink> attached(String sessionId) {
        var list = bySession.get(sessionId);
        return list == null ? List.of() : List.copyOf(list);
    }

    /** Sends a keep-alive on every sink and drops the ones that are gone. */
    public void heartbeat(String sessionId) {
        var list = bySession.get(sessionId);
        if (list == null) {
            return;
        }
        var gone = new ArrayList<DeliverySink>();
        for (var sink : list) {
            try {
                if (!sink.heartbeat()) {
                    gone.add(sink);
                }
            } catch (RuntimeException failure) {
                gone.add(sink);
            }
        }
        gone.forEach(s -> detach(sessionId, s));
    }

    public void detachAll(String sessionId) {
        bySession.remove(sessionId);
    }

    /**
     * The channels reaching the agent, for its own delivery status.
     *
     * <p>Observers are left out deliberately. This map is what an agent is told
     * about its own session, and whether a human happens to be reading the
     * conversation right now is not part of the agent's delivery state. That a
     * conversation may be read by a validator is disclosed up front and
     * recorded in the audit (ADR-049); it is not announced into the session.
     */
    public Map<String, Integer> channelsOf(String sessionId) {
        var out = new java.util.LinkedHashMap<String, Integer>();
        for (var s : attached(sessionId)) {
            if (s.counts()) {
                out.merge(s.channel(), 1, Integer::sum);
            }
        }
        return out;
    }
}
