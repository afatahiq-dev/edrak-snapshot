-- Edrak V125: an agent withdraws what the person took back (ADR-081, accepted
-- by the owner on 24 October 2026).
--
-- In Nawaar's interviews of 21-22 October the record kept saying what the
-- person had corrected ("about 400 shops" became 300), withdrawn or disowned,
-- and a correction could not even be proposed while one wording waited
-- ("one pending wording per service"). Now the agent whose credential proposed
-- a version may withdraw it, from the session it was proposed in, on the
-- person's verbatim words synced after it; or propose the corrected wording
-- with supersedes, which withdraws the pending one in the same transaction.
--
--   1. WITHDRAWN, a terminal state beside REJECTED, on the versions of
--      services, transaction patterns, solutions, pains, experiences and
--      knowledge. Not a judgement: nobody decided it, the person took it back.
--   2. WITHDRAW, the validation record's decision for it.
--   3. <KIND>_WITHDRAWN on the outbox for each of the six.
--   4. proposal_withdrawal: one row per withdrawal or supersession, keeping
--      who withdrew it, in which session, why, and the person's words.
--   5. proposal_withdrawal_ask: the fourth withdrawal of one object in one
--      session is refused (ASK_A_PERSON) and the object waits on What needs
--      you with the session's quotes, because a point that keeps changing needs
--      a person, not another wording.
--
-- Numbered V125: V124 is the highest applied on production.

ALTER TABLE business_service_version DROP CONSTRAINT ck_business_service_state;
ALTER TABLE business_service_version ADD CONSTRAINT ck_business_service_state CHECK (
    state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED', 'WITHDRAWN'));

ALTER TABLE transaction_pattern_version DROP CONSTRAINT ck_transaction_pattern_state;
ALTER TABLE transaction_pattern_version ADD CONSTRAINT ck_transaction_pattern_state CHECK (
    state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED', 'WITHDRAWN'));

ALTER TABLE solution_version DROP CONSTRAINT ck_solution_state;
ALTER TABLE solution_version ADD CONSTRAINT ck_solution_state CHECK (
    state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED', 'WITHDRAWN'));

ALTER TABLE pain_version DROP CONSTRAINT ck_pain_state;
ALTER TABLE pain_version ADD CONSTRAINT ck_pain_state CHECK (
    state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED', 'WITHDRAWN'));

ALTER TABLE experience_version DROP CONSTRAINT ck_experience_state;
ALTER TABLE experience_version ADD CONSTRAINT ck_experience_state CHECK (
    state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED', 'WITHDRAWN'));

ALTER TABLE knowledge_version DROP CONSTRAINT ck_knowledge_version_state;
ALTER TABLE knowledge_version ADD CONSTRAINT ck_knowledge_version_state CHECK (
    state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED', 'WITHDRAWN'));

ALTER TABLE validation_record DROP CONSTRAINT ck_validation_decision;
ALTER TABLE validation_record ADD CONSTRAINT ck_validation_decision CHECK (
    decision IN ('APPROVE', 'REJECT', 'SUPERSEDE', 'ARCHIVE', 'WITHDRAW'));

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

-- ---------------------------------------------------------------------------
-- proposal_withdrawal: what the person took back, and who withdrew it.
-- The version itself stays, WITHDRAWN; this row keeps the why.
-- ---------------------------------------------------------------------------
CREATE TABLE proposal_withdrawal (
    id                    UUID          PRIMARY KEY,
    -- SERVICE | TRANSACTION_PATTERN | SOLUTION | PAIN | EXPERIENCE | KNOWLEDGE (19 characters at most)
    kind                  VARCHAR(32)   NOT NULL,
    -- SVC-, TXP-, SOL-, PAIN-, EXP-, KN-
    ref                   VARCHAR(32)   NOT NULL,
    version               BIGINT,
    -- The session it was proposed in, and withdrawn from: always the same one.
    session_public_id     VARCHAR(32)   NOT NULL,
    agent_id              VARCHAR(200)  NOT NULL,
    reason                TEXT          NOT NULL,
    -- [{"turnRef": "SES-...#t7", "text": "not 400, about 300"}]: the person's
    -- HUMAN turns of that session, verbatim, synced after the proposal.
    quotes                JSONB         NOT NULL,
    -- The version that replaced it, when it was a supersession.
    superseded_by_version BIGINT,
    created_at            TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_proposal_withdrawal_kind CHECK (kind IN ('SERVICE', 'TRANSACTION_PATTERN', 'SOLUTION', 'PAIN',
                                                           'EXPERIENCE', 'KNOWLEDGE')),
    CONSTRAINT ck_proposal_withdrawal_reason CHECK (length(btrim(reason)) > 0),
    CONSTRAINT ck_proposal_withdrawal_quotes CHECK (jsonb_typeof(quotes) = 'array' AND jsonb_array_length(quotes) >= 1),
    CONSTRAINT ux_proposal_withdrawal_version UNIQUE (kind, ref, version)
);

CREATE INDEX ix_proposal_withdrawal_session ON proposal_withdrawal (session_public_id);
CREATE INDEX ix_proposal_withdrawal_object ON proposal_withdrawal (kind, ref);

COMMENT ON TABLE proposal_withdrawal IS
    'ADR-081: a pending proposal its own agent withdrew, from the session it was proposed in, on the person''s '
    'verbatim words. The version stays on the record as WITHDRAWN; this row says why.';

-- ---------------------------------------------------------------------------
-- proposal_withdrawal_ask: an object whose wording kept changing in one
-- session, waiting for a person. One per object and session; listed on What
-- needs you while the version it names is still PROPOSED.
-- ---------------------------------------------------------------------------
CREATE TABLE proposal_withdrawal_ask (
    id                UUID          PRIMARY KEY,
    kind              VARCHAR(32)   NOT NULL,
    ref               VARCHAR(32)   NOT NULL,
    version           BIGINT        NOT NULL,
    session_public_id VARCHAR(32)   NOT NULL,
    agent_id          VARCHAR(200)  NOT NULL,
    title             TEXT          NOT NULL,
    domain_codes      TEXT[]        NOT NULL DEFAULT '{}',
    classification    VARCHAR(32)   NOT NULL,
    -- Every quote of the session the object was withdrawn on, and the refused one's.
    quotes            JSONB         NOT NULL,
    asked_at          TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_proposal_withdrawal_ask_kind CHECK (kind IN ('SERVICE', 'TRANSACTION_PATTERN', 'SOLUTION', 'PAIN',
                                                               'EXPERIENCE', 'KNOWLEDGE')),
    CONSTRAINT ux_proposal_withdrawal_ask UNIQUE (kind, ref, session_public_id)
);
