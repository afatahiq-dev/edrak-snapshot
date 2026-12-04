-- Edrak V119: Helix is asked again when a conversation moves to another topic
-- (ADR-079 part 4; ADR-053 amendment 3).
--
-- SES-00000995 opened on an app that reveals game and app secret codes and,
-- at about turn 194, moved to a food and clothing surplus platform. Helix had
-- been asked about the conversation once (ENR-00000234, about the game), the
-- rule being one conversation ask per conversation, so nothing about surplus
-- was ever asked and the game's suggestions were offered for 20 minutes of
-- surplus design.
--
-- From here a background ask names the topic it was asked under:
-- input->>'topicVersion' (1 for the opening topic, 2, 3, ... one per shift, as
-- conversation_topic.version) and, for an ask about the conversation itself,
-- input->>'subject' (the topic's short subject; never the person's turns).
-- Requests from before this change carry no topicVersion: they are the
-- opening topic's.
--
--   * An ask about the conversation with no experience may now be KNOWLEDGE or
--     TRANSACTION_PATTERNS as well as SIMILAR_EXPERIENCES: a new topic is asked
--     all three, as a matched experience is.
--   * The once is per conversation, kind and topic version, not per
--     conversation.
--
-- Numbered V119: V116 is the highest applied in production; V117 and V118
-- are the other parts of ADR-079 landing alongside, and V120 indexes what the
-- unrecorded-words check reads on every sync.

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_subject;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_subject CHECK (
    (kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'TRANSACTION_PATTERNS') AND experience_id IS NOT NULL)
    OR (kind = 'FACETS' AND experience_id IS NOT NULL AND input->>'facets' ~ '^[a-z-]+(,[a-z-]+)*$')
    OR (kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'TRANSACTION_PATTERNS') AND experience_id IS NULL
        AND trigger = 'AUTOMATIC' AND area_code IS NOT NULL AND input->>'sessionRef' ~ '^SES-[0-9]{8}$')
    OR (kind = 'MANUFACTURE' AND area_code IS NOT NULL AND input IS NOT NULL)
    OR (kind = 'PAIN_WEIGHT' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'painRef' ~ '^PAIN-[0-9]{8}$' AND input->>'painVersion' ~ '^[0-9]+$'));

-- One ask of each kind about the conversation per topic it is on.
DROP INDEX ux_enrichment_conversation_once;
CREATE UNIQUE INDEX ux_enrichment_conversation_once ON enrichment_request (
    (input->>'sessionRef'), kind, (coalesce(input->>'topicVersion', '1')))
    WHERE kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'TRANSACTION_PATTERNS') AND experience_id IS NULL
      AND trigger = 'AUTOMATIC' AND retry_of IS NULL;

COMMENT ON COLUMN enrichment_request.input IS
    'MANUFACTURE: the idea. PAIN_WEIGHT: {painRef, painVersion}. FACETS: {facets, sessionRef, topicVersion}. A '
    'background request (ADR-053 amendment 3): sessionRef, the conversation that caused it, and topicVersion, the '
    'topic it was asked under (ADR-079; absent before V119, meaning the opening topic); about no experience, also '
    '{area, purpose} on the opening topic or {area, subject} on a later one: agent-written, or the topic''s short '
    'subject, never the person''s turns.';
