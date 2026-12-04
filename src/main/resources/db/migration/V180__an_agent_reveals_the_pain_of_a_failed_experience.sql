-- Edrak V180: an agent reveals the pain of an experience that failed the customer (ADR-106 stage 2; owner,
-- 25 November 2026: "EdrakQi should delegate labeeb and nawaar to reveal pains in a broken experiences, not to get the
-- conversation and reveal it itself").
--
-- Labeeb reports a run that FAILED (or was ABANDONED) with edrak.record_episode. EdrakQi opens a pain revelation
-- request (PRR-) addressed to that agent. The agent answers with edrak.propose_pain, naming the request and carrying
-- the person's words as evidence, each quote with the agent's own turn reference and the sha256 of the whole turn in
-- its log. The pain is stored with origin AGENT_REPORT and the PRR- reference as its origin_ref.

CREATE SEQUENCE pain_revelation_request_seq START 1;

CREATE TABLE pain_revelation_request (
    id                  UUID          PRIMARY KEY,
    public_id           VARCHAR(32)   NOT NULL UNIQUE,
    episode_id          UUID          NOT NULL REFERENCES episode (id),
    experience_id       UUID          NOT NULL,
    experience_ref      VARCHAR(32)   NOT NULL,
    experience_version  BIGINT        NOT NULL,
    terminal_step       TEXT,
    -- Whom it failed: a governed persona code only, never anything that identifies the customer (owner, Q2).
    failed_for          VARCHAR(64),
    what_went_wrong     TEXT,
    agent_id            VARCHAR(160)  NOT NULL,
    agent_class         VARCHAR(32),
    session_public_id   VARCHAR(32),
    classification      VARCHAR(32)   NOT NULL,
    state               VARCHAR(16)   NOT NULL,
    requested_at        TIMESTAMPTZ   NOT NULL,
    lapses_at           TIMESTAMPTZ   NOT NULL,
    answered_at         TIMESTAMPTZ,
    answered_pain_ref   VARCHAR(32),
    answered_version    BIGINT,
    lapsed_at           TIMESTAMPTZ,
    CONSTRAINT ck_prr_public_id CHECK (public_id ~ '^PRR-[0-9]{8}$'),
    CONSTRAINT ck_prr_state CHECK (state IN ('OPEN', 'ANSWERED', 'LAPSED')),
    CONSTRAINT ck_prr_answered CHECK (state <> 'ANSWERED'
        OR (answered_at IS NOT NULL AND answered_pain_ref IS NOT NULL AND answered_version IS NOT NULL)),
    CONSTRAINT ck_prr_lapsed CHECK (state <> 'LAPSED' OR lapsed_at IS NOT NULL),
    CONSTRAINT ck_prr_classification CHECK (classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED'))
);

-- One request per failed run.
CREATE UNIQUE INDEX ux_prr_episode ON pain_revelation_request (episode_id);
CREATE INDEX ix_prr_state_requested ON pain_revelation_request (state, requested_at DESC);
CREATE INDEX ix_prr_agent_state ON pain_revelation_request (agent_id, state);
CREATE INDEX ix_prr_experience ON pain_revelation_request (experience_id);

COMMENT ON TABLE pain_revelation_request IS
    'ADR-106: EdrakQi asks the agent that reported a failed run to reveal the pain behind it.';

-- The evidence an answer carried: the person's words, as the agent holds them. EdrakQi cannot check them against a
-- transcript it no longer receives; the fingerprint lets an audit ask the agent for the turn and check it.
CREATE TABLE pain_revelation_evidence (
    id            UUID          PRIMARY KEY,
    request_id    UUID          NOT NULL REFERENCES pain_revelation_request (id),
    pain_ref      VARCHAR(32)   NOT NULL,
    pain_version  BIGINT        NOT NULL,
    ordinal       INTEGER       NOT NULL,
    quote         TEXT          NOT NULL,
    turn_ref      VARCHAR(160)  NOT NULL,
    said_at       TIMESTAMPTZ,
    turn_sha256   VARCHAR(64)   NOT NULL,
    recorded_at   TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_pre_quote CHECK (length(btrim(quote)) > 0),
    CONSTRAINT ck_pre_sha CHECK (turn_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ux_pre_ordinal UNIQUE (request_id, ordinal)
);

-- A pain an agent revealed when asked: origin AGENT_REPORT, its reference the request.
ALTER TABLE pain_version DROP CONSTRAINT ck_pain_origin;
ALTER TABLE pain_version ADD CONSTRAINT ck_pain_origin CHECK (
    origin IN ('CONVERSATION', 'AGENT_CONVERSATION', 'REVIEW', 'SEED', 'EXTERNAL_AGENT', 'AGENT_REPORT'));
ALTER TABLE pain_version ADD CONSTRAINT ck_pain_report_origin_ref CHECK (
    origin <> 'AGENT_REPORT' OR origin_ref ~ '^PRR-[0-9]{8}$');

ALTER TABLE pain_relationship DROP CONSTRAINT ck_pain_relationship_origin;
ALTER TABLE pain_relationship ADD CONSTRAINT ck_pain_relationship_origin CHECK (
    origin IN ('CONVERSATION', 'AGENT_CONVERSATION', 'REVIEW', 'SEED', 'AGENT_REPORT'));

-- The graph is told when a revealed pain is answered (PAIN -[:REVEALED_BY]-> EPISODE, PAIN -[:FELT_IN]-> EXPERIENCE).
ALTER TABLE outbox_event DROP CONSTRAINT ck_outbox_event_type;
ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_event_type CHECK (
    event_type IN (
        'SOURCE_REGISTERED', 'INGESTION_COMPLETED',
        'KNOWLEDGE_PROPOSED', 'KNOWLEDGE_CONFIRMED', 'KNOWLEDGE_SUPERSEDED',
        'KNOWLEDGE_REJECTED', 'KNOWLEDGE_ARCHIVED', 'KNOWLEDGE_WITHDRAWN',
        'CONVERSATION_SEALED',
        'STANDING_RULE_PROPOSED', 'STANDING_RULE_CONFIRMED',
        'STANDING_RULE_SUSPENDED', 'STANDING_RULE_RETIRED',
        'CAPABILITY_REGISTERED',
        'RELATIONSHIP_PROPOSED', 'RELATIONSHIP_CONFIRMED',
        'RELATIONSHIP_REJECTED', 'RELATIONSHIP_ARCHIVED',
        'EXPERIENCE_PROPOSED', 'EXPERIENCE_CONFIRMED', 'EXPERIENCE_SUPERSEDED',
        'EXPERIENCE_REJECTED', 'EXPERIENCE_ARCHIVED', 'EXPERIENCE_WITHDRAWN',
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
        'PAIN_PROPOSED', 'PAIN_CONFIRMED', 'PAIN_SUPERSEDED', 'PAIN_REJECTED',
        'PAIN_ARCHIVED', 'PAIN_MERGED', 'PAIN_WITHDRAWN',
        'PAIN_RELATIONSHIP_PROPOSED', 'PAIN_RELATIONSHIP_CONFIRMED',
        'PAIN_RELATIONSHIP_REJECTED', 'PAIN_RELATIONSHIP_ARCHIVED',
        'PAIN_REVEALED',
        'COMPONENT_PROPOSED', 'COMPONENT_CONFIRMED', 'COMPONENT_SUPERSEDED',
        'COMPONENT_REJECTED', 'COMPONENT_ARCHIVED',
        'COMPONENT_COMPOSITION_PROPOSED', 'COMPONENT_COMPOSITION_CONFIRMED',
        'COMPONENT_COMPOSITION_REJECTED', 'COMPONENT_COMPOSITION_ARCHIVED',
        'OPPORTUNITY_PROPOSED', 'OPPORTUNITY_CONFIRMED', 'OPPORTUNITY_REJECTED',
        'OPPORTUNITY_ARCHIVED', 'OPPORTUNITY_MOVED',
        'TRANSACTION_PATTERN_PROPOSED', 'TRANSACTION_PATTERN_CONFIRMED',
        'TRANSACTION_PATTERN_SUPERSEDED', 'TRANSACTION_PATTERN_REJECTED',
        'TRANSACTION_PATTERN_ARCHIVED', 'TRANSACTION_PATTERN_WITHDRAWN',
        'SERVICE_PROPOSED', 'SERVICE_CONFIRMED', 'SERVICE_SUPERSEDED',
        'SERVICE_REJECTED', 'SERVICE_ARCHIVED', 'SERVICE_WITHDRAWN',
        'SOLUTION_PROPOSED', 'SOLUTION_CONFIRMED', 'SOLUTION_SUPERSEDED',
        'SOLUTION_REJECTED', 'SOLUTION_ARCHIVED', 'SOLUTION_WITHDRAWN',
        'PROJECTION_REBUILD_REQUESTED'));
