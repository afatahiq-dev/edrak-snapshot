-- Edrak V152: the loop ends on a recorded outcome, not by rotation (Architecture's implementation audit,
-- 2 November 2026, workstream E, backlog item 6 part B).
--
-- "In SES-00001231 HELIX_SUGGESTS rotated through SUG-00001674 to SUG-00001679 for about an hour (10:26–11:25) with
-- no person-side outcome recorded. That points to rotation rather than a real end." A rotating, advisory move
-- EdrakQi directs (HELIX_SUGGESTS per SUG- and per ENR-, PROPOSE_EXPERIENCE, RECOGNISE_SIMILAR_PAIN, LANDSCAPE,
-- FILL_FACET, RESOLVE_CONTRADICTION) now retires for the rest of the conversation once it was in N delivered
-- EDRAKQI_TURN agendas, or as soon as its outcome is on the record — and the stop is recorded here, once per move
-- per conversation (MOVE_RETIRED; also in the audit trail). Internal: never an agent_session_event, so it is never
-- pushed to, or read back by, the agent.
--
--   move_key       the move's identity in the conversation: <KIND>|<primary object>[#<facet>], or
--                  HELIX_SUGGESTS|ENR-… for all the suggestions of one enrichment request together
--   reason         MAX_SHOWS, OUTCOME_<x> (AFFIRMED, DECLINED, NOT_HEARD, PROPOSED, COVERED, RESOLVED), SUPERSEDED
--                  (a suggestion whose ENR- retired) or ALL_RETIRED (an ENR- whose suggestions all did)
--   shows          in how many delivered agendas it stood
--   outcome_ref    what records the outcome: the PAIN-/EXP- an affirmation proposed, the turn a suggestion was put to
--                  the person in, the experience proposed; null for MAX_SHOWS
--   agenda_version the EDRAKQI_TURN sequence of the last agenda when it retired: it is absent from the next one

CREATE TABLE move_retirement (
    id                 UUID          PRIMARY KEY,
    session_id         UUID          NOT NULL,
    session_public_id  VARCHAR(32)   NOT NULL,
    move_key           VARCHAR(240)  NOT NULL,
    kind               VARCHAR(40)   NOT NULL,
    refs               JSONB         NOT NULL DEFAULT '[]'::jsonb,
    reason             VARCHAR(40)   NOT NULL,
    shows              INTEGER       NOT NULL,
    outcome_ref        VARCHAR(64),
    agenda_version     BIGINT        NOT NULL,
    retired_at         TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_move_retirement_once UNIQUE (session_public_id, move_key),
    CONSTRAINT ck_move_retirement_refs CHECK (jsonb_typeof(refs) = 'array'),
    CONSTRAINT ck_move_retirement_shows CHECK (shows >= 0),
    CONSTRAINT ck_move_retirement_reason CHECK (
        reason IN ('MAX_SHOWS', 'SUPERSEDED', 'ALL_RETIRED') OR reason ~ '^OUTCOME_[A-Z_]+$')
);

CREATE INDEX ix_move_retirement_agenda ON move_retirement (session_public_id, agenda_version);

COMMENT ON TABLE move_retirement IS
    'Audit item 6B: a move EdrakQi directed that retired from a conversation, and why; once per move. Internal: '
    'never pushed to the agent.';
