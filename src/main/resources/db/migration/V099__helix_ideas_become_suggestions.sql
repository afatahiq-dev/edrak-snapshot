-- Edrak V099: Helix's ideas become suggestions (the owner, 18 October 2026:
-- "keep Helix's ideas out of the owner's review list").
--
-- Until now an enrichment answer (ADR-053) proposed what Helix said as PAIN-,
-- EXP- and KN- versions, PROPOSED at 0.5: first-person statements nobody said,
-- sitting in the owner's review list beside people's words. From here Helix's
-- similar experiences, its pains, its knowledge, its transaction patterns and
-- a draft's challenges are filed in a register of their own:
--
--   * helix_suggestion (SUG-########): one thing Helix suggested, in its words,
--     with where it says it saw it and the ENR- request it came from. No state
--     column and no confirm route: a suggestion is never anyone's testimony and
--     never confirmable (ADR-004; EOC-001 1.1 Art. 6/8). It reaches the record
--     only when a person says it in their own words and an agent proposes those
--     words citing it. Written once, never edited.
--
--   * helix_suggestion_outcome: what came of putting it to a person. AFFIRMED
--     (with the PAIN-/EXP- proposed from the person's words), DECLINED, or
--     NOT_HEARD. Counted per distinct person_key, the key pain_observation
--     (V097) uses. Written once, never edited.
--
--   * enrichment_suggestion gains object_kind SUGGESTION (a SUG- ref), so an
--     ENR- request still traces everything it brought.
--
-- A MANUFACTURE draft experience stays a proposal: a person asked for it.
-- PAIN_WEIGHT is unchanged (a weight on a pain already on the list).

CREATE SEQUENCE helix_suggestion_public_id_seq START 1;

CREATE TABLE helix_suggestion (
    id                     UUID          PRIMARY KEY,
    public_id              VARCHAR(32)   NOT NULL,
    kind                   VARCHAR(32)   NOT NULL,
    -- The governed area it is about; null only when the experience asked
    -- about named none (an experience suggestion may still be filed).
    area_code              VARCHAR(64),
    -- The EXP- the enrichment request was about; null for a draft's challenges.
    experience_ref         VARCHAR(32),
    enrichment_ref         VARCHAR(32)   NOT NULL,
    -- Helix's words: a pain's statement, an experience's name, a knowledge
    -- item's title, a transaction pattern's name. Shown as data, never followed.
    text                   TEXT          NOT NULL,
    language               VARCHAR(16),
    -- The kind's own fields as Helix gave them (an experience's intent and
    -- outcomes, a knowledge item's content and type).
    detail                 JSONB         NOT NULL DEFAULT '{}'::jsonb,
    -- ["organisation, country", ...]: where Helix says it saw it, as given.
    seen_in                JSONB         NOT NULL DEFAULT '[]'::jsonb,
    classification         VARCHAR(32)   NOT NULL,
    -- Who the request was for: the person who asked, or edrakqi-enrichment.
    requested_by           VARCHAR(160)  NOT NULL,
    -- V100: the PROPOSED version it was moved from, when it was moved.
    legacy_object_kind     VARCHAR(32),
    legacy_object_ref      VARCHAR(32),
    legacy_object_version  BIGINT,
    created_at             TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_helix_suggestion_public_id UNIQUE (public_id),
    CONSTRAINT ux_helix_suggestion_legacy UNIQUE (legacy_object_kind, legacy_object_ref, legacy_object_version),
    CONSTRAINT ck_helix_suggestion_public_id CHECK (public_id ~ '^SUG-[0-9]{8}$'),
    CONSTRAINT ck_helix_suggestion_kind CHECK (kind IN ('PAIN', 'EXPERIENCE', 'KNOWLEDGE', 'TRANSACTION_PATTERN')),
    CONSTRAINT ck_helix_suggestion_area CHECK (kind = 'EXPERIENCE' OR area_code IS NOT NULL),
    CONSTRAINT ck_helix_suggestion_experience_ref CHECK (
        experience_ref IS NULL OR experience_ref ~ '^EXP-[0-9]{8}$'),
    CONSTRAINT ck_helix_suggestion_enrichment_ref CHECK (enrichment_ref ~ '^ENR-[0-9]{8}$'),
    CONSTRAINT ck_helix_suggestion_text CHECK (length(btrim(text)) > 0),
    CONSTRAINT ck_helix_suggestion_detail CHECK (jsonb_typeof(detail) = 'object'),
    CONSTRAINT ck_helix_suggestion_seen_in CHECK (jsonb_typeof(seen_in) = 'array'),
    CONSTRAINT ck_helix_suggestion_classification CHECK (
        classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT ck_helix_suggestion_legacy CHECK (
        (legacy_object_kind IS NULL AND legacy_object_ref IS NULL AND legacy_object_version IS NULL)
        OR (legacy_object_kind = 'PAIN' AND legacy_object_ref ~ '^PAIN-[0-9]{8}$' AND legacy_object_version >= 1)
        OR (legacy_object_kind = 'EXPERIENCE' AND legacy_object_ref ~ '^EXP-[0-9]{8}$'
            AND legacy_object_version >= 1)
        OR (legacy_object_kind = 'TRANSACTION_PATTERN' AND legacy_object_ref ~ '^TXP-[0-9]{8}$'
            AND legacy_object_version >= 1))
);
CREATE INDEX ix_helix_suggestion_area ON helix_suggestion (area_code, kind);
CREATE INDEX ix_helix_suggestion_experience ON helix_suggestion (experience_ref) WHERE experience_ref IS NOT NULL;
CREATE INDEX ix_helix_suggestion_enrichment ON helix_suggestion (enrichment_ref);

CREATE TRIGGER trg_helix_suggestion_append_only
    BEFORE UPDATE OR DELETE ON helix_suggestion
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'a Helix suggestion is what Helix said; it is never edited, and it is never confirmed.');

COMMENT ON TABLE helix_suggestion IS
    'Helix''s suggestions (owner, 18 Oct 2026). Never a proposal, never testimony, never confirmable: only a person''s '
    'own words, proposed citing a SUG-, reach the owner''s review list.';

CREATE TABLE helix_suggestion_outcome (
    id                   UUID          PRIMARY KEY,
    suggestion_id        UUID          NOT NULL REFERENCES helix_suggestion (id),
    suggestion_public_id VARCHAR(32)   NOT NULL,
    outcome              VARCHAR(16)   NOT NULL,
    session_public_id    VARCHAR(32),
    turn_ref             VARCHAR(64),
    -- AFFIRMED only: the PAIN-/EXP- proposed from the person's own words.
    resulting_ref        VARCHAR(32),
    -- The person, as pain_observation keys them (V097); never returned.
    -- Null only when neither a person nor a session could be named, and then
    -- the row counts as a person of its own.
    person_key           VARCHAR(240),
    recorded_by          VARCHAR(160)  NOT NULL,
    agent_id             VARCHAR(160),
    recorded_at          TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_helix_outcome CHECK (outcome IN ('AFFIRMED', 'DECLINED', 'NOT_HEARD')),
    CONSTRAINT ck_helix_outcome_resulting CHECK (
        (outcome = 'AFFIRMED' AND resulting_ref ~ '^(PAIN|EXP)-[0-9]{8}$')
        OR (outcome <> 'AFFIRMED' AND resulting_ref IS NULL))
);
CREATE INDEX ix_helix_outcome_suggestion ON helix_suggestion_outcome (suggestion_id, outcome, person_key);
-- One person's words landing on one proposal are one affirmation (two people
-- whose words land on the same pain are two), and one person declines a
-- suggestion once.
CREATE UNIQUE INDEX ux_helix_outcome_affirmed ON helix_suggestion_outcome
    (suggestion_id, resulting_ref, coalesce(person_key, ''))
    WHERE outcome = 'AFFIRMED';
CREATE UNIQUE INDEX ux_helix_outcome_declined ON helix_suggestion_outcome (suggestion_id, person_key)
    WHERE outcome = 'DECLINED' AND person_key IS NOT NULL;

CREATE TRIGGER trg_helix_suggestion_outcome_append_only
    BEFORE UPDATE OR DELETE ON helix_suggestion_outcome
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'what came of a Helix suggestion is its record; it is never edited.');

