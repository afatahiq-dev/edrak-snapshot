-- ARP-001 v1.1, WP4: governance inside the live session.
--
-- The pen and the signature (§7.5, ruling 2). A human-mediated agent may
-- execute a confirmation, rejection, deferral or resolution on behalf of an
-- authenticated human — but only under an execution grant that human issued
-- with their own credential, for that session, for a short time, revocable.
-- The grant is the human's authenticated presence; the agent's credential
-- never carries the validate scope. The audit row of the act names the human
-- as the validator and the agent as the executor.
CREATE TABLE session_execution_grant (
    id             UUID          PRIMARY KEY,
    public_id      VARCHAR(32)   NOT NULL,
    session_id     UUID          NOT NULL REFERENCES agent_session (id),
    human_subject  VARCHAR(160)  NOT NULL,
    function_code  VARCHAR(64)   NOT NULL,
    clearance      VARCHAR(32)   NOT NULL,
    issued_at      TIMESTAMPTZ   NOT NULL,
    expires_at     TIMESTAMPTZ   NOT NULL,
    revoked_at     TIMESTAMPTZ,
    revoked_reason TEXT,
    executions     INTEGER       NOT NULL DEFAULT 0,
    CONSTRAINT ux_session_execution_grant_public_id UNIQUE (public_id)
);
CREATE INDEX ix_session_execution_grant_session ON session_execution_grant (session_id, expires_at DESC);

-- DEFER is a disposition, not a lifecycle state (v1.1 §7.1). A deferred
-- proposal stays PROPOSED; this row says a validator looked, chose not to
-- decide yet, why, and when it should come back. One open disposition per
-- object version; cleared when the object is decided.
CREATE TABLE review_disposition (
    id             UUID          PRIMARY KEY,
    object_type    VARCHAR(32)   NOT NULL,
    object_id      UUID          NOT NULL,
    public_id      VARCHAR(32)   NOT NULL,
    version        BIGINT,
    status         VARCHAR(16)   NOT NULL,
    reason         TEXT          NOT NULL,
    next_review_at TIMESTAMPTZ,
    decided_by     VARCHAR(160)  NOT NULL,
    decided_by_function VARCHAR(64) NOT NULL,
    decided_at     TIMESTAMPTZ   NOT NULL,
    executed_by    VARCHAR(160),
    cleared_at     TIMESTAMPTZ
);
CREATE UNIQUE INDEX ux_review_disposition_open ON review_disposition (object_type, object_id, coalesce(version, 0)) WHERE cleared_at IS NULL;
CREATE INDEX ix_review_disposition_due ON review_disposition (next_review_at) WHERE cleared_at IS NULL;

-- The deferral is a published fact like the others (v1.1 §7.1): the session
-- that proposed is told. Not projected.
ALTER TABLE outbox_event DROP CONSTRAINT ck_outbox_event_type;
ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_event_type CHECK (
    event_type IN (
        'SOURCE_REGISTERED', 'INGESTION_COMPLETED',
        'KNOWLEDGE_PROPOSED', 'KNOWLEDGE_CONFIRMED', 'KNOWLEDGE_SUPERSEDED',
        'KNOWLEDGE_REJECTED', 'KNOWLEDGE_ARCHIVED',
        'CAPABILITY_REGISTERED',
        'RELATIONSHIP_PROPOSED', 'RELATIONSHIP_CONFIRMED',
        'RELATIONSHIP_REJECTED', 'RELATIONSHIP_ARCHIVED',
        'EXPERIENCE_PROPOSED', 'EXPERIENCE_CONFIRMED', 'EXPERIENCE_SUPERSEDED',
        'EXPERIENCE_REJECTED', 'EXPERIENCE_ARCHIVED',
        'PATTERN_CONFIRMED', 'PATTERN_SUPERSEDED', 'PATTERN_REJECTED',
        'PERSONA_CONFIRMED', 'PERSONA_SUPERSEDED', 'PERSONA_REJECTED',
        'OUTCOME_CONFIRMED', 'OUTCOME_SUPERSEDED', 'OUTCOME_REJECTED',
        'PRINCIPLE_CONFIRMED', 'PRINCIPLE_SUPERSEDED', 'PRINCIPLE_REJECTED',
        'DECISION_RECORDED', 'DECISION_CONFIRMED', 'DECISION_REJECTED',
        'REVIEW_DEFERRED',
        'ASSEMBLY_PROPOSED', 'ASSEMBLY_CONFIRMED', 'ASSEMBLY_SUPERSEDED',
        'ASSEMBLY_REJECTED', 'ASSEMBLY_ARCHIVED',
        'EPISODE_RECORDED',
        'LEARNING_PROPOSED', 'LEARNING_CONFIRMED', 'LEARNING_SUPERSEDED',
        'LEARNING_REJECTED', 'LEARNING_ARCHIVED',
        'PROJECTION_REBUILD_REQUESTED'));
