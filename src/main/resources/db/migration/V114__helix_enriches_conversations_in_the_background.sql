-- Edrak V114: Helix enriches the conversation in the background (ADR-053
-- amendment 3; the owner, 20 October 2026: "it should be always there in the
-- background to enrich the manufacturing of the experiences in different
-- facets").
--
-- Production had 27 Helix calls ever, all after a proposal or for a pain not on
-- the list; SES-00000914 (44 turns, no experience matched) caused none. From
-- here, while a relationship conversation goes on, EdrakQi asks Helix on its
-- own, after the sync commits, as edrakqi-enrichment:
--
--   * FACETS (new kind), about an experience EdrakQi is pressing for missing
--     facets in the conversation (MISSING_FACETS): what experiences like it
--     around the world put in those facets, and the question that asks a
--     person for each. Once per experience version and facet set — asked again
--     only when the set changes — so it cannot share ux_enrichment_automatic_once
--     (one per version and kind): input->>'facets' holds the set (codes,
--     sorted, comma-joined) and an index of its own holds the once.
--
--   * SIMILAR_EXPERIENCES about no experience: a conversation with enough of
--     the person's turns and no experience in focus is asked about by its area
--     and its purpose (the agent wrote both at open) — never the person's
--     words. The request has no experience; its area and input
--     {sessionRef, area, purpose} stand in, as a draft's area and idea do.
--     Once per conversation.
--
-- Every background request names, in input->>'sessionRef', the conversation
-- that caused it: the wire records the Helix exchange in that conversation,
-- and the conversation's next moves read what came back. The hourly allowance
-- counts them (a share of it of their own) from the same column.

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_kind;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_kind CHECK (
    kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'MANUFACTURE', 'TRANSACTION_PATTERNS', 'PAIN_WEIGHT', 'FACETS'));

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_subject;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_subject CHECK (
    (kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'TRANSACTION_PATTERNS') AND experience_id IS NOT NULL)
    OR (kind = 'FACETS' AND experience_id IS NOT NULL AND input->>'facets' ~ '^[a-z-]+(,[a-z-]+)*$')
    OR (kind = 'SIMILAR_EXPERIENCES' AND experience_id IS NULL AND trigger = 'AUTOMATIC'
        AND area_code IS NOT NULL AND input->>'sessionRef' ~ '^SES-[0-9]{8}$')
    OR (kind = 'MANUFACTURE' AND area_code IS NOT NULL AND input IS NOT NULL)
    OR (kind = 'PAIN_WEIGHT' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'painRef' ~ '^PAIN-[0-9]{8}$' AND input->>'painVersion' ~ '^[0-9]+$'));

-- EdrakQi asks about facets on its own; a person asks with KNOWLEDGE.
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_facets_automatic CHECK (
    kind <> 'FACETS' OR trigger = 'AUTOMATIC');

-- One per experience version and kind stays the rule for every other kind
-- about an experience; FACETS is once per version and facet set.
DROP INDEX ux_enrichment_automatic_once;
CREATE UNIQUE INDEX ux_enrichment_automatic_once ON enrichment_request (experience_id, experience_version, kind)
    WHERE trigger = 'AUTOMATIC' AND retry_of IS NULL AND kind <> 'FACETS' AND experience_id IS NOT NULL;
CREATE UNIQUE INDEX ux_enrichment_facets_once ON enrichment_request (
    experience_id, experience_version, (input->>'facets'))
    WHERE kind = 'FACETS' AND trigger = 'AUTOMATIC' AND retry_of IS NULL;

-- One "experiences like this" per conversation that has none in focus.
CREATE UNIQUE INDEX ux_enrichment_conversation_once ON enrichment_request ((input->>'sessionRef'))
    WHERE kind = 'SIMILAR_EXPERIENCES' AND experience_id IS NULL AND trigger = 'AUTOMATIC' AND retry_of IS NULL;

-- What a conversation caused: its per-conversation cap, its moves, and the
-- background share of the hourly allowance after a restart.
CREATE INDEX ix_enrichment_session_ref ON enrichment_request ((input->>'sessionRef'))
    WHERE input ->> 'sessionRef' IS NOT NULL;

COMMENT ON COLUMN enrichment_request.input IS
    'MANUFACTURE: the idea. PAIN_WEIGHT: {painRef, painVersion}. FACETS: {facets, sessionRef}. A background request '
    '(ADR-053 amendment 3): sessionRef, the conversation that caused it; about no experience, also {area, purpose}, '
    'agent-written, never the person''s words.';
