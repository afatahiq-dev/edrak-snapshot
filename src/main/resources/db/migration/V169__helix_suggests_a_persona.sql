-- ---------------------------------------------------------------------------
-- Helix suggests a persona (owner, 9 November 2026).
--
-- A pain Labeeb or Nawaar brought and Helix weighed real and core is held back
-- when it names a persona nobody has confirmed. The owner: "let Helix suggest
-- the persona, to be confirmed by Labeeb, Nawaar, or the EdrakQi console".
--
-- 1. A persona version may come from an outside agent, as pains and
--    experiences may (V071): origin EXTERNAL_AGENT, the ENR- request, 0.5.
--    Null origin is whoever proposed it, as every version before this was.
-- 2. A new enrichment kind, PERSONA_DEFINITION: Helix is asked once per
--    persona code and the persona's newest version for a definition; its
--    answer is filed as a PSN- version (object_kind PERSONA).
-- ---------------------------------------------------------------------------

ALTER TABLE persona_version ADD COLUMN origin     VARCHAR(32);
ALTER TABLE persona_version ADD COLUMN origin_ref TEXT;
ALTER TABLE persona_version ADD COLUMN confidence NUMERIC(5, 4);
ALTER TABLE persona_version ADD CONSTRAINT ck_persona_origin CHECK (
    origin IS NULL OR origin IN ('EXTERNAL_AGENT'));
ALTER TABLE persona_version ADD CONSTRAINT ck_persona_origin_ref CHECK (
    origin IS NULL OR origin_ref ~ '^ENR-[0-9]{8}$');
ALTER TABLE persona_version ADD CONSTRAINT ck_persona_confidence CHECK (
    confidence IS NULL OR (confidence >= 0 AND confidence <= 1));

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_kind;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_kind CHECK (
    kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'MANUFACTURE', 'TRANSACTION_PATTERNS', 'PAIN_WEIGHT', 'FACETS',
             'PAIN_RANK', 'FACET_DRAFT', 'PERSONA_DEFINITION'));

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_subject;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_subject CHECK (
    (kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'TRANSACTION_PATTERNS') AND experience_id IS NOT NULL)
    OR (kind IN ('FACETS', 'FACET_DRAFT') AND experience_id IS NOT NULL
        AND input->>'facets' ~ '^[a-z-]+(,[a-z-]+)*$')
    OR (kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'TRANSACTION_PATTERNS') AND experience_id IS NULL
        AND trigger = 'AUTOMATIC' AND area_code IS NOT NULL AND input->>'sessionRef' ~ '^SES-[0-9]{8}$')
    OR (kind = 'MANUFACTURE' AND area_code IS NOT NULL AND input IS NOT NULL)
    OR (kind = 'PAIN_WEIGHT' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'painRef' ~ '^PAIN-[0-9]{8}$' AND input->>'painVersion' ~ '^[0-9]+$'
        AND (input->>'basis' IS NULL OR input->>'basis' ~ '^(NEW|CONFIRMED|CATCHUP|DEMAND:[0-9]+)$'))
    OR (kind = 'PAIN_RANK' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'cohortHash' ~ '^[0-9a-f]{64}$' AND jsonb_typeof(input->'pains') = 'array'
        AND jsonb_array_length(input->'pains') BETWEEN 2 AND 10)
    OR (kind = 'PERSONA_DEFINITION' AND experience_id IS NULL AND area_code IS NOT NULL
        AND btrim(coalesce(input->>'personaCode', '')) <> '' AND input->>'personaVersion' ~ '^[0-9]+$'
        AND input->>'painRef' ~ '^PAIN-[0-9]{8}$' AND input->>'painVersion' ~ '^[0-9]+$'));

-- Once per persona and its newest version: a new version (an agent's
-- rewording, or Helix's own suggestion) may be asked about again.
CREATE UNIQUE INDEX ux_enrichment_persona_definition_once ON enrichment_request (
    (input->>'personaCode'), (input->>'personaVersion'))
    WHERE kind = 'PERSONA_DEFINITION' AND trigger = 'AUTOMATIC' AND retry_of IS NULL;

ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_kind;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_kind CHECK (
    object_kind IN ('EXPERIENCE', 'PAIN', 'KNOWLEDGE', 'TRANSACTION_PATTERN', 'PAIN_WEIGHT', 'SUGGESTION',
                    'PAIN_RANK', 'PERSONA'));
ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_ref;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_ref CHECK (
    (object_kind = 'EXPERIENCE' AND object_ref ~ '^EXP-[0-9]{8}$')
    OR (object_kind IN ('PAIN', 'PAIN_WEIGHT', 'PAIN_RANK') AND object_ref ~ '^PAIN-[0-9]{8}$')
    OR (object_kind = 'KNOWLEDGE' AND object_ref ~ '^KN-[0-9]{8}$')
    OR (object_kind = 'TRANSACTION_PATTERN' AND object_ref ~ '^TXP-[0-9]{8}$')
    OR (object_kind = 'SUGGESTION' AND object_ref ~ '^SUG-[0-9]{8}$')
    OR (object_kind = 'PERSONA' AND object_ref ~ '^PSN-[0-9]{8}$'));
