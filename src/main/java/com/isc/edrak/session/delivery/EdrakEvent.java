package com.isc.edrak.session.delivery;

import com.isc.edrak.session.AgentSessionEvent;

import java.util.List;
import java.util.Map;

/**
 * The {@code edrak_event} envelope of ARP-001 v1.1 §12 as it travels — the
 * same shape on every channel. Built from the durable row, never the other
 * way round: an event exists on the record before it is sent.
 */
public record EdrakEvent(
        String eventId,
        String sessionId,
        long sequence,
        String eventType,
        String correlationId,
        Map<String, Object> payload,
        String governanceState,
        List<String> provenanceRefs,
        String createdAt,
        boolean requiresAck) {

    public static EdrakEvent of(String sessionPublicId, AgentSessionEvent e) {
        return new EdrakEvent(e.getId().toString(), sessionPublicId, e.getSequence(), e.getEventType().name(),
                e.getCorrelationId(), e.getPayload(), e.getGovernanceState(), e.getProvenanceRefs(),
                e.getCreatedAt().toString(), e.isRequiresAck());
    }

    /**
     * The envelope as the session's agent is sent it: an {@code EDRAKQI_TURN}'s payload as the sync's answer reads
     * under {@code protocolVersion} ({@link com.isc.edrak.session.TurnPayloads}); every other event as stored.
     */
    public static EdrakEvent of(String sessionPublicId, AgentSessionEvent e, String protocolVersion) {
        return new EdrakEvent(e.getId().toString(), sessionPublicId, e.getSequence(), e.getEventType().name(),
                e.getCorrelationId(), com.isc.edrak.session.TurnPayloads.forAgent(e, protocolVersion),
                e.getGovernanceState(), e.getProvenanceRefs(), e.getCreatedAt().toString(), e.isRequiresAck());
    }
}
