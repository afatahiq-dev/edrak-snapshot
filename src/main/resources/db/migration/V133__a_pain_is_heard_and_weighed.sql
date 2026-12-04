-- Edrak V133: a pain is heard from a person and weighed by Helix (ADR-090; owner, 27 October 2026).
--
-- Stage 1, who was heard.
--
--   * pain_observation gains two key sources between SPEAKER and SESSION:
--       SESSION_SPEAKER  the person's turns that name a speaker all name the same one (a linked sub or a
--                        channel pseudonym, never an agent's own reference): 'speaker:' || ref, as SPEAKER;
--       EXPERT_KEY       a directed session's expert key, when no speaker is named: 'key:' || expert_key.
--     A row keyed SESSION is upgraded when the speaker arrives later (TurnsRecorded), so the index below.
--     SESSION still counts as nobody (finding 11 of the manufacturing audit; owner, 27 October 2026).
--
--   * edrak_session_speaker / edrak_expert_person: one resolution of an expert to a person, used by every query
--     that counts experts (PainCarriedForward, DemandLedger), in the namespace customers are counted in:
--     the speaker the cited words name, else the session's single speaker, else 'key:' || expert_key, else
--     'session:' || SES-. Before this a business agent's expert was 'key:' || person_key, i.e. 'key:speaker:…',
--     and so never the same person as the customer or the directed-session expert they also were.
--
-- Stage 2, weighed.
--
--   * A pain is weighed again on a basis (input->>'basis'): NEW (not on the list; every row before this),
--     CONFIRMED (a person confirmed it), CATCHUP (the hourly catch-up of confirmed pains never weighed with the
--     world view) and DEMAND:n (the people who met it at least doubled, by n). At most one automatic first ask per
--     pain version and basis: ux_enrichment_pain_weight_once is replaced.
--
--   * PAIN_RANK: Helix orders up to ten confirmed pains competing for one experience (or one area) into a total
--     order with forced tiers. Each pain's place is kept as an enrichment_suggestion of object_kind PAIN_RANK,
--     weight {rank, of, tier, cohort, cohortHash, state PROPOSED, confidence 0.5}: an outside agent's advice,
--     never ISC's knowledge. One automatic ask per cohort (its hash).

-- ---------------------------------------------------------------------------
-- pain_observation
-- ---------------------------------------------------------------------------
ALTER TABLE pain_observation DROP CONSTRAINT ck_pain_observation_key_source;
ALTER TABLE pain_observation ADD CONSTRAINT ck_pain_observation_key_source CHECK (
    person_key_source IN ('ACTING_FOR', 'SPEAKER', 'SESSION_SPEAKER', 'EXPERT_KEY', 'SESSION'));
CREATE INDEX ix_pain_observation_session_source ON pain_observation (session_public_id, person_key_source);

COMMENT ON COLUMN pain_observation.person_key IS
  'The observed person: human:<acting_for_id>, speaker:<speaker_principal_ref>, key:<expert_key> or session:<SES->. '
  'Never returned; only distinct counts are. A session: key counts as nobody, and is upgraded when the speaker '
  'arrives (ADR-090).';

-- ---------------------------------------------------------------------------
-- One person, however the expert was heard
-- ---------------------------------------------------------------------------

-- Whether a reference is never a person in the session: its agent id or credential subject, or a reference an AGENT
-- turn carries, all compared trimmed. PainObservations.notPersons is its Java twin.
CREATE OR REPLACE FUNCTION edrak_session_not_person(p_session VARCHAR, p_ref VARCHAR) RETURNS BOOLEAN
    LANGUAGE sql STABLE AS $$
    SELECT EXISTS (SELECT 1 FROM agent_session a WHERE a.public_id = p_session
                   AND btrim(p_ref) IN (btrim(coalesce(a.agent_id, '')), btrim(coalesce(a.subject, ''))))
        OR EXISTS (SELECT 1 FROM agent_session_turn t JOIN agent_session a ON a.id = t.session_id
                   WHERE a.public_id = p_session AND t.role = 'AGENT'
                     AND btrim(t.speaker_principal_ref) = btrim(p_ref))
$$;

-- The session's one speaker, or null (ELCP §3: one interview session is one person): the person's statement turns
-- (HUMAN, not composed by EdrakQi) that name a speaker all name the same one, at least one does, none names the
-- session's agent or credential subject or a reference an AGENT turn carries, and every first-hand statement turn
-- names it. A relayed turn naming none does not name another. PainObservations.sessionSpeaker is its Java twin;
-- every reference is compared trimmed, as there.
CREATE OR REPLACE FUNCTION edrak_session_speaker(p_session VARCHAR) RETURNS VARCHAR
    LANGUAGE sql STABLE AS $$
    WITH s AS (
        SELECT id FROM agent_session WHERE public_id = p_session
    ), statements AS (
        SELECT nullif(btrim(t.speaker_principal_ref), '') AS ref, t.first_hand
        FROM agent_session_turn t JOIN s ON t.session_id = s.id
        WHERE t.role = 'HUMAN' AND t.composed_by IS NULL
    ), named AS (
        SELECT st.ref, edrak_session_not_person(p_session, st.ref) AS agent
        FROM statements st WHERE st.ref IS NOT NULL
    )
    SELECT CASE WHEN NOT EXISTS (SELECT 1 FROM statements WHERE ref IS NULL AND first_hand)
                 AND NOT EXISTS (SELECT 1 FROM named WHERE agent)
                 AND (SELECT count(DISTINCT ref) FROM named) = 1
           THEN (SELECT min(ref) FROM named) END
