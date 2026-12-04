-- Edrak V158: the expert's answer revises, refines or reaffirms a pain, and the record says why (audit round two,
-- "the manufacturing chain", part B; ADR-100 part B).
--
-- Architecture asked for one live session proving the chain: expert hypothesis -> Helix challenges -> EdrakQi directs
-- the business agent to investigate -> the expert responds with evidence, resulting in a supported revision,
-- refinement or reaffirmation of the pain hypothesis -> ... Pains were versioned, but nothing linked an answer in a
-- session to a new wording, and an expert holding a hypothesis against a challenge left no trace at all.
--
--   * pain_version_cause: why a wording proposed by edrak.revise_pain exists. One row per such version, beside it
--     (pain_version itself is unchanged): REVISION (the hypothesis changed) or REFINEMENT (narrowed or sharpened, the
--     same claim), the version it revises, the session and the person's turn the words were found in, the move the
--     agent was answering (a DIR- directive, or <agendaVersion>/<KIND>[/<ref>] of an EDRAKQI_TURN), what caused it
--     (SUG-, CHA-, KN-, PCT-, any ^[A-Z]{2,4}-\d{8}$ kept as text, never a foreign key) and the expert's words.
--   * pain_reaffirmation (PRA-): the expert, faced with a challenge, holds the hypothesis. Evidence, never a change of
--     the pain. When it answers a standing contest (a PCT- among its causes) it is attached to that contest as the
--     expert's response evidence only when the session is attributed EXPERT (ADR-097); otherwise it is recorded and
--     not_attached_reason says why. Attaching never answers or decides the contest: that stays a person's act.
--
-- Numbered V158: V157 belongs to a parallel branch.

CREATE TABLE pain_version_cause (
    pain_version_id          UUID          PRIMARY KEY REFERENCES pain_version (id),
    pain_id                  UUID          NOT NULL REFERENCES pain (id),
    pain_public_id           VARCHAR(32)   NOT NULL,
    version                  BIGINT        NOT NULL,
    kind                     VARCHAR(16)   NOT NULL,
    revises_version          BIGINT        NOT NULL,
    session_public_id        VARCHAR(32)   NOT NULL,
    turn_sequence            INTEGER,
    turn_ref                 VARCHAR(160),
    answering                VARCHAR(240)  NOT NULL,
    answering_event_sequence BIGINT        NOT NULL,
    caused_by                JSONB         NOT NULL DEFAULT '[]'::jsonb,
    source_quotes            JSONB         NOT NULL,
    recorded_by              VARCHAR(160)  NOT NULL,
    recorded_at              TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_pain_version_cause_kind CHECK (kind IN ('REVISION', 'REFINEMENT')),
    CONSTRAINT ck_pain_version_cause_revises CHECK (revises_version >= 1 AND revises_version < version),
    CONSTRAINT ck_pain_version_cause_caused_by CHECK (jsonb_typeof(caused_by) = 'array'),
    CONSTRAINT ck_pain_version_cause_quotes CHECK (
        jsonb_typeof(source_quotes) = 'array' AND jsonb_array_length(source_quotes) > 0)
);

CREATE INDEX ix_pain_version_cause_pain ON pain_version_cause (pain_public_id, version);
CREATE INDEX ix_pain_version_cause_session ON pain_version_cause (session_public_id);

COMMENT ON TABLE pain_version_cause IS
    'ADR-100 B: why a pain wording edrak.revise_pain proposed exists: REVISION or REFINEMENT of revises_version, the '
    'session turn the expert said it in, the move answered and what caused it. pain_version is unchanged.';

CREATE SEQUENCE pain_reaffirmation_public_id_seq START 1;

CREATE TABLE pain_reaffirmation (
    id                       UUID          PRIMARY KEY,
    public_id                VARCHAR(32)   NOT NULL,
    pain_id                  UUID          NOT NULL REFERENCES pain (id),
    pain_public_id           VARCHAR(32)   NOT NULL,
    pain_version             BIGINT        NOT NULL,
    pain_version_id          UUID          NOT NULL REFERENCES pain_version (id),
    quotes                   JSONB         NOT NULL,
    evidence_refs            JSONB         NOT NULL DEFAULT '[]'::jsonb,
    session_public_id        VARCHAR(32)   NOT NULL,
    turn_sequence            INTEGER,
    turn_ref                 VARCHAR(160),
    answering                VARCHAR(240)  NOT NULL,
    answering_event_sequence BIGINT        NOT NULL,
    caused_by                JSONB         NOT NULL DEFAULT '[]'::jsonb,
    -- The standing contest it answers (a PCT- of this pain among its causes), whether or not it was attached.
    contest_public_id        VARCHAR(32),
    attached_to_contest      BOOLEAN       NOT NULL DEFAULT FALSE,
    not_attached_reason      TEXT,
    -- The session's attribution when it was recorded (ADR-097): TEST, EXPERT, UNATTRIBUTED; null for a session that
    -- is not a business agent's.
    attribution_status       VARCHAR(16),
    attributed_person_sub    VARCHAR(255),
    recorded_by              VARCHAR(160)  NOT NULL,
    recorded_at              TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_pain_reaffirmation_public_id UNIQUE (public_id),
    CONSTRAINT ck_pain_reaffirmation_public_id CHECK (public_id ~ '^PRA-[0-9]{8}$'),
    CONSTRAINT ck_pain_reaffirmation_quotes CHECK (jsonb_typeof(quotes) = 'array' AND jsonb_array_length(quotes) > 0),
    CONSTRAINT ck_pain_reaffirmation_evidence CHECK (jsonb_typeof(evidence_refs) = 'array'),
    CONSTRAINT ck_pain_reaffirmation_caused_by CHECK (jsonb_typeof(caused_by) = 'array'),
    CONSTRAINT ck_pain_reaffirmation_attached CHECK (
        (attached_to_contest AND contest_public_id IS NOT NULL AND not_attached_reason IS NULL
            AND attribution_status = 'EXPERT')
        OR (NOT attached_to_contest AND (contest_public_id IS NULL OR not_attached_reason IS NOT NULL)))
);

CREATE INDEX ix_pain_reaffirmation_pain ON pain_reaffirmation (pain_public_id, recorded_at);
CREATE INDEX ix_pain_reaffirmation_contest ON pain_reaffirmation (contest_public_id) WHERE contest_public_id IS NOT NULL;

COMMENT ON TABLE pain_reaffirmation IS
    'ADR-100 B: the expert held a pain hypothesis against a challenge, in their words, with what caused it. Evidence; '
    'never a change of the pain, and never an answer or decision of a contest.';
