-- ARP-001 v1.1, WP1: the relationship is durable.
--
-- An agent session is the governed record of a continuous relationship
-- between one agent credential and EdrakQi: who the agent is (the identity
-- envelope, verified against the credential), for whom it acts, what the
-- conversation is about (the bootstrap context), where it stands (the state
-- machine of §5.1), and the material turns it made available (§5.4). The
-- turns are the transcript; on close a human validator seals them as a
-- conversation source (ADR-036), so every proposal made in the session cites
-- the words that were said. The event log is the ordered, durable record of
-- everything EdrakQi says into the session (§12–13); WP2 delivers it.
CREATE SEQUENCE session_public_id_seq START 1;

CREATE TABLE agent_session (
    id                   UUID          PRIMARY KEY,
    public_id            VARCHAR(32)   NOT NULL,
    -- the identity envelope (§3.2), as verified
    agent_id             VARCHAR(160)  NOT NULL,
    agent_class          VARCHAR(32)   NOT NULL,
    agent_version        VARCHAR(64),
    organization         VARCHAR(64)   NOT NULL,
    domain_scope         TEXT[]        NOT NULL DEFAULT '{}',
    functional_scope     TEXT[]        NOT NULL DEFAULT '{}',
    acting_for_type      VARCHAR(16)   NOT NULL,
    acting_for_id        VARCHAR(160),
    tenant_context       VARCHAR(200),
    protocol_version     VARCHAR(16)   NOT NULL,
    channel              VARCHAR(32)   NOT NULL,
    resume_supported     BOOLEAN       NOT NULL DEFAULT FALSE,
    -- the credential the envelope was verified against
    subject              VARCHAR(160)  NOT NULL,
    function_code        VARCHAR(64)   NOT NULL,
    clearance            VARCHAR(32)   NOT NULL,
    scopes               TEXT[]        NOT NULL,
    -- the relationship
    state                VARCHAR(32)   NOT NULL,
    purpose              TEXT,
    context              JSONB         NOT NULL DEFAULT '{}'::jsonb,
    resume_token_hash    VARCHAR(64),
    last_ack_sequence    BIGINT        NOT NULL DEFAULT 0,
    next_sequence        BIGINT        NOT NULL DEFAULT 1,
    opened_at            TIMESTAMPTZ   NOT NULL,
    last_activity_at     TIMESTAMPTZ   NOT NULL,
    suspended_at         TIMESTAMPTZ,
    closed_at            TIMESTAMPTZ,
    close_reason         TEXT,
    sealed_artifact_id   UUID          REFERENCES source_artifact (id),
    CONSTRAINT ux_agent_session_public_id UNIQUE (public_id)
);

CREATE INDEX ix_agent_session_agent ON agent_session (agent_id, opened_at DESC);
CREATE INDEX ix_agent_session_state ON agent_session (state, last_activity_at DESC);

-- A material turn the agent made available (§5.4). Human turns become the
-- sealed statements; agent turns are kept in the transcript, marked, and are
-- never citable evidence (ADR-036). turn_ref is the agent's own id for the
-- turn, so a retried sync is idempotent (§15).
CREATE TABLE agent_session_turn (
    id                    UUID          PRIMARY KEY,
    session_id            UUID          NOT NULL REFERENCES agent_session (id),
    sequence              INTEGER       NOT NULL,
    turn_ref              VARCHAR(160)  NOT NULL,
    role                  VARCHAR(16)   NOT NULL,
    speaker_function      VARCHAR(64),
    speaker_principal_ref VARCHAR(200),
    text                  TEXT          NOT NULL,
    spoken_at             TIMESTAMPTZ   NOT NULL,
    recorded_at           TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_agent_session_turn_seq UNIQUE (session_id, sequence),
    CONSTRAINT ux_agent_session_turn_ref UNIQUE (session_id, turn_ref)
);

-- What EdrakQi said into the session, in order (§12, §13). Written before
-- it is sent; replayed on resume from the last acknowledged sequence.
CREATE TABLE agent_session_event (
    id                UUID          PRIMARY KEY,
    session_id        UUID          NOT NULL REFERENCES agent_session (id),
    sequence          BIGINT        NOT NULL,
    event_type        VARCHAR(32)   NOT NULL,
    correlation_id    VARCHAR(160),
    payload           JSONB         NOT NULL DEFAULT '{}'::jsonb,
    governance_state  VARCHAR(32),
    provenance_refs   TEXT[]        NOT NULL DEFAULT '{}',
    requires_ack      BOOLEAN       NOT NULL DEFAULT FALSE,
    created_at        TIMESTAMPTZ   NOT NULL,
    acknowledged_at   TIMESTAMPTZ,
    CONSTRAINT ux_agent_session_event_seq UNIQUE (session_id, sequence)
);
