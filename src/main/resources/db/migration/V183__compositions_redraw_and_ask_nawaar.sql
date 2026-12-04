-- Edrak V183: ADR-107 stages 2 and 3.
--
-- Stage 2 (D): when a capability is confirmed or retired, EdrakQi re-composes every design whose journey names it.
-- Each change is re-drawn once (capability_redraw), so a change that alters nothing is not retried forever.
--
-- Stage 3 (B): a facet composition left open becomes a kernel request (KRQ-) to Nawaar. It is delivered into a
-- Nawaar session as KERNEL_REQUEST and answered through propose_knowledge, propose_persona or
-- propose_transaction_pattern with answersRequest and the person's words as evidence (ADR-106's shape). The answer
-- re-runs composition.

ALTER TABLE experience_composition DROP CONSTRAINT ck_experience_composition_occasion;
ALTER TABLE experience_composition ADD CONSTRAINT ck_experience_composition_occasion CHECK (
    occasion IN ('SWEEP', 'BACKLOG', 'ON_DEMAND', 'REDRAW', 'ANSWER'));

CREATE TABLE capability_redraw (
    capability_id   UUID          NOT NULL,
    capability_ref  VARCHAR(160)  NOT NULL,
    changed_at      TIMESTAMPTZ   NOT NULL,
    standing        VARCHAR(32)   NOT NULL,
    redrawn_at      TIMESTAMPTZ   NOT NULL,
    compositions    INTEGER       NOT NULL,
    recomposed      INTEGER       NOT NULL,
    CONSTRAINT pk_capability_redraw PRIMARY KEY (capability_id, changed_at)
);

COMMENT ON TABLE capability_redraw IS
    'ADR-107 D: a capability''s confirmation or retirement, and the designs re-composed for it.';

CREATE SEQUENCE kernel_request_seq START 1;

CREATE TABLE kernel_request (
    id                  UUID          PRIMARY KEY,
    public_id           VARCHAR(32)   NOT NULL UNIQUE,
    -- What the request is about: the agent's draft the design is composed from, else the core pain.
    subject_ref         VARCHAR(32)   NOT NULL,
    composition_ref     VARCHAR(32)   NOT NULL,
    core_pain_ref       VARCHAR(32)   NOT NULL,
    area_code           VARCHAR(64)   NOT NULL,
    facet               VARCHAR(32)   NOT NULL,
    needed              VARCHAR(32)   NOT NULL,
    question            TEXT          NOT NULL,
    held                JSONB         NOT NULL,
    classification      VARCHAR(32)   NOT NULL,
    state               VARCHAR(16)   NOT NULL,
    requested_at        TIMESTAMPTZ   NOT NULL,
    agent_id            VARCHAR(160),
    session_public_id   VARCHAR(32),
    delivered_at        TIMESTAMPTZ,
    lapses_at           TIMESTAMPTZ,
    answered_at         TIMESTAMPTZ,
    answered_ref        VARCHAR(160),
    answered_version    BIGINT,
    closed_at           TIMESTAMPTZ,
    CONSTRAINT ck_krq_public_id CHECK (public_id ~ '^KRQ-[0-9]{8}$'),
    CONSTRAINT ck_krq_needed CHECK (needed IN ('KNOWLEDGE', 'PERSONA', 'TRANSACTION_PATTERN', 'OUTCOME')),
    -- OPEN: waiting (undelivered while session_public_id is null). ANSWERED: an agent answered it. LAPSED: delivered
    -- and unanswered in time. SETTLED: the facet was filled another way before an answer came.
    CONSTRAINT ck_krq_state CHECK (state IN ('OPEN', 'ANSWERED', 'LAPSED', 'SETTLED')),
    CONSTRAINT ck_krq_delivered CHECK ((session_public_id IS NULL) = (delivered_at IS NULL)
        AND (delivered_at IS NULL) = (lapses_at IS NULL)),
    CONSTRAINT ck_krq_answered CHECK (state <> 'ANSWERED'
        OR (answered_at IS NOT NULL AND answered_ref IS NOT NULL AND delivered_at IS NOT NULL)),
    CONSTRAINT ck_krq_closed CHECK (state NOT IN ('LAPSED', 'SETTLED') OR closed_at IS NOT NULL),
    CONSTRAINT ck_krq_classification CHECK (classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED'))
);

-- One open request per facet per draft (or per core pain, when there is no draft).
CREATE UNIQUE INDEX ux_krq_open_facet ON kernel_request (subject_ref, facet) WHERE state = 'OPEN';
CREATE INDEX ix_krq_state_requested ON kernel_request (state, requested_at);
CREATE INDEX ix_krq_session_delivered ON kernel_request (session_public_id, delivered_at);
CREATE INDEX ix_krq_subject ON kernel_request (subject_ref, state);

COMMENT ON TABLE kernel_request IS
    'ADR-107 B: what composition left open, asked of Nawaar; answered through the propose tools.';

CREATE TABLE kernel_request_evidence (
    id            UUID          PRIMARY KEY,
    request_id    UUID          NOT NULL REFERENCES kernel_request (id),
    ordinal       INTEGER       NOT NULL,
    quote         TEXT          NOT NULL,
    turn_ref      VARCHAR(160)  NOT NULL,
    said_at       TIMESTAMPTZ,
    turn_sha256   VARCHAR(64)   NOT NULL,
    recorded_at   TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_kre_quote CHECK (length(btrim(quote)) > 0),
    CONSTRAINT ck_kre_sha CHECK (turn_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ux_kre_ordinal UNIQUE (request_id, ordinal)
);
