-- Edrak V157: EdrakQi checks Helix's challenge against its memory before it is put to the expert (ADR-100 part A).
--
-- Audit round two, the manufacturing chain, step 3: an alternative, a challenge or an experiment Helix offered on a
-- weighed pain (helix_suggestion of kind ALTERNATIVE, CHALLENGE or EXPERIMENT, V154) was filed and never compared with
-- what ISC holds. From here each one gets one assessment (CHA-) before any move is built on it:
--
--   * recall (RecallEngine, read-only, unchanged) is run over the suggestion's words in the pain's area, as a system
--     caller cleared to the pain's own classification; its query id is kept (recall_query_id: the audit row's
--     object id, KNOWLEDGE_RECALLED on RECALL_QUERY);
--   * each confirmed record recall returned is listed, with its classification, under
--       contradicting  — recall reported it in an open recorded contradiction (ADR-038, the REL- named): ISC's own
--                        memory disputes the ground the challenge stands on, which the expert must answer;
--       related        — returned, and no judgement recorded about it;
--       supporting     — kept for a judgement recall does not make today: empty in this cut, never invented;
--     and the challenged pain and its experience under silent when recall returned nothing of them;
--   * facets_touched: the facets of the pain's experience whose words the suggestion's words share a significant word
--     with and that the experience's readiness shows MISSING or CONTRADICTED.
--
-- Never testimony, never a change to the pain: a record of what EdrakQi compared, which the INVESTIGATE move and a
-- challenge's contest (edrak.pain.contest.from-challenge, default off) cite. One per suggestion.

CREATE SEQUENCE challenge_assessment_public_id_seq START 1;

CREATE TABLE challenge_assessment (
    id                    UUID          PRIMARY KEY,
    public_id             VARCHAR(32)   NOT NULL,
    suggestion_id         UUID          NOT NULL REFERENCES helix_suggestion (id),
    suggestion_ref        VARCHAR(32)   NOT NULL,
    suggestion_kind       VARCHAR(32)   NOT NULL,
    enrichment_ref        VARCHAR(32),
    area_code             VARCHAR(64)   NOT NULL,
    pain_ref              VARCHAR(32)   NOT NULL,
    pain_version          BIGINT        NOT NULL,
    -- The pain version's state when it was assessed (PROPOSED or CONFIRMED).
    pain_state            VARCHAR(16)   NOT NULL,
    experience_ref        VARCHAR(32),
    -- The recall that was run: its query id (the audit row's object id); null when recall could not run.
    recall_query_id       UUID,
    recall_answerability  VARCHAR(40),
    -- [{"ref": "KN-…", "version": n, "kind": "KNOWLEDGE", "classification": "INTERNAL", "relationship": "REL-…",
    --   "other": "KN-…"}]: references only, never the records' text.
    supporting            JSONB         NOT NULL DEFAULT '[]'::jsonb,
    contradicting         JSONB         NOT NULL DEFAULT '[]'::jsonb,
    related               JSONB         NOT NULL DEFAULT '[]'::jsonb,
    silent                JSONB         NOT NULL DEFAULT '[]'::jsonb,
    -- [{"code": "…", "title": "…", "status": "MISSING"|"CONTRADICTED"}]
    facets_touched        JSONB         NOT NULL DEFAULT '[]'::jsonb,
    -- The more sensitive of the suggestion's and the pain's classifications.
    classification        VARCHAR(16)   NOT NULL,
    -- The contest (PCT-) the assessment opened, when the switch is on and it did.
    contest_ref           VARCHAR(32),
    created_at            TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_challenge_assessment_public_id UNIQUE (public_id),
    CONSTRAINT ux_challenge_assessment_suggestion UNIQUE (suggestion_id),
    CONSTRAINT ck_challenge_assessment_public_id CHECK (public_id ~ '^CHA-[0-9]{8}$'),
    CONSTRAINT ck_challenge_assessment_kind CHECK (suggestion_kind IN ('ALTERNATIVE', 'CHALLENGE', 'EXPERIMENT')),
    CONSTRAINT ck_challenge_assessment_arrays CHECK (
        jsonb_typeof(supporting) = 'array' AND jsonb_typeof(contradicting) = 'array'
        AND jsonb_typeof(related) = 'array' AND jsonb_typeof(silent) = 'array'
        AND jsonb_typeof(facets_touched) = 'array')
);

CREATE INDEX ix_challenge_assessment_pain ON challenge_assessment (pain_ref, created_at);
CREATE INDEX ix_challenge_assessment_experience ON challenge_assessment (experience_ref, created_at);

COMMENT ON TABLE challenge_assessment IS
    'ADR-100 part A: what EdrakQi''s memory said of one Helix alternative, challenge or experiment (CHA-), before it '
    'is put to the expert. References only; never testimony.';
