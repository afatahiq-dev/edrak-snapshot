-- Edrak V091: Helix brings transaction patterns and weighs pains (ADR-053
-- amendment 2; ADR-069, ADR-070).
--
-- Two new kinds of enrichment request:
--
--   * TRANSACTION_PATTERNS, about an experience: how value changes hands in
--     experiences like it around the world. What Helix describes is proposed
--     as transaction patterns (TXP-), origin EXTERNAL_AGENT, confidence 0.5,
--     the ENR- request as their external reference, linked to the experience.
--     Asked by a person or automatically, like SIMILAR_EXPERIENCES.
--
--   * PAIN_WEIGHT, about a pain: a pain an agent brought that is not on the
--     pain list. Helix says whether similar pains are reported around the
--     world, how important it is, whether it is real and whether it is core.
--     The answer is kept as a suggestion on the pain — PROPOSED at 0.5 — and
--     never changes the pain or its state. The subject is the pain: the
--     request holds no experience; its area and {painRef, painVersion} in
--     input stand in, as a draft's area and idea do.
--
-- No outbox event type is added: a transaction pattern is proposed through its
-- own register, which writes its own events; a weight is no canonical object.

-- ---------------------------------------------------------------------------
-- enrichment_request: the two kinds, and what a PAIN_WEIGHT is about.
-- ---------------------------------------------------------------------------
ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_kind;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_kind CHECK (
    kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'MANUFACTURE', 'TRANSACTION_PATTERNS', 'PAIN_WEIGHT'));

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_subject;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_subject CHECK (
    (kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'TRANSACTION_PATTERNS') AND experience_id IS NOT NULL)
    OR (kind = 'MANUFACTURE' AND area_code IS NOT NULL AND input IS NOT NULL)
    OR (kind = 'PAIN_WEIGHT' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'painRef' ~ '^PAIN-[0-9]{8}$' AND input->>'painVersion' ~ '^[0-9]+$'));

-- At most one automatic weighing per pain version, ever (the retry after a
-- restart excepted, as for experiences): ux_enrichment_automatic_once cannot
-- see it, its experience being null.
CREATE UNIQUE INDEX ux_enrichment_pain_weight_once ON enrichment_request (
    (input->>'painRef'), (input->>'painVersion'))
    WHERE kind = 'PAIN_WEIGHT' AND trigger = 'AUTOMATIC' AND retry_of IS NULL;
CREATE INDEX ix_enrichment_pain_ref ON enrichment_request ((input->>'painRef'))
    WHERE kind = 'PAIN_WEIGHT';

-- ---------------------------------------------------------------------------
-- enrichment_suggestion: a proposed transaction pattern, and a weight on a
-- pain. The kind outgrows 16 characters.
-- ---------------------------------------------------------------------------
ALTER TABLE enrichment_suggestion ALTER COLUMN object_kind TYPE VARCHAR(32);

-- PAIN_WEIGHT only: {reportedWorldwide, importance, real, core, similarPains,
-- reasoning, state, confidence}. The advisor's judgements, each null when it
-- made none; shown as data, never followed.
ALTER TABLE enrichment_suggestion ADD COLUMN weight JSONB;

ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_kind;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_kind CHECK (
    object_kind IN ('EXPERIENCE', 'PAIN', 'KNOWLEDGE', 'TRANSACTION_PATTERN', 'PAIN_WEIGHT'));
ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_ref;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_ref CHECK (
    (object_kind = 'EXPERIENCE' AND object_ref ~ '^EXP-[0-9]{8}$')
    OR (object_kind IN ('PAIN', 'PAIN_WEIGHT') AND object_ref ~ '^PAIN-[0-9]{8}$')
    OR (object_kind = 'KNOWLEDGE' AND object_ref ~ '^KN-[0-9]{8}$')
    OR (object_kind = 'TRANSACTION_PATTERN' AND object_ref ~ '^TXP-[0-9]{8}$'));
-- A weight is an outside agent's suggestion: PROPOSED, at 0.5, whoever reads
-- it. Nothing here can say a pain is confirmed.
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_weight CHECK (
    (object_kind <> 'PAIN_WEIGHT' AND weight IS NULL)
    OR (object_kind = 'PAIN_WEIGHT' AND jsonb_typeof(weight) = 'object'
        AND weight->>'state' = 'PROPOSED'
        AND jsonb_typeof(weight->'confidence') = 'number' AND (weight->>'confidence')::numeric = 0.5
        AND (weight->>'importance' IS NULL OR weight->>'importance' IN ('HIGH', 'MEDIUM', 'LOW'))));

COMMENT ON COLUMN enrichment_suggestion.weight IS
    'PAIN_WEIGHT: an outside agent''s weighing of a pain not on the list (ADR-053 amendment 2). PROPOSED at 0.5; never a confirmation.';
