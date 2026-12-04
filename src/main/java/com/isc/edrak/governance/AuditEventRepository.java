package com.isc.edrak.governance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AuditEventRepository extends JpaRepository<AuditEvent, UUID> {

    /**
     * The audit trail of one object, of one kind (ADR-028).
     *
     * <p>{@code audit_record.object_id} is a bare UUID addressing whatever
     * {@code object_type} names, so an unqualified lookup returns another type's
     * history whenever two ids collide — and the result reads as this object's
     * trail rather than as an error.
     */
    List<AuditEvent> findByObjectIdAndObjectTypeOrderByOccurredAtAsc(
            UUID objectId, String objectType);

    List<AuditEvent> findByCorrelationIdOrderByOccurredAtAsc(String correlationId);

    /** The first act of an outcome on one version, by its public reference: for a proposal, the act that made it. */
    java.util.Optional<AuditEvent> findFirstByObjectPublicIdAndObjectVersionAndOutcomeOrderByOccurredAtAsc(
            String objectPublicId, Long objectVersion, AuditOutcome outcome);

    /** The latest rows of one action since a moment, newest first (the own-proposal watch, ADR-095 Phase 1). */
    List<AuditEvent> findTop500ByActionAndOccurredAtGreaterThanEqualOrderByOccurredAtDesc(String action,
                                                                                          java.time.Instant since);

    long countByActionAndOccurredAtGreaterThanEqual(String action, java.time.Instant since);
}
