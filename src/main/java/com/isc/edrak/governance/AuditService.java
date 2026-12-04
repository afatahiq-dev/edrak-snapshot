package com.isc.edrak.governance;

import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/**
 * Writes the governance audit trail (section 17).
 *
 * <p>A denied action is audited too: the record that someone was refused is as
 * important as the record that someone succeeded. Denials are written in their
 * own transaction so they survive the rollback of the action they refused.
 */
@Service
public class AuditService {

    public static final String OBJECT_KNOWLEDGE_VERSION = "KNOWLEDGE_VERSION";
    public static final String OBJECT_SOURCE_ARTIFACT = "SOURCE_ARTIFACT";
    public static final String OBJECT_EXPERIENCE_VERSION = "EXPERIENCE_VERSION";
    public static final String OBJECT_PATTERN_VERSION = "PATTERN_VERSION";
    public static final String OBJECT_PERSONA_VERSION = "PERSONA_VERSION";
    public static final String OBJECT_OUTCOME_VERSION = "OUTCOME_VERSION";
    public static final String OBJECT_PRINCIPLE_VERSION = "PRINCIPLE_VERSION";
    public static final String OBJECT_DECISION_RECORD = "DECISION_RECORD";

    private final AuditEventRepository repository;
    private final Clock clock;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.governance.audit.ReadAuditWriter> readWriter;
    private final org.springframework.beans.factory.ObjectProvider<AuditService> self;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.observability.RelationshipMetrics> metrics;

    public AuditService(AuditEventRepository repository, Clock clock,
                        org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.observability.RelationshipMetrics> metrics,
                        org.springframework.beans.factory.ObjectProvider<com.isc.edrak.governance.audit.ReadAuditWriter> readWriter,
                        org.springframework.beans.factory.ObjectProvider<AuditService> self) {
        this.repository = repository;
        this.clock = clock;
        this.metrics = metrics;
        this.readWriter = readWriter;
        this.self = self;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordAllowed(CallerIdentity caller, String action, String objectType, UUID objectId,
                              String objectPublicId, Long objectVersion, Map<String, Object> detail) {
        record(caller, action, objectType, objectId, objectPublicId, objectVersion,
                AuditOutcome.ALLOWED, detail);
    }

    /**
     * Records a permitted read.
     *
     * <p>{@code REQUIRES_NEW} rather than {@code MANDATORY}, and that is the
     * whole point of the method existing. A read runs in a read-only
     * transaction, and Hibernate does not flush one — so an audit row written
     * with {@link #recordAllowed} from a read path is silently discarded. The
     * call looks correct, the test of the read passes, and the audit trail is
     * simply empty.
     *
     * <p>A read also has no write to bind its audit to. Section 17 requires
     * reads of sensitive memory to be audited, and that record has to commit on
     * its own or not exist.
     */
    public void recordRead(CallerIdentity caller, String action, String objectType, UUID objectId,
                           String objectPublicId, Long objectVersion,
                           Map<String, Object> detail) {
        var writer = readWriter.getIfAvailable();
        if (writer != null && writer.enabled()) {
            // On the writer's own connection, so a reader holding its read-only
            // connection never waits for a second one from the pool (the
            // 2026-09-15 deadlock). Still before the read is served.
            writer.write(new com.isc.edrak.governance.audit.ReadAuditRow(UUID.randomUUID(), clock.instant(),
                    caller.subject(), caller.actorType(), caller.agentId(), action, objectType, objectId,
                    objectPublicId, objectVersion, AuditOutcome.ALLOWED, CorrelationId.current(), detail));
            var m = metrics.getIfAvailable();
            if (m != null) {
                m.onAudit(action, false);
            }
            return;
        }
        self.getObject().recordReadInOwnTransaction(caller, action, objectType, objectId, objectPublicId, objectVersion, detail);
    }

    /** The original path, kept for {@code edrak.audit.read-writer.enabled=false}: a second pooled connection per read. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordReadInOwnTransaction(CallerIdentity caller, String action, String objectType, UUID objectId,
                                           String objectPublicId, Long objectVersion,
                                           Map<String, Object> detail) {
        record(caller, action, objectType, objectId, objectPublicId, objectVersion,
                AuditOutcome.ALLOWED, detail);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordDenied(CallerIdentity caller, String action, String objectType, UUID objectId,
                             String objectPublicId, Long objectVersion, Map<String, Object> detail) {
        record(caller, action, objectType, objectId, objectPublicId, objectVersion,
                AuditOutcome.DENIED, detail);
    }

    /**
     * Records an action that was permitted and then did not succeed: a document
     * that could not be read, a consult that never got an answer, a projection
     * EdrakQi stopped retrying.
     *
     * <p>{@link AuditOutcome#FAILED} was in the schema from the first migration
     * and nothing wrote it, so these were recorded as ALLOWED, and a reader of
     * the trail could not tell "this happened" from "this was tried and broke"
     * without opening every row's detail. Joins the caller's transaction when
     * there is one, so the failure commits with the state that records it.
     */
    @Transactional
    public void recordFailed(CallerIdentity caller, String action, String objectType, UUID objectId,
                             String objectPublicId, Long objectVersion, Map<String, Object> detail) {
        record(caller, action, objectType, objectId, objectPublicId, objectVersion,
                AuditOutcome.FAILED, detail);
    }

    private void record(CallerIdentity caller, String action, String objectType, UUID objectId,
                        String objectPublicId, Long objectVersion, AuditOutcome outcome,
                        Map<String, Object> detail) {
        repository.save(new AuditEvent(
                clock.instant(),
                caller.subject(),
                caller.actorType(),
                caller.agentId(),
                action,
                objectType,
                objectId,
                objectPublicId,
                objectVersion,
                outcome,
                CorrelationId.current(),
                detail));
        // ARP-001 §16: the governance series are read off the record's own actions (WP8).
        var m = metrics.getIfAvailable();
        if (m != null) {
            m.onAudit(action, outcome == AuditOutcome.DENIED);
        }
    }
}
