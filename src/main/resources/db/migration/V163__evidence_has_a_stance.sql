-- Edrak V163: evidence has a stance toward a hypothesis (ADR-102 part B).
--
-- Architecture, round two: "Memory must distinguish evidence from conclusions. Semantic similarity is not evidence of
-- truth." V157's memory check sorted what recall returned into contradicting / related / silent and left supporting
-- empty. From here each item an assessment (CHA-) considers is given a stance (EVS-) toward a hypothesis — the
-- challenged pain version (PAIN-…@n) or the suggestion itself (SUG-…):
--
--   stance      SUPPORTING | CONTRADICTING | INCONCLUSIVE | MISSING (a facet with no evidence)
--   basis       RULE (written with the check; validated by construction) | MODEL (advisory until a person with
--               authority over the area validates it) | PERSON (a person with that authority, validated at once)
--   confidence  0..1, null for a rule
--   provenance  what was read: the recall, the REL- and its other side, the records and character spans a model was
--               shown, the model and the prompt version
--   validation  ADVISORY | VALIDATED | REJECTED, by whom or what (CONSTRUCTION, PERSON; STANDING_RULE reserved: the
--               owner's standing rules are knowledge-only and none applies to a stance)
--
-- Only validated stances count in the record's conclusions. Silence is no longer a classification of evidence:
-- challenge_assessment.silent is no longer written (old rows keep theirs, still readable).

CREATE SEQUENCE evidence_stance_public_id_seq START 1;

CREATE TABLE evidence_stance (
    id                 UUID          PRIMARY KEY,
    public_id          VARCHAR(32)   NOT NULL,
    assessment_id      UUID          NOT NULL REFERENCES challenge_assessment (id),
    assessment_ref     VARCHAR(32)   NOT NULL,
    area_code          VARCHAR(64)   NOT NULL,
    pain_ref           VARCHAR(32)   NOT NULL,
    pain_version       BIGINT        NOT NULL,
    suggestion_ref     VARCHAR(32)   NOT NULL,
    -- The hypothesis: PAIN-…@n (PAIN) or the suggestion's SUG- (its kind).
    toward_ref         VARCHAR(48)   NOT NULL,
    toward_kind        VARCHAR(16)   NOT NULL,
    -- What is judged: a record recall returned (KN-, EXP-) or a facet code.
    item_kind          VARCHAR(16)   NOT NULL,
    item_ref           VARCHAR(64)   NOT NULL,
    item_version       BIGINT,
    stance             VARCHAR(16)   NOT NULL,
    basis              VARCHAR(8)    NOT NULL,
    confidence         NUMERIC(4, 3),
    -- A code (StanceReason), never free text from Helix, an expert or a model.
    reason_code        VARCHAR(40)   NOT NULL,
    provenance         JSONB         NOT NULL DEFAULT '{}'::jsonb,
    validation         VARCHAR(16)   NOT NULL,
    validated_via      VARCHAR(16),
    -- A person's id, or RULE:<name> for a rule.
    validated_by       VARCHAR(160),
    validation_reason  VARCHAR(40),
    validated_at       TIMESTAMPTZ,
    recorded_by        VARCHAR(160)  NOT NULL,
    classification     VARCHAR(16)   NOT NULL,
    created_at         TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_evidence_stance_public_id UNIQUE (public_id),
    CONSTRAINT ck_evidence_stance_public_id CHECK (public_id ~ '^EVS-[0-9]{8}$'),
    CONSTRAINT ck_evidence_stance_toward_kind CHECK (toward_kind IN ('PAIN', 'CHALLENGE', 'ALTERNATIVE', 'EXPERIMENT')),
    CONSTRAINT ck_evidence_stance_item_kind CHECK (item_kind IN ('KNOWLEDGE', 'EXPERIENCE', 'FACET')),
    CONSTRAINT ck_evidence_stance_stance CHECK (stance IN ('SUPPORTING', 'CONTRADICTING', 'INCONCLUSIVE', 'MISSING')),
    CONSTRAINT ck_evidence_stance_basis CHECK (basis IN ('RULE', 'MODEL', 'PERSON')),
    CONSTRAINT ck_evidence_stance_validation CHECK (validation IN ('ADVISORY', 'VALIDATED', 'REJECTED')),
    CONSTRAINT ck_evidence_stance_via CHECK (validated_via IS NULL
        OR validated_via IN ('CONSTRUCTION', 'PERSON', 'STANDING_RULE')),
    CONSTRAINT ck_evidence_stance_reason CHECK (reason_code ~ '^[A-Z][A-Z_]{1,39}$'),
    CONSTRAINT ck_evidence_stance_confidence CHECK (confidence IS NULL OR (confidence >= 0 AND confidence <= 1)),
    -- A rule states; it is not uncertain, and it is validated by construction.
    CONSTRAINT ck_evidence_stance_rule CHECK (basis <> 'RULE'
        OR (confidence IS NULL AND validation = 'VALIDATED' AND validated_via = 'CONSTRUCTION')),
    -- A model's stance names the model it came from.
    CONSTRAINT ck_evidence_stance_model CHECK (basis <> 'MODEL' OR provenance ? 'model'),
    -- Only a facet is missing; silence about a record is no stance at all.
    CONSTRAINT ck_evidence_stance_missing CHECK ((stance = 'MISSING') = (item_kind = 'FACET')),
    CONSTRAINT ck_evidence_stance_decided CHECK ((validation = 'ADVISORY') = (validated_at IS NULL)
        AND (validation = 'ADVISORY') = (validated_via IS NULL)),
    CONSTRAINT ck_evidence_stance_provenance CHECK (jsonb_typeof(provenance) = 'object')
);

-- One rule stance and one model stance per item and hypothesis in an assessment; one per person.
CREATE UNIQUE INDEX ux_evidence_stance_judged ON evidence_stance (assessment_id, item_kind, item_ref, toward_ref, basis)
    WHERE basis IN ('RULE', 'MODEL');
CREATE UNIQUE INDEX ux_evidence_stance_person ON evidence_stance (assessment_id, item_kind, item_ref, toward_ref,
    recorded_by) WHERE basis = 'PERSON';
CREATE INDEX ix_evidence_stance_pain ON evidence_stance (pain_ref, pain_version);
CREATE INDEX ix_evidence_stance_assessment ON evidence_stance (assessment_id, created_at);

COMMENT ON TABLE evidence_stance IS
    'ADR-102 part B: the stance of one item (a record recall returned, or a facet) toward one hypothesis (the pain '
    'version, or the suggestion) in a challenge assessment. Only VALIDATED stances count in conclusions.';

-- ── The assessments already recorded keep their meaning, as RULE stances ──

-- CONTRADICTING: one per record, its recorded contradictions gathered (ADR-100 §3: disputed ground, not refutation).
INSERT INTO evidence_stance (id, public_id, assessment_id, assessment_ref, area_code, pain_ref, pain_version,
    suggestion_ref, toward_ref, toward_kind, item_kind, item_ref, item_version, stance, basis, confidence, reason_code,
    provenance, validation, validated_via, validated_by, validated_at, recorded_by, classification, created_at)
SELECT gen_random_uuid(), 'EVS-' || lpad(nextval('evidence_stance_public_id_seq')::text, 8, '0'), c.id, c.public_id,
       c.area_code, c.pain_ref, c.pain_version, c.suggestion_ref, c.pain_ref || '@' || c.pain_version, 'PAIN',
       c.kind, c.ref, c.version, 'CONTRADICTING', 'RULE', NULL, 'OPEN_RECORDED_CONTRADICTION',
       jsonb_build_object('rule', 'edrakqi-challenge-check', 'recallQueryId', c.recall_query_id,
                          'relationships', c.relationships, 'others', c.others, 'backfilled', 'V163'),
       'VALIDATED', 'CONSTRUCTION', 'RULE:edrakqi-challenge-check', c.created_at, 'edrakqi-challenge-check',
       c.classification, c.created_at
  FROM (SELECT a.id, a.public_id, a.area_code, a.pain_ref, a.pain_version, a.suggestion_ref, a.recall_query_id,
               a.created_at, h ->> 'ref' AS ref, coalesce(h ->> 'kind', 'KNOWLEDGE') AS kind,
               max((h ->> 'version')::bigint) AS version,
               (array_agg(coalesce(h ->> 'classification', a.classification)))[1] AS classification,
               coalesce(jsonb_agg(DISTINCT h -> 'relationship') FILTER (WHERE h ? 'relationship'), '[]'::jsonb)
                   AS relationships,
               coalesce(jsonb_agg(DISTINCT h -> 'other') FILTER (WHERE h ? 'other'), '[]'::jsonb) AS others
          FROM challenge_assessment a, jsonb_array_elements(a.contradicting) h
         WHERE h ->> 'ref' IS NOT NULL
         GROUP BY a.id, a.public_id, a.area_code, a.pain_ref, a.pain_version, a.suggestion_ref, a.recall_query_id,
                  a.created_at, h ->> 'ref', coalesce(h ->> 'kind', 'KNOWLEDGE')) c
ON CONFLICT DO NOTHING;

-- INCONCLUSIVE: returned by recall, judged by nobody.
INSERT INTO evidence_stance (id, public_id, assessment_id, assessment_ref, area_code, pain_ref, pain_version,
    suggestion_ref, toward_ref, toward_kind, item_kind, item_ref, item_version, stance, basis, confidence, reason_code,
    provenance, validation, validated_via, validated_by, validated_at, recorded_by, classification, created_at)
SELECT gen_random_uuid(), 'EVS-' || lpad(nextval('evidence_stance_public_id_seq')::text, 8, '0'), a.id, a.public_id,
       a.area_code, a.pain_ref, a.pain_version, a.suggestion_ref, a.pain_ref || '@' || a.pain_version, 'PAIN',
       coalesce(h ->> 'kind', 'KNOWLEDGE'), h ->> 'ref', (h ->> 'version')::bigint, 'INCONCLUSIVE', 'RULE', NULL,
       'RECALLED_NOT_JUDGED',
       jsonb_build_object('rule', 'edrakqi-challenge-check', 'recallQueryId', a.recall_query_id, 'backfilled', 'V163'),
       'VALIDATED', 'CONSTRUCTION', 'RULE:edrakqi-challenge-check', a.created_at, 'edrakqi-challenge-check',
       coalesce(h ->> 'classification', a.classification), a.created_at
  FROM challenge_assessment a, jsonb_array_elements(a.related) h
 WHERE h ->> 'ref' IS NOT NULL
ON CONFLICT DO NOTHING;

-- MISSING: a facet the suggestion touches that the readiness showed with no evidence, toward the suggestion.
INSERT INTO evidence_stance (id, public_id, assessment_id, assessment_ref, area_code, pain_ref, pain_version,
    suggestion_ref, toward_ref, toward_kind, item_kind, item_ref, item_version, stance, basis, confidence, reason_code,
    provenance, validation, validated_via, validated_by, validated_at, recorded_by, classification, created_at)
SELECT gen_random_uuid(), 'EVS-' || lpad(nextval('evidence_stance_public_id_seq')::text, 8, '0'), a.id, a.public_id,
       a.area_code, a.pain_ref, a.pain_version, a.suggestion_ref, a.suggestion_ref, a.suggestion_kind, 'FACET',
       f ->> 'code', NULL, 'MISSING', 'RULE', NULL, 'FACET_MISSING',
       jsonb_build_object('rule', 'edrakqi-challenge-check', 'experience', a.experience_ref, 'backfilled', 'V163'),
       'VALIDATED', 'CONSTRUCTION', 'RULE:edrakqi-challenge-check', a.created_at, 'edrakqi-challenge-check',
       a.classification, a.created_at
  FROM challenge_assessment a, jsonb_array_elements(a.facets_touched) f
 WHERE f ->> 'code' IS NOT NULL AND f ->> 'status' = 'MISSING'
ON CONFLICT DO NOTHING;

COMMENT ON COLUMN challenge_assessment.silent IS
    'V157 only: the pain and experience recall returned nothing of. Since V163 silence is no classification of '
    'evidence and new assessments leave this empty; read the stances (evidence_stance).';
