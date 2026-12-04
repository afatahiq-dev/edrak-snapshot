-- The owner, 18 October 2026: "we might update Helix itself with knowledge
-- about certain pains and experiences to develop the knowledge there for
-- future calls and enrichment."
--
-- Helix offers no tool to take knowledge in yet, and sending anything out of
-- the boundary is the owner's decision (edrak.helix.feedback.send-enabled,
-- false by default). So this is a queue a person can read, hold, discard and
-- export, and nothing more:
--
--   * CONFIRMED_PAIN: a pain a person confirmed — its statement and area.
--   * CONFIRMED_EXPERIENCE: an experience a person confirmed — its name,
--     intent and outcomes.
--   * CONFIRMED_TRANSACTION_PATTERN: a transaction pattern a person confirmed
--     — its name, summary, money flow and settlement.
--   * SUGGESTION_OUTCOME: how people answered one of Helix's suggestions
--     (SUG-) — counts only, one QUEUED row per suggestion, refreshed.
--
-- Never in a payload: a person's quoted words, a person key, a session
-- reference, or anything above edrak.helix.feedback.ceiling (INTERNAL).
--
-- Public ids HFB-######## come from the sequence below, allocated by the
-- queue's own store (helixfeedback/HelixFeedbackStore), as NEG- is.

CREATE SEQUENCE helix_feedback_public_id_seq START 1;

CREATE TABLE helix_feedback (
    id              UUID          PRIMARY KEY,
    public_id       VARCHAR(32)   NOT NULL,
    kind            VARCHAR(32)   NOT NULL,
    -- PAIN-, EXP-, TXP- or SUG-: what the item is about.
    subject_ref     VARCHAR(32)   NOT NULL,
    -- The confirmed version, for a confirmation; null for an outcome.
    subject_version BIGINT,
    area_code       VARCHAR(64),
    classification  VARCHAR(32)   NOT NULL,
    -- What would be sent, exactly as it would be sent.
    payload         JSONB         NOT NULL,
    state           VARCHAR(16)   NOT NULL,
    queued_at       TIMESTAMPTZ   NOT NULL,
    updated_at      TIMESTAMPTZ   NOT NULL,
    -- The person who held, released or discarded it, and why.
    decided_by      VARCHAR(160),
    decided_at      TIMESTAMPTZ,
    decision_reason TEXT,
    sent_at         TIMESTAMPTZ,
    sent_via        VARCHAR(160),
    CONSTRAINT ux_helix_feedback_public_id UNIQUE (public_id),
    CONSTRAINT ck_helix_feedback_public_id CHECK (public_id ~ '^HFB-[0-9]{8}$'),
    CONSTRAINT ck_helix_feedback_kind CHECK (
        kind IN ('CONFIRMED_PAIN', 'CONFIRMED_EXPERIENCE', 'CONFIRMED_TRANSACTION_PATTERN', 'SUGGESTION_OUTCOME')),
    CONSTRAINT ck_helix_feedback_subject CHECK (
        (kind = 'CONFIRMED_PAIN' AND subject_ref ~ '^PAIN-[0-9]{8}$' AND subject_version IS NOT NULL)
        OR (kind = 'CONFIRMED_EXPERIENCE' AND subject_ref ~ '^EXP-[0-9]{8}$' AND subject_version IS NOT NULL)
        OR (kind = 'CONFIRMED_TRANSACTION_PATTERN' AND subject_ref ~ '^TXP-[0-9]{8}$' AND subject_version IS NOT NULL)
        OR (kind = 'SUGGESTION_OUTCOME' AND subject_ref ~ '^SUG-[0-9]{8}$')),
    CONSTRAINT ck_helix_feedback_classification CHECK (
        classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT ck_helix_feedback_state CHECK (state IN ('QUEUED', 'HELD', 'SENT', 'DISCARDED')),
    CONSTRAINT ck_helix_feedback_sent CHECK ((state = 'SENT') = (sent_at IS NOT NULL))
);

-- A confirmation is queued once, however often its event is heard.
CREATE UNIQUE INDEX ux_helix_feedback_confirmation ON helix_feedback (kind, subject_ref, subject_version)
    WHERE kind IN ('CONFIRMED_PAIN', 'CONFIRMED_EXPERIENCE', 'CONFIRMED_TRANSACTION_PATTERN');

-- One waiting row per suggestion: a new outcome refreshes its counts.
CREATE UNIQUE INDEX ux_helix_feedback_outcome_queued ON helix_feedback (subject_ref)
    WHERE kind = 'SUGGESTION_OUTCOME' AND state = 'QUEUED';

CREATE INDEX ix_helix_feedback_state ON helix_feedback (state, queued_at);
CREATE INDEX ix_helix_feedback_sent ON helix_feedback (sent_at) WHERE sent_at IS NOT NULL;
