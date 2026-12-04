-- ---------------------------------------------------------------------------
-- Helix says how a pain was repaired elsewhere, and how a case adapts here
-- (ADR-103 amendment 2, P3, H5).
--
-- The owner's memo of 10 November 2026 asks for the chain behind an
-- experience: expressed pain → core-pain assessment → related pains →
-- comparable broken experiences → experiences that removed them → proposed
-- experience → required capabilities. Nothing asked Helix for the middle.
--
-- 1. REPAIRED_EXPERIENCES: about one pain version Helix weighed real and core,
--    once: experiences elsewhere that failed their people as the pain says,
--    how each was repaired or replaced, which transaction pattern removed the
--    pain and how far. Each case is a helix_suggestion of kind REPAIR
--    (detail.aboutPain, painVersion, broken, repair, pattern, removed, …).
-- 2. ADAPTATION: about the strongest case of one such answer, once: what
--    carries over, what changes and which local fact forces it, what must hold
--    here, risks, fit. Filed as a helix_suggestion of kind ADAPTATION
--    (detail.adapts = the REPAIR's SUG-, repairsRef = the answer's ENR-).
--
-- Like every suggestion these are Helix's words at 0.5: never testimony, never
-- confirmable, never a change to the pain. Nothing is backfilled here; the
-- hourly catch-up asks about pains already weighed, under its own allowance
-- (edrak.enrichment.repairs-per-hour).
-- ---------------------------------------------------------------------------

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_kind;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_kind CHECK (
    kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'MANUFACTURE', 'TRANSACTION_PATTERNS', 'PAIN_WEIGHT', 'FACETS',
             'PAIN_RANK', 'FACET_DRAFT', 'PERSONA_DEFINITION', 'REPAIRED_EXPERIENCES', 'ADAPTATION'));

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
        AND input->>'painRef' ~ '^PAIN-[0-9]{8}$' AND input->>'painVersion' ~ '^[0-9]+$')
    OR (kind = 'REPAIRED_EXPERIENCES' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'painRef' ~ '^PAIN-[0-9]{8}$' AND input->>'painVersion' ~ '^[0-9]+$')
    OR (kind = 'ADAPTATION' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'painRef' ~ '^PAIN-[0-9]{8}$' AND input->>'painVersion' ~ '^[0-9]+$'
        AND input->>'repairsRef' ~ '^ENR-[0-9]{8}$' AND input->>'suggestionRef' ~ '^SUG-[0-9]{8}$'));

-- Once per pain version, and once per answer: a retry names the ask it repeats.
CREATE UNIQUE INDEX ux_enrichment_repaired_once ON enrichment_request (
    (input->>'painRef'), (input->>'painVersion'))
    WHERE kind = 'REPAIRED_EXPERIENCES' AND trigger = 'AUTOMATIC' AND retry_of IS NULL;
CREATE UNIQUE INDEX ux_enrichment_adaptation_once ON enrichment_request ((input->>'repairsRef'))
    WHERE kind = 'ADAPTATION' AND trigger = 'AUTOMATIC' AND retry_of IS NULL;

ALTER TABLE helix_suggestion DROP CONSTRAINT ck_helix_suggestion_kind;
ALTER TABLE helix_suggestion ADD CONSTRAINT ck_helix_suggestion_kind CHECK (
    kind IN ('PAIN', 'EXPERIENCE', 'KNOWLEDGE', 'TRANSACTION_PATTERN', 'ALTERNATIVE', 'CHALLENGE', 'EXPERIMENT',
             'REPAIR', 'ADAPTATION'));

COMMENT ON CONSTRAINT ck_helix_suggestion_kind ON helix_suggestion IS
    'ALTERNATIVE, CHALLENGE and EXPERIMENT speak to one weighed pain (detail.aboutPain), ADR-053 amendment 7; '
    'REPAIR and ADAPTATION too, ADR-103 amendment 2 P3 (V172).';
