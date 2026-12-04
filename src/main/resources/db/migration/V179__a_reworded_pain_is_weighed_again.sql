-- A reworded pain is weighed again (23 November 2026).
--
-- STRENGTHEN_PAIN told Labeeb and Nawaar "the new wording is weighed again", and nothing weighed it: a pain was
-- weighed once, in any version. A pending pain reworded on the person's words (edrak.revise_pain, or a correction that
-- supersedes it) is now weighed as basis REVISED, once per wording (ux_enrichment_pain_weight_once already keys on
-- pain, version and basis). Only the subject check changes: REVISED joins the bases a PAIN_WEIGHT request may carry.
-- Every row on the record satisfies the new check, which only widens the old one.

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
        AND (input->>'basis' IS NULL OR input->>'basis' ~ '^(NEW|CONFIRMED|CATCHUP|REVISED|DEMAND:[0-9]+)$'))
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
