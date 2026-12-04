-- Edrak V166: an answer is linked to its question (ADR-103 part A; independent audit of experience manufacturing,
-- 5 November 2026, defects A-11, B-8, B-11, B-12; goal §5.5).
--
-- The expert's answer to an INVESTIGATE move could only revise, refine or reaffirm the pain. "Partly; it also depends
-- on the season", "there is a step you have not asked about", "I would need to check the logs" had no record and no link
-- to the move, so the uncertainty was lost and the move retired on MAX_SHOWS.
--
--   * move_answer (ANS-): one answer to one move EdrakQi directed, as the agent records it with edrak.record_answer:
--     REVISES / REFINES / REAFFIRMS (routed to edrak.revise_pain / edrak.reaffirm_pain; result_ref names the version
--     or PRA- it made), NEW_UNCERTAINTY, NEW_FACET or NEEDS_MORE_INVESTIGATION. Linked to the move (the agenda event,
--     the suggestion SUG- and the discriminating question's key when the move was steered) and to the pain version it
--     answers about. NEW_UNCERTAINTY and NEW_FACET are PROPOSED: they await a person and are never a stance. The
--     expert's words are kept as quotes, each found in a person's turn synced after the move. Idempotent per session
--     on the agent's request_id (same content: the stored answer; different content: refused).
--   * pain_reaffirmation.request_id / request_hash: edrak.reaffirm_pain made idempotent the same way (audit B-12).
--   * pain_contest.state SUPERSEDED: a standing contest of a version a person has since superseded is closed, not
--     decided (audit B-11). The system closes it; nothing else changes on the contest.
--
-- Reserved V166 for work package A (DECISIONS D6); renumbered at integration if needed.

CREATE SEQUENCE move_answer_public_id_seq START 1;

CREATE TABLE move_answer (
    id                       UUID          PRIMARY KEY,
    public_id                VARCHAR(32)   NOT NULL,
    session_id               UUID          NOT NULL REFERENCES agent_session (id),
    session_public_id        VARCHAR(32)   NOT NULL,
    pain_id                  UUID          NOT NULL REFERENCES pain (id),
    pain_public_id           VARCHAR(32)   NOT NULL,
    pain_version             BIGINT        NOT NULL,
    kind                     VARCHAR(32)   NOT NULL,
    -- PROPOSED: awaiting a person (NEW_UNCERTAINTY, NEW_FACET); RECORDED: routed to the pain's own record, or
    -- recorded as "not yet answered" (NEEDS_MORE_INVESTIGATION).
    state                    VARCHAR(16)   NOT NULL,
    answering                VARCHAR(240)  NOT NULL,
    answering_event_sequence BIGINT        NOT NULL,
    move_kind                VARCHAR(40)   NOT NULL,
    suggestion_ref           VARCHAR(32),
    question_key             VARCHAR(400),
    -- The focus the move carried (facet code, record ref, EVS- ref, focus kind), as the move named it.
    focus                    JSONB         NOT NULL DEFAULT '{}'::jsonb,
    quotes                   JSONB         NOT NULL,
    -- What the agent says the expert raised (a new facet's name, what the uncertainty is about): the agent's words,
    -- labelled as such; never the expert's quote.
    note                     TEXT,
    caused_by                JSONB         NOT NULL DEFAULT '[]'::jsonb,
    result_ref               VARCHAR(64),
    turn_sequence            INTEGER,
    turn_ref                 VARCHAR(160),
    request_id               VARCHAR(128),
    request_hash             VARCHAR(64),
    recorded_by              VARCHAR(160)  NOT NULL,
    recorded_at              TIMESTAMPTZ   NOT NULL,
    correlation_id           VARCHAR(128),
    CONSTRAINT ux_move_answer_public_id UNIQUE (public_id),
    CONSTRAINT ck_move_answer_public_id CHECK (public_id ~ '^ANS-[0-9]{8}$'),
    CONSTRAINT ck_move_answer_kind CHECK (kind IN ('REVISES', 'REFINES', 'REAFFIRMS', 'NEW_UNCERTAINTY', 'NEW_FACET',
                                                   'NEEDS_MORE_INVESTIGATION')),
    CONSTRAINT ck_move_answer_state CHECK (state IN ('PROPOSED', 'RECORDED')),
    CONSTRAINT ck_move_answer_awaits CHECK (
        (kind IN ('NEW_UNCERTAINTY', 'NEW_FACET')) = (state = 'PROPOSED')),
    CONSTRAINT ck_move_answer_routed CHECK (
        (kind IN ('REVISES', 'REFINES', 'REAFFIRMS')) = (result_ref IS NOT NULL)),
    CONSTRAINT ck_move_answer_quotes CHECK (jsonb_typeof(quotes) = 'array' AND jsonb_array_length(quotes) > 0),
    CONSTRAINT ck_move_answer_caused_by CHECK (jsonb_typeof(caused_by) = 'array'),
    CONSTRAINT ck_move_answer_focus CHECK (jsonb_typeof(focus) = 'object'),
    CONSTRAINT ck_move_answer_request CHECK ((request_id IS NULL) = (request_hash IS NULL))
);

CREATE UNIQUE INDEX ux_move_answer_request ON move_answer (session_public_id, request_id)
    WHERE request_id IS NOT NULL;
CREATE INDEX ix_move_answer_pain ON move_answer (pain_public_id, recorded_at);
CREATE INDEX ix_move_answer_session ON move_answer (session_public_id, answering_event_sequence);
CREATE INDEX ix_move_answer_suggestion ON move_answer (suggestion_ref) WHERE suggestion_ref IS NOT NULL;

COMMENT ON TABLE move_answer IS
    'ADR-103 A: the expert''s answer to one move EdrakQi directed, linked to the move (agenda event, SUG-, question '
    'key) and the pain version: routed (REVISES/REFINES/REAFFIRMS), PROPOSED for a person (NEW_UNCERTAINTY, '
    'NEW_FACET) or not yet answered (NEEDS_MORE_INVESTIGATION). Never a stance, never a confirmation.';

ALTER TABLE pain_reaffirmation
    ADD COLUMN request_id   VARCHAR(128),
    ADD COLUMN request_hash VARCHAR(64),
    ADD CONSTRAINT ck_pain_reaffirmation_request CHECK ((request_id IS NULL) = (request_hash IS NULL));
CREATE UNIQUE INDEX ux_pain_reaffirmation_request ON pain_reaffirmation (session_public_id, request_id)
    WHERE request_id IS NOT NULL;

ALTER TABLE pain_contest DROP CONSTRAINT ck_pain_contest_state;
ALTER TABLE pain_contest ADD CONSTRAINT ck_pain_contest_state
    CHECK (state IN ('OPEN', 'RESPONDED', 'UPHELD', 'OVERTURNED', 'WITHDRAWN', 'SUPERSEDED'));
