package com.isc.edrak.governance.audit;

import com.isc.edrak.governance.AuditOutcome;
import com.isc.edrak.security.ActorType;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** One read-audit row, complete on the request thread before it is handed to the writer. */
public record ReadAuditRow(
        UUID id,
        Instant occurredAt,
        String actor,
        ActorType actorType,
        String agentId,
        String action,
        String objectType,
        UUID objectId,
        String objectPublicId,
        Long objectVersion,
        AuditOutcome outcome,
        String correlationId,
        Map<String, Object> detail) {
}