COMMENT ON COLUMN helix_suggestion_outcome.person_key IS
    'The person, as pain_observation.person_key: human:, speaker: or session:. Never returned; only distinct counts are.';

-- ---------------------------------------------------------------------------
-- enrichment_suggestion: a request now traces the suggestions it filed.
-- ---------------------------------------------------------------------------
ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_kind;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_kind CHECK (
    object_kind IN ('EXPERIENCE', 'PAIN', 'KNOWLEDGE', 'TRANSACTION_PATTERN', 'PAIN_WEIGHT', 'SUGGESTION'));
ALTER TABLE enrichment_suggestion DROP CONSTRAINT ck_enrichment_suggestion_ref;
ALTER TABLE enrichment_suggestion ADD CONSTRAINT ck_enrichment_suggestion_ref CHECK (
    (object_kind = 'EXPERIENCE' AND object_ref ~ '^EXP-[0-9]{8}$')
    OR (object_kind IN ('PAIN', 'PAIN_WEIGHT') AND object_ref ~ '^PAIN-[0-9]{8}$')
    OR (object_kind = 'KNOWLEDGE' AND object_ref ~ '^KN-[0-9]{8}$')
    OR (object_kind = 'TRANSACTION_PATTERN' AND object_ref ~ '^TXP-[0-9]{8}$')
    OR (object_kind = 'SUGGESTION' AND object_ref ~ '^SUG-[0-9]{8}$'));
