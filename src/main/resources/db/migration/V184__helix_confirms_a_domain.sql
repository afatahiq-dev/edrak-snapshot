-- Helix confirms a domain (the owner, 28 November 2026).
--
-- Nawaar proposes a business domain and nobody could approve it: the console listed only confirmed domains, and
-- confirming one took the Knowledge Office's wildcard grant, which no one exercises. The owner: "implement the process
-- the same as approving pains: if Helix confirms it is a domain anywhere, approve it with no further approval".
--
-- 1. A new enrichment kind, DOMAIN_DEFINITION: Helix is asked, once per domain and its newest proposed version,
--    whether the definition names a real area of business recognised somewhere in the world. Its answer is traced as
--    an enrichment_suggestion DOMAIN row (DOM-, the version asked about), the verdict in its weight.
-- 2. A domain version records on what it was confirmed: null for a person (as every confirmation before this), or
--    HELIX_DOMAIN with the ENR- that judged it real.
-- ---------------------------------------------------------------------------

ALTER TABLE knowledge_domain_version ADD COLUMN confirmation_basis VARCHAR(32);
ALTER TABLE knowledge_domain_version ADD COLUMN confirmation_ref   VARCHAR(16);
ALTER TABLE knowledge_domain_version ADD CONSTRAINT ck_domain_confirmation_basis CHECK (
    (confirmation_basis IS NULL AND confirmation_ref IS NULL)
    OR (confirmation_basis = 'HELIX_DOMAIN' AND confirmation_ref ~ '^ENR-[0-9]{8}$'));

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_kind;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_kind CHECK (
    kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'MANUFACTURE', 'TRANSACTION_PATTERNS', 'PAIN_WEIGHT', 'FACETS',
             'PAIN_RANK', 'FACET_DRAFT', 'PERSONA_DEFINITION', 'REPAIRED_EXPERIENCES', 'ADAPTATION',
             'DOMAIN_DEFINITION'));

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
        AND input->>'repairsRef' ~ '^ENR-[0-9]{8}$' AND input->>'suggestionRef' ~ '^SUG-[0-9]{8}$')
    OR (kind = 'DOMAIN_DEFINITION' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'domainRef' ~ '^DOM-[0-9]{8}$' AND input->>'domainVersion' ~ '^[0-9]+$'));

-- Once per domain and version: a reworded proposal (a new version) is asked about again; a failed ask is retried as a
-- request naming it (retry_of), which the index leaves out.
CREATE UNIQUE INDEX ux_enrichment_domain_definition_once ON enrichment_request (
    (input->>'domainRef'), (input->>'domainVersion'))
    WHERE kind = 'DOMAIN_DEFINITION' AND trigger = 'AUTOMATIC' AND retry_of IS NULL;

ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_kind;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_kind CHECK (
    object_kind IN ('EXPERIENCE', 'PAIN', 'KNOWLEDGE', 'TRANSACTION_PATTERN', 'PAIN_WEIGHT', 'SUGGESTION',
                    'PAIN_RANK', 'PERSONA', 'DOMAIN'));
ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_ref;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_ref CHECK (
    (object_kind = 'EXPERIENCE' AND object_ref ~ '^EXP-[0-9]{8}$')
    OR (object_kind IN ('PAIN', 'PAIN_WEIGHT', 'PAIN_RANK') AND object_ref ~ '^PAIN-[0-9]{8}$')
    OR (object_kind = 'KNOWLEDGE' AND object_ref ~ '^KN-[0-9]{8}$')
    OR (object_kind = 'TRANSACTION_PATTERN' AND object_ref ~ '^TXP-[0-9]{8}$')
    OR (object_kind = 'SUGGESTION' AND object_ref ~ '^SUG-[0-9]{8}$')
    OR (object_kind = 'PERSONA' AND object_ref ~ '^PSN-[0-9]{8}$')
    OR (object_kind = 'DOMAIN' AND object_ref ~ '^DOM-[0-9]{8}$'));

-- The verdict is kept in the suggestion's weight, as a weighing's is: PROPOSED at 0.5, real a yes or no.
ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_weight;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_weight CHECK (
    (object_kind NOT IN ('PAIN_WEIGHT', 'PAIN_RANK', 'DOMAIN') AND weight IS NULL)
    OR (object_kind = 'PAIN_WEIGHT' AND jsonb_typeof(weight) = 'object'
        AND weight->>'state' = 'PROPOSED'
        AND jsonb_typeof(weight->'confidence') = 'number' AND (weight->>'confidence')::numeric = 0.5
        AND (weight->>'importance' IS NULL OR weight->>'importance' IN ('HIGH', 'MEDIUM', 'LOW'))
        AND (weight->>'severity' IS NULL OR weight->>'severity' IN ('HIGH', 'MEDIUM', 'LOW'))
        AND (weight->>'frequency' IS NULL OR weight->>'frequency' IN ('HIGH', 'MEDIUM', 'LOW')))
    OR (object_kind = 'PAIN_RANK' AND jsonb_typeof(weight) = 'object'
        AND weight->>'state' = 'PROPOSED'
        AND jsonb_typeof(weight->'confidence') = 'number' AND (weight->>'confidence')::numeric = 0.5
        AND jsonb_typeof(weight->'rank') = 'number' AND jsonb_typeof(weight->'of') = 'number'
        AND (weight->>'rank')::int BETWEEN 1 AND (weight->>'of')::int
        AND weight->>'cohortHash' ~ '^[0-9a-f]{64}$')
    OR (object_kind = 'DOMAIN' AND jsonb_typeof(weight) = 'object'
        AND weight->>'state' = 'PROPOSED'
        AND jsonb_typeof(weight->'confidence') = 'number' AND (weight->>'confidence')::numeric = 0.5
        AND jsonb_typeof(weight->'real') = 'boolean'));
