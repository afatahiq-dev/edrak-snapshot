-- Edrak V147: a confirmed pain may be contested, and a person rules which pain is core (ADR-090 amendment 2;
-- ADR-095 §3, §6.3).
--
-- Architecture's implementation audit (2 November 2026), gate "no contested knowledge treated as confirmed truth":
-- FAIL for pains. A pain had no CONTESTED state and nothing like knowledge's CONTRADICTS (ADR-038); PAIN-00000061
-- stood CONFIRMED while Helix's weighing said it was not core (ENR-00000021); and which pain was core was decided by
-- Helix's view first, an outside advisor at 0.5 (ADR-053: Helix advises, never decides; ADR-095 §1: knowledge
-- authority decides which pains are core).
--
--   1. pain_contest: one contradiction of a confirmed pain version, by Helix (its weighing said the pain is not real
--      or not core) or by a person (a peer or an expert, never an agent). It stays OPEN until a person answers it:
--      UPHELD (the pain stands; the resolution is the expert's answer), OVERTURNED (the contest wins; the pain is not
--      changed by this, a person then rejects or supersedes it through the ordinary path) or WITHDRAWN (by the
--      person who raised it). A later weighing never closes it. At most one OPEN contest from Helix per pain version,
--      and one contest per weighing (ENR-), so opening one is idempotent and an answered one is not reopened from the
--      same weighing.
--
--   2. pain_core_ruling: a person with authority over the pain's area rules it core or not core, with a reason. The
--      latest live ruling counts; a new one supersedes it. CorePain reads it before Helix's view.
--
-- Whether a contested pain is kept out of the core choice is not decided here: ADR-095 ruling 3 (contested knowledge)
-- is pending with Architecture, so that effect is behind edrak.pain.contested.exclude-from-core, default false.

CREATE SEQUENCE pain_contest_public_id_seq START 1;
CREATE SEQUENCE pain_core_ruling_public_id_seq START 1;

CREATE TABLE pain_contest (
    id                  UUID          PRIMARY KEY,
    public_id           VARCHAR(32)   NOT NULL,
    pain_id             UUID          NOT NULL REFERENCES pain (id),
    pain_public_id      VARCHAR(32)   NOT NULL,
    -- The confirmed version contested.
    pain_version        BIGINT        NOT NULL,
    source              VARCHAR(16)   NOT NULL,
    -- The person's subject, or 'helix'.
    raised_by           VARCHAR(160)  NOT NULL,
    raised_by_function  VARCHAR(64),
    -- The weighing (ENR-) a Helix contest rests on; null for a person's.
    enrichment_ref      VARCHAR(32),
    -- Helix's: said from its weighing's own fields. A person's: their words.
    reason              TEXT          NOT NULL,
    -- References the contest rests on (ENR-, SES-, KN-, URLs …), never copies.
    evidence            JSONB         NOT NULL DEFAULT '[]'::jsonb,
    state               VARCHAR(16)   NOT NULL DEFAULT 'OPEN',
    resolved_by         VARCHAR(160),
    resolved_by_function VARCHAR(64),
    resolved_at         TIMESTAMPTZ,
    resolution          TEXT,
    opened_at           TIMESTAMPTZ   NOT NULL,
    correlation_id      VARCHAR(64),
    CONSTRAINT ux_pain_contest_public_id UNIQUE (public_id),
    CONSTRAINT ck_pain_contest_public_id CHECK (public_id ~ '^PCT-[0-9]{8}$'),
    CONSTRAINT ck_pain_contest_source CHECK (source IN ('HELIX', 'PERSON')),
    CONSTRAINT ck_pain_contest_helix_weighing CHECK (source <> 'HELIX' OR enrichment_ref IS NOT NULL),
    CONSTRAINT ck_pain_contest_reason CHECK (length(btrim(reason)) > 0),
    CONSTRAINT ck_pain_contest_evidence CHECK (jsonb_typeof(evidence) = 'array'),
    CONSTRAINT ck_pain_contest_state CHECK (state IN ('OPEN', 'UPHELD', 'OVERTURNED', 'WITHDRAWN')),
    CONSTRAINT ck_pain_contest_resolved CHECK (
        (state = 'OPEN' AND resolved_by IS NULL AND resolved_at IS NULL AND resolution IS NULL)
        OR (state <> 'OPEN' AND resolved_by IS NOT NULL AND resolved_at IS NOT NULL
            AND resolution IS NOT NULL AND length(btrim(resolution)) > 0))
);
CREATE UNIQUE INDEX ux_pain_contest_open_helix ON pain_contest (pain_id, pain_version)
    WHERE source = 'HELIX' AND state = 'OPEN';
CREATE UNIQUE INDEX ux_pain_contest_helix_weighing ON pain_contest (pain_id, enrichment_ref)
    WHERE source = 'HELIX';
CREATE INDEX ix_pain_contest_pain ON pain_contest (pain_public_id, state);

CREATE TABLE pain_core_ruling (
    id                  UUID          PRIMARY KEY,
    public_id           VARCHAR(32)   NOT NULL,
    pain_id             UUID          NOT NULL REFERENCES pain (id),
    pain_public_id      VARCHAR(32)   NOT NULL,
    -- The confirmed version ruled on.
    pain_version        BIGINT        NOT NULL,
    core                BOOLEAN       NOT NULL,
    reason              TEXT          NOT NULL,
    ruled_by            VARCHAR(160)  NOT NULL,
    ruled_by_function   VARCHAR(64),
    ruled_at            TIMESTAMPTZ   NOT NULL,
    superseded_at       TIMESTAMPTZ,
    superseded_by       VARCHAR(32),
    correlation_id      VARCHAR(64),
    CONSTRAINT ux_pain_core_ruling_public_id UNIQUE (public_id),
    CONSTRAINT ck_pain_core_ruling_public_id CHECK (public_id ~ '^PCR-[0-9]{8}$'),
    CONSTRAINT ck_pain_core_ruling_reason CHECK (length(btrim(reason)) > 0),
    CONSTRAINT ck_pain_core_ruling_superseded CHECK ((superseded_at IS NULL) = (superseded_by IS NULL))
);
CREATE UNIQUE INDEX ux_pain_core_ruling_live ON pain_core_ruling (pain_id) WHERE superseded_at IS NULL;
CREATE INDEX ix_pain_core_ruling_pain ON pain_core_ruling (pain_public_id) WHERE superseded_at IS NULL;