$$;

-- The expert as a person: the person the cited words name (human:, or speaker: unless it is the session's agent's own
-- reference, which PainObservations.speaker never takes for a person), else the session's single speaker, else the
-- directed session's expert key, else the session (which counts as nobody where people are counted).
CREATE OR REPLACE FUNCTION edrak_expert_person(p_session VARCHAR, p_expert_key VARCHAR, p_cited VARCHAR)
    RETURNS VARCHAR LANGUAGE sql STABLE AS $$
    SELECT CASE
        WHEN p_cited LIKE 'human:_%' THEN p_cited
        WHEN p_cited LIKE 'speaker:_%' AND NOT edrak_session_not_person(p_session, substr(p_cited, 9)) THEN p_cited
        WHEN edrak_session_speaker(p_session) IS NOT NULL THEN 'speaker:' || edrak_session_speaker(p_session)
        WHEN nullif(btrim(p_expert_key), '') IS NOT NULL THEN 'key:' || btrim(p_expert_key)
        ELSE 'session:' || p_session
    END
$$;

-- ---------------------------------------------------------------------------
-- enrichment_request: the basis of a weighing, and PAIN_RANK
-- ---------------------------------------------------------------------------
DROP INDEX ux_enrichment_pain_weight_once;
CREATE UNIQUE INDEX ux_enrichment_pain_weight_once ON enrichment_request (
    (input->>'painRef'), (input->>'painVersion'), (coalesce(input->>'basis', 'NEW')))
    WHERE kind = 'PAIN_WEIGHT' AND trigger = 'AUTOMATIC' AND retry_of IS NULL;

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_kind;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_kind CHECK (
    kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'MANUFACTURE', 'TRANSACTION_PATTERNS', 'PAIN_WEIGHT', 'FACETS',
             'PAIN_RANK'));

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_subject;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_subject CHECK (
    (kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'TRANSACTION_PATTERNS') AND experience_id IS NOT NULL)
    OR (kind = 'FACETS' AND experience_id IS NOT NULL AND input->>'facets' ~ '^[a-z-]+(,[a-z-]+)*$')
    OR (kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'TRANSACTION_PATTERNS') AND experience_id IS NULL
        AND trigger = 'AUTOMATIC' AND area_code IS NOT NULL AND input->>'sessionRef' ~ '^SES-[0-9]{8}$')
    OR (kind = 'MANUFACTURE' AND area_code IS NOT NULL AND input IS NOT NULL)
    OR (kind = 'PAIN_WEIGHT' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'painRef' ~ '^PAIN-[0-9]{8}$' AND input->>'painVersion' ~ '^[0-9]+$'
        AND (input->>'basis' IS NULL OR input->>'basis' ~ '^(NEW|CONFIRMED|CATCHUP|DEMAND:[0-9]+)$'))
    OR (kind = 'PAIN_RANK' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'cohortHash' ~ '^[0-9a-f]{64}$' AND jsonb_typeof(input->'pains') = 'array'
        AND jsonb_array_length(input->'pains') BETWEEN 2 AND 10));

CREATE UNIQUE INDEX ux_enrichment_pain_rank_once ON enrichment_request ((input->>'cohortHash'))
    WHERE kind = 'PAIN_RANK' AND trigger = 'AUTOMATIC' AND retry_of IS NULL;

-- ---------------------------------------------------------------------------
-- enrichment_suggestion: a pain's place in its cohort
-- ---------------------------------------------------------------------------
ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_kind;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_kind CHECK (
    object_kind IN ('EXPERIENCE', 'PAIN', 'KNOWLEDGE', 'TRANSACTION_PATTERN', 'PAIN_WEIGHT', 'SUGGESTION',
                    'PAIN_RANK'));
ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_ref;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_ref CHECK (
    (object_kind = 'EXPERIENCE' AND object_ref ~ '^EXP-[0-9]{8}$')
    OR (object_kind IN ('PAIN', 'PAIN_WEIGHT', 'PAIN_RANK') AND object_ref ~ '^PAIN-[0-9]{8}$')
    OR (object_kind = 'KNOWLEDGE' AND object_ref ~ '^KN-[0-9]{8}$')
    OR (object_kind = 'TRANSACTION_PATTERN' AND object_ref ~ '^TXP-[0-9]{8}$')
    OR (object_kind = 'SUGGESTION' AND object_ref ~ '^SUG-[0-9]{8}$'));
ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_weight;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_weight CHECK (
    (object_kind NOT IN ('PAIN_WEIGHT', 'PAIN_RANK') AND weight IS NULL)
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
        AND weight->>'cohortHash' ~ '^[0-9a-f]{64}$'));

COMMENT ON COLUMN enrichment_suggestion.weight IS
    'PAIN_WEIGHT: an outside agent''s weighing of a pain, with what the world says of it and the experiences built '
    'to solve it (ADR-053 amendment 2; ADR-090). PAIN_RANK: its place among the pains competing for one experience '
    'or area (ADR-090). PROPOSED at 0.5; never a confirmation.';
