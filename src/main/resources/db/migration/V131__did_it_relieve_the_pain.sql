-- ADR-089: did the live build relieve the pain? Per pain the experience was
-- built to remove, an outcome: RELIEVED, PARTLY or NOT_RELIEVED, with the
-- people's own words and who said them (their function, never a person key).
-- An agent proposes it from its own sessions (edrak.propose_build_outcome); a
-- person with authority over the experience's areas confirms or rejects it.
--
-- Read on the pain (GET /api/v1/pains/{ref}/relief): the confirmed outcomes
-- are the pain's record of what relieved it. No ontology relation type is
-- added: defining one is the wildcard authority's act (ADR-046), and this row
-- already names the pain, the build and the experience version.
--
-- A confirmed outcome is queued for Helix as EXPERIENCE_OUTCOME through the
-- existing feedback queue: the experience, the pain's statement and the
-- relief, never the people's words or who said or confirmed them.

CREATE SEQUENCE build_outcome_public_id_seq START 1;

CREATE TABLE build_outcome (
    id                   UUID         PRIMARY KEY,
    public_id            VARCHAR(32)  NOT NULL,
    build_request        VARCHAR(32)  NOT NULL REFERENCES build_request (public_id),
    experience_public_id VARCHAR(32)  NOT NULL,
    experience_version   BIGINT       NOT NULL,
    pain_id              UUID         NOT NULL REFERENCES pain (id),
    pain_public_id       VARCHAR(32)  NOT NULL,
    relief               VARCHAR(16)  NOT NULL,
    -- [{"session": "SES-…", "turnRef": "…", "text": "…"}]: verbatim, from a person's turn.
    quotes               JSONB        NOT NULL,
    -- Who said it, as the agent names their part (e.g. "the merchant"): a function, never an identity.
    said_by              VARCHAR(160) NOT NULL,
    state                VARCHAR(16)  NOT NULL,
    proposed_by          VARCHAR(255) NOT NULL,
    proposed_at          TIMESTAMPTZ  NOT NULL,
    decided_by           VARCHAR(255),
    decided_at           TIMESTAMPTZ,
    decision_reason      TEXT,
    CONSTRAINT ux_build_outcome_public_id UNIQUE (public_id),
    CONSTRAINT ck_build_outcome_public_id CHECK (public_id ~ '^BOC-[0-9]{8}$'),
    CONSTRAINT ck_build_outcome_pain_ref CHECK (pain_public_id ~ '^PAIN-[0-9]{8}$'),
    CONSTRAINT ck_build_outcome_relief CHECK (relief IN ('RELIEVED', 'PARTLY', 'NOT_RELIEVED')),
    CONSTRAINT ck_build_outcome_state CHECK (state IN ('PROPOSED', 'CONFIRMED', 'REJECTED')),
    CONSTRAINT ck_build_outcome_quotes CHECK (jsonb_typeof(quotes) = 'array' AND jsonb_array_length(quotes) > 0),
    CONSTRAINT ck_build_outcome_decided CHECK ((state = 'PROPOSED') = (decided_at IS NULL))
);

-- One waiting outcome per build and pain: a person decides it before the next is proposed.
CREATE UNIQUE INDEX ux_build_outcome_waiting ON build_outcome (build_request, pain_public_id) WHERE state = 'PROPOSED';
CREATE INDEX ix_build_outcome_pain ON build_outcome (pain_public_id, state);
CREATE INDEX ix_build_outcome_build ON build_outcome (build_request);

-- The sixth kind of Helix feedback.
ALTER TABLE helix_feedback DROP CONSTRAINT ck_helix_feedback_kind;
ALTER TABLE helix_feedback ADD CONSTRAINT ck_helix_feedback_kind CHECK (
    kind IN ('CONFIRMED_PAIN', 'CONFIRMED_EXPERIENCE', 'CONFIRMED_TRANSACTION_PATTERN', 'SUGGESTION_OUTCOME',
             'HELIX_PROPOSALS_DECIDED', 'EXPERIENCE_OUTCOME'));
ALTER TABLE helix_feedback DROP CONSTRAINT ck_helix_feedback_subject;
ALTER TABLE helix_feedback ADD CONSTRAINT ck_helix_feedback_subject CHECK (
    (kind = 'CONFIRMED_PAIN' AND subject_ref ~ '^PAIN-[0-9]{8}$' AND subject_version IS NOT NULL)
    OR (kind = 'CONFIRMED_EXPERIENCE' AND subject_ref ~ '^EXP-[0-9]{8}$' AND subject_version IS NOT NULL)
    OR (kind = 'CONFIRMED_TRANSACTION_PATTERN' AND subject_ref ~ '^TXP-[0-9]{8}$' AND subject_version IS NOT NULL)
    OR (kind = 'SUGGESTION_OUTCOME' AND subject_ref ~ '^SUG-[0-9]{8}$')
    OR (kind = 'HELIX_PROPOSALS_DECIDED' AND subject_ref ~ '^ENR-[0-9]{8}$')
    OR (kind = 'EXPERIENCE_OUTCOME' AND subject_ref ~ '^BOC-[0-9]{8}$'));

-- A confirmed outcome is queued once.
CREATE UNIQUE INDEX ux_helix_feedback_experience_outcome ON helix_feedback (subject_ref)
    WHERE kind = 'EXPERIENCE_OUTCOME';
