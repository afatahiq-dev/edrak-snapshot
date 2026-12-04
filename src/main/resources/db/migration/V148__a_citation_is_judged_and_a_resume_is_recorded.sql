-- Edrak V148: a citation still unresolved after its conversation is over is
-- judged, with the reason, and every resume's cursor is recorded whole
-- (ADR-036 amendment 2; Architecture's implementation audit of 2 November
-- 2026, gate "complete provenance and replayability").
--
-- object_source_ref.judged_at: when the judging pass (CitationJudge) last set
-- unresolved_reason. unresolved_reason now holds a code the pass can actually
-- tell (QUOTE_NOT_IN_TRANSCRIPT, SESSION_NEVER_SEALED_AFTER_P7D, ...). On
-- production on 3 November no row had ever been judged: 3,239 quotes were
-- waiting for a seal, the oldest since 17 September, because a seal binds and
-- does not judge and nothing else ever looked again. A judgement is not final:
-- a later seal that holds the words still binds the quote and clears both
-- columns.
--
-- session_resume: one row per answered relationship resume, holding the
-- replay cursor and the context version the answer carried. The wire kept
-- them only inside the answer body, and 10,672 of production's 12,543 resume
-- answers were cut at the old 16,000-character cap, so the cursor of most
-- resumes could not be audited. Never a resume token: the token is a secret
-- and is checked against its hash; only what the answer said is kept.

ALTER TABLE object_source_ref ADD COLUMN judged_at TIMESTAMPTZ;

-- What the judging pass reads every run: quotes neither bound nor judged.
CREATE INDEX IF NOT EXISTS ix_object_source_ref_waiting ON object_source_ref (created_at)
    WHERE source_fragment_id IS NULL AND unresolved_reason IS NULL;

CREATE TABLE session_resume (
    id                        UUID         PRIMARY KEY,
    session_id                UUID         NOT NULL REFERENCES agent_session (id),
    session_public_id         VARCHAR(32)  NOT NULL,
    resumed_at                TIMESTAMPTZ  NOT NULL,
    agent_id                  VARCHAR(160),
    caller_subject            VARCHAR(160),
    reconnect                 BOOLEAN      NOT NULL,
    -- The cursor: what the agent claimed, and where the floor landed.
    presented_last_ack        BIGINT       NOT NULL,
    effective_last_ack        BIGINT       NOT NULL,
    missed_total              INTEGER      NOT NULL,
    missed_returned           INTEGER      NOT NULL,
    continue_after            BIGINT,
    superseded_skipped        INTEGER      NOT NULL,
    loop_broken_at            BIGINT,
    acknowledged_by_resume    INTEGER      NOT NULL,
    outstanding_total         INTEGER      NOT NULL,
    resync_boundary           BIGINT       NOT NULL,
    -- The context: what the agent said it held, what the answer carried.
    presented_context_version TEXT,
    context_version           TEXT,
    context_changed           BOOLEAN      NOT NULL,
    correlation_id            VARCHAR(64)
);
CREATE INDEX ix_session_resume_session ON session_resume (session_id, resumed_at);
