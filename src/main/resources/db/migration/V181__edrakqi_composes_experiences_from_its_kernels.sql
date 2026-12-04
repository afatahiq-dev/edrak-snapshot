-- ADR-107 stage 1 (owner, 27 November 2026): EdrakQi composes each experience and its assembly from the confirmed
-- record around a core pain. What it composes is a proposal: origin COMPOSED, its reference the CMP- composition
-- that says what it was made from, what is still open and what EdrakQi's own checks found. Nothing here confirms.

-- 1. An experience version EdrakQi composed: origin COMPOSED, the CMP- as its reference, no confidence (it is not an
--    outside agent's view).
ALTER TABLE experience_version DROP CONSTRAINT ck_experience_origin;
ALTER TABLE experience_version ADD CONSTRAINT ck_experience_origin CHECK (
    origin IS NULL OR origin IN ('EXTERNAL_AGENT', 'SYSTEM', 'COMPOSED'));
ALTER TABLE experience_version DROP CONSTRAINT ck_experience_origin_ref;
ALTER TABLE experience_version ADD CONSTRAINT ck_experience_origin_ref CHECK (
    origin IS NULL
    OR (origin = 'EXTERNAL_AGENT' AND origin_ref ~ '^ENR-[0-9]{8}$')
    OR (origin = 'SYSTEM' AND origin_ref ~ '^NEG-[0-9]{8}$' AND confidence IS NULL)
    OR (origin = 'COMPOSED' AND origin_ref ~ '^CMP-[0-9]{8}$' AND confidence IS NULL));

-- 2. An assembly version carries where it came from too. Null is whoever proposed it, as every version before this.
ALTER TABLE assembly_version ADD COLUMN origin VARCHAR(32);
ALTER TABLE assembly_version ADD COLUMN origin_ref TEXT;
ALTER TABLE assembly_version ADD CONSTRAINT ck_assembly_origin CHECK (
    (origin IS NULL AND origin_ref IS NULL)
    OR (origin = 'COMPOSED' AND origin_ref ~ '^CMP-[0-9]{8}$'));

-- 3. The pains a composed design removes are tied to it by EdrakQi's composition (REMOVES, PROPOSED).
ALTER TABLE pain_relationship DROP CONSTRAINT ck_pain_relationship_origin;
ALTER TABLE pain_relationship ADD CONSTRAINT ck_pain_relationship_origin CHECK (
    origin IN ('CONVERSATION', 'AGENT_CONVERSATION', 'REVIEW', 'SEED', 'AGENT_REPORT', 'COMPOSITION'));

-- 4. The composition: one row each time EdrakQi composes for a core pain. The newest row of a core pain is where it
--    stands; the older ones are its history.
CREATE SEQUENCE experience_composition_seq START 1;

CREATE TABLE experience_composition (
    id                  UUID PRIMARY KEY,
    public_id           VARCHAR(12)  NOT NULL,
    core_pain_id        UUID         NOT NULL REFERENCES pain(id),
    core_pain_ref       VARCHAR(32)  NOT NULL,
    core_pain_version   BIGINT       NOT NULL,
    area_code           VARCHAR(64)  NOT NULL,
    -- As sensitive as the most sensitive pain or draft it is made of: a reader sees it only if cleared for that.
    classification      VARCHAR(32)  NOT NULL,
    state               VARCHAR(16)  NOT NULL,
    fingerprint         VARCHAR(64)  NOT NULL,
    cluster             JSONB        NOT NULL DEFAULT '[]'::jsonb,
    ingredients         JSONB        NOT NULL DEFAULT '{}'::jsonb,
    open_facets         JSONB        NOT NULL DEFAULT '[]'::jsonb,
    checks              JSONB        NOT NULL DEFAULT '{}'::jsonb,
    material            JSONB        NOT NULL DEFAULT '{}'::jsonb,
    experience_ref      VARCHAR(32),
    experience_version  BIGINT,
    assembly_ref        VARCHAR(32),
    assembly_version    BIGINT,
    occasion            VARCHAR(32)  NOT NULL,
    failure             TEXT,
    composed_by         VARCHAR(160) NOT NULL,
    composed_at         TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_experience_composition_public_id UNIQUE (public_id),
    CONSTRAINT ck_experience_composition_public_id CHECK (public_id ~ '^CMP-[0-9]{8}$'),
    -- COMPOSED: an experience version was proposed. OPEN: something its required fields need is missing, so nothing
    -- was proposed; open_facets says what. FAILED: composing threw; failure says why, and the next run tries again.
    CONSTRAINT ck_experience_composition_classification CHECK (
        classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT ck_experience_composition_state CHECK (state IN ('COMPOSED', 'OPEN', 'FAILED')),
    CONSTRAINT ck_experience_composition_composed CHECK (
        state <> 'COMPOSED' OR (experience_ref IS NOT NULL AND experience_version IS NOT NULL)),
    CONSTRAINT ck_experience_composition_failed CHECK (state <> 'FAILED' OR failure IS NOT NULL),
    CONSTRAINT ck_experience_composition_occasion CHECK (occasion IN ('SWEEP', 'BACKLOG', 'ON_DEMAND'))
);

CREATE INDEX ix_experience_composition_core ON experience_composition (core_pain_id, composed_at DESC);
CREATE INDEX ix_experience_composition_recent ON experience_composition (composed_at DESC);
CREATE INDEX ix_experience_composition_state ON experience_composition (state, composed_at DESC);
