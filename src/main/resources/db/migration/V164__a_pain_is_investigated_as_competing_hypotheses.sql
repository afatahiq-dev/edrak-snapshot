-- Edrak V164: a pain is investigated as a set of competing hypotheses (ADR-102 part C).
--
-- Architecture, round two: "EdrakQi must demonstrate adaptive cognition, not just causal traceability." For each pain
-- under investigation EdrakQi weighs the expert's pain version (and any revision proposed) against each Helix
-- alternative and challenge checked against memory, from the evidence stances of V163: only validated stances move a
-- hypothesis's standing; advisory ones only raise what to ask. Each re-weighing that changes what the set rests on is
-- kept here as an append-only snapshot (HYP-), caused by what changed it; the INVESTIGATE move names the snapshot it
-- was chosen from.
--
--   hypotheses  each hypothesis: ref, kind, state, answer, standing and its parts (support, against, contested,
--               missing, advisory), the evidence refs it rests on. References and codes only, never anyone's words.
--   questions   the open questions scored at the pain's level (focus, discrimination, relevance, score).
--   basis       what the set rests on, ref -> state: compared with the previous snapshot to say what changed it.
--   caused_by   the refs whose basis entry is new or changed (SUG-, CHA-, EVS-, PAIN-…@n, PRA-).
--   ceiling     the clearance it was weighed within: its classification; a reader sees it only within theirs.
--
-- Nothing is updated or deleted.

CREATE SEQUENCE pain_hypothesis_set_public_id_seq START 1;

CREATE TABLE pain_hypothesis_set (
    id                 UUID          PRIMARY KEY,
    public_id          VARCHAR(32)   NOT NULL,
    pain_ref           VARCHAR(32)   NOT NULL,
    pain_version       BIGINT        NOT NULL,
    area_code          VARCHAR(64)   NOT NULL,
    session_public_id  VARCHAR(32),
    ceiling            VARCHAR(16)   NOT NULL,
    understanding      VARCHAR(16)   NOT NULL,
    established_ref    VARCHAR(48),
    leading_refs       JSONB         NOT NULL DEFAULT '[]'::jsonb,
    margin             INTEGER       NOT NULL DEFAULT 0,
    hypotheses         JSONB         NOT NULL,
    questions          JSONB         NOT NULL DEFAULT '[]'::jsonb,
    basis              JSONB         NOT NULL,
    caused_by          JSONB         NOT NULL DEFAULT '[]'::jsonb,
    previous_ref       VARCHAR(32),
    fingerprint        VARCHAR(64)   NOT NULL,
    weighed_by         VARCHAR(160)  NOT NULL,
    created_at         TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_pain_hypothesis_set_public_id UNIQUE (public_id),
    CONSTRAINT ck_pain_hypothesis_set_public_id CHECK (public_id ~ '^HYP-[0-9]{8}$'),
    CONSTRAINT ck_pain_hypothesis_set_pain CHECK (pain_ref ~ '^PAIN-[0-9]{8}$' AND pain_version >= 1),
    CONSTRAINT ck_pain_hypothesis_set_ceiling CHECK (
        ceiling IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT ck_pain_hypothesis_set_understanding CHECK (
        understanding IN ('UNDECIDED', 'LEANING', 'ESTABLISHED')),
    CONSTRAINT ck_pain_hypothesis_set_established CHECK (
        (understanding = 'ESTABLISHED') = (established_ref IS NOT NULL)),
    CONSTRAINT ck_pain_hypothesis_set_hypotheses CHECK (jsonb_typeof(hypotheses) = 'array'),
    CONSTRAINT ck_pain_hypothesis_set_questions CHECK (jsonb_typeof(questions) = 'array'),
    CONSTRAINT ck_pain_hypothesis_set_leading CHECK (jsonb_typeof(leading_refs) = 'array'),
    CONSTRAINT ck_pain_hypothesis_set_basis CHECK (jsonb_typeof(basis) = 'object'),
    CONSTRAINT ck_pain_hypothesis_set_caused_by CHECK (jsonb_typeof(caused_by) = 'array'),
    CONSTRAINT ck_pain_hypothesis_set_previous CHECK (previous_ref IS NULL OR previous_ref ~ '^HYP-[0-9]{8}$')
);

CREATE INDEX ix_pain_hypothesis_set_pain ON pain_hypothesis_set (pain_ref, ceiling, created_at);
-- One successor per snapshot of a pain at a ceiling: two syncs re-weighing at once do not fork the history.
CREATE UNIQUE INDEX ux_pain_hypothesis_set_successor ON pain_hypothesis_set (pain_ref, ceiling, previous_ref)
    WHERE previous_ref IS NOT NULL;
CREATE UNIQUE INDEX ux_pain_hypothesis_set_first ON pain_hypothesis_set (pain_ref, ceiling)
    WHERE previous_ref IS NULL;

COMMENT ON TABLE pain_hypothesis_set IS
    'ADR-102 C: a pain''s competing hypotheses as weighed from validated evidence stances, one append-only snapshot '
    '(HYP-) per change of what the set rests on, caused by what changed it. Refs and codes only.';
