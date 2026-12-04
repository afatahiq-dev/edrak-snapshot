-- Pain links confirm automatically (the owner, 3 December 2026: "go with A and B, I want everything to be automatic,
-- with a capability granted to the authorised, e.g. the Knowledge Office, to unlink on demand").
--
-- Before this, a link between a pain and an experience (pain_relationship, "the pain is felt in this experience") was
-- confirmed only by a person, area by area, and agents were refused. One was ever confirmed; 875 waited.
--
-- A. A link whose pain is confirmed and ruled core, and whose experience has a confirmed version, is confirmed in
--    EdrakQi's name: basis CORE_PAIN_CONFIRMED_EXPERIENCE.
-- B. Any other live link is put to Helix (enrichment kind PAIN_LINK): is this pain felt in this experience? A yes
--    confirms it in EdrakQi's name: basis HELIX_LINK, the ENR- kept. A no leaves it PROPOSED, Helix's reason shown.
-- Unlink: a person with confirming authority over one of the link's areas (the Knowledge Office holds them all)
-- archives a link, confirmed or not, on demand; unlinked_* say so, and an unlinked pair is never confirmed
-- automatically again.
-- ---------------------------------------------------------------------------

ALTER TABLE pain_relationship ADD COLUMN confirmation_basis VARCHAR(40);
ALTER TABLE pain_relationship ADD COLUMN confirmation_ref   VARCHAR(16);
ALTER TABLE pain_relationship ADD COLUMN unlinked_by        VARCHAR(255);
ALTER TABLE pain_relationship ADD COLUMN unlinked_at        TIMESTAMPTZ;
ALTER TABLE pain_relationship ADD CONSTRAINT ck_pain_relationship_confirmation_basis CHECK (
    (confirmation_basis IS NULL AND confirmation_ref IS NULL)
    OR (confirmation_basis = 'CORE_PAIN_CONFIRMED_EXPERIENCE' AND confirmation_ref IS NULL)
    OR (confirmation_basis = 'HELIX_LINK' AND confirmation_ref ~ '^ENR-[0-9]{8}$'));
ALTER TABLE pain_relationship ADD CONSTRAINT ck_pain_relationship_unlinked CHECK (
    (unlinked_at IS NULL AND unlinked_by IS NULL)
    OR (unlinked_at IS NOT NULL AND unlinked_by IS NOT NULL AND state = 'ARCHIVED'));
CREATE INDEX ix_pain_relationship_unlinked ON pain_relationship (pain_id, experience_id) WHERE unlinked_at IS NOT NULL;

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_kind;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_kind CHECK (
    kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'MANUFACTURE', 'TRANSACTION_PATTERNS', 'PAIN_WEIGHT', 'FACETS',
             'PAIN_RANK', 'FACET_DRAFT', 'PERSONA_DEFINITION', 'REPAIRED_EXPERIENCES', 'ADAPTATION',
             'DOMAIN_DEFINITION', 'PAIN_LINK'));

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
        AND input->>'domainRef' ~ '^DOM-[0-9]{8}$' AND input->>'domainVersion' ~ '^[0-9]+$')
    OR (kind = 'PAIN_LINK' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'linkRef' ~ '^PREL-[0-9]{8}$'));

-- Once per link: a failed ask is retried as a request naming it (retry_of), which the index leaves out.
CREATE UNIQUE INDEX ux_enrichment_pain_link_once ON enrichment_request ((input->>'linkRef'))
    WHERE kind = 'PAIN_LINK' AND trigger = 'AUTOMATIC' AND retry_of IS NULL;

ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_kind;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_kind CHECK (
    object_kind IN ('EXPERIENCE', 'PAIN', 'KNOWLEDGE', 'TRANSACTION_PATTERN', 'PAIN_WEIGHT', 'SUGGESTION',
                    'PAIN_RANK', 'PERSONA', 'DOMAIN', 'PAIN_LINK'));
ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_ref;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_ref CHECK (
    (object_kind = 'EXPERIENCE' AND object_ref ~ '^EXP-[0-9]{8}$')
    OR (object_kind IN ('PAIN', 'PAIN_WEIGHT', 'PAIN_RANK') AND object_ref ~ '^PAIN-[0-9]{8}$')
    OR (object_kind = 'KNOWLEDGE' AND object_ref ~ '^KN-[0-9]{8}$')
    OR (object_kind = 'TRANSACTION_PATTERN' AND object_ref ~ '^TXP-[0-9]{8}$')
    OR (object_kind = 'SUGGESTION' AND object_ref ~ '^SUG-[0-9]{8}$')
    OR (object_kind = 'PERSONA' AND object_ref ~ '^PSN-[0-9]{8}$')
    OR (object_kind = 'DOMAIN' AND object_ref ~ '^DOM-[0-9]{8}$')
    OR (object_kind = 'PAIN_LINK' AND object_ref ~ '^PREL-[0-9]{8}$'));

-- Helix's verdict on a link is kept in the suggestion's weight, as a domain's is: PROPOSED at 0.5, felt a yes or no.
ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_weight;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_weight CHECK (
    (object_kind NOT IN ('PAIN_WEIGHT', 'PAIN_RANK', 'DOMAIN', 'PAIN_LINK') AND weight IS NULL)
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
        AND jsonb_typeof(weight->'real') = 'boolean')
    OR (object_kind = 'PAIN_LINK' AND jsonb_typeof(weight) = 'object'
        AND weight->>'state' = 'PROPOSED'
        AND jsonb_typeof(weight->'confidence') = 'number' AND (weight->>'confidence')::numeric = 0.5
        AND jsonb_typeof(weight->'felt') = 'boolean'));
