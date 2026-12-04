-- Edrak V145: the shadow compares who decided with who would have (ADR-095 §5, Phase 2).
--
-- "For two weeks EdrakQi computes who would decide each item next to who did." Two tables, both written after a
-- decision commits and never part of it, and neither read by anything that allows or refuses a decision. Nothing in
-- Phase 2 changes who decides on production: these are the record the owner and Architecture read before Phase 3 and
-- Phase 4 are asked for.
--
--   1. authority_shadow_comparison: one row per confirm or reject in validation_record. Who decided (the record's
--      own decided_by and decided_by_function), and who the authority map, version 2, says would have: the area's
--      named experts, a function, or a capability class, and the fallback that decides while none of those is there.
--      The outcome is MATCH, MISMATCH, NOT_COVERED (map v2 is readable but does not cover the item) or NO_MAP (no
--      map v2 was readable when the decision was compared), and a mismatch says why in a sentence.
--
--   2. authority_shadow_capability_verdict: a capability's verdict on one facet of one experience version, set
--      beside the fallback function's verdict on the same facet of the same version (ADR-095 §6.2, qualification).
--      Both live in aspect_confirmation (ADR-068, V087): confirmed_by_kind CAPABILITY or FALLBACK. Today the two
--      paths exclude each other (the fallback does not act while a capability is bound) and production has no
--      capability bound, so a pairing is recorded whenever both sides exist on the record, and an unpaired capability
--      verdict is kept for its refusal: ruling 5, which is proposed and not approved, is labelled on it as what would
--      have happened. A verdict that cannot be traced to its requirement, its evidence, the map version and the
--      capability's model or rule version is void and is never counted toward qualification.

-- ---------------------------------------------------------------------------
-- 1. Who decided, and who map v2 says would have
-- ---------------------------------------------------------------------------

CREATE TABLE authority_shadow_comparison (
    id                     UUID          PRIMARY KEY,
    validation_record_id   UUID          NOT NULL REFERENCES validation_record (id),
    object_type            VARCHAR(32)   NOT NULL,
    object_id              UUID          NOT NULL,
    -- From the object's own tables, or the decision's own audit row; null when none names it.
    object_public_id       VARCHAR(32),
    object_version         BIGINT,
    -- The areas (domain codes) the item belongs to, as its own record holds them; empty when it has none.
    area_codes             TEXT[]        NOT NULL DEFAULT '{}',
    -- The facet when the item is a facet's evidence (ADR-068); null otherwise.
    facet_code             VARCHAR(64),
    -- What map v2 said; all null on NOT_COVERED and NO_MAP.
    perspective            VARCHAR(64),
    map_ref                VARCHAR(48),
    form                   VARCHAR(16),
    expected_holder_kind   VARCHAR(32),
    expected_holders       TEXT[],
    fallback_holders       TEXT[],
    fell_back              BOOLEAN,
    mandatory              BOOLEAN       NOT NULL DEFAULT false,
    ruling_status          VARCHAR(16),
    ruling_ref             VARCHAR(64),
    -- What the validation record says.
    decided_by             VARCHAR(160)  NOT NULL,
    decided_by_function    VARCHAR(64),
    actor_type             VARCHAR(32),
    decision               VARCHAR(16)   NOT NULL,
    outcome                VARCHAR(16)   NOT NULL,
    mismatch_reason        TEXT,
    decided_at             TIMESTAMPTZ   NOT NULL,
    recorded_at            TIMESTAMPTZ   NOT NULL,
    correlation_id         VARCHAR(64),
    CONSTRAINT ux_authority_shadow_comparison_validation UNIQUE (validation_record_id),
    CONSTRAINT ck_authority_shadow_comparison_decision CHECK (decision IN ('CONFIRMED', 'REJECTED')),
    CONSTRAINT ck_authority_shadow_comparison_outcome
        CHECK (outcome IN ('MATCH', 'MISMATCH', 'NOT_COVERED', 'NO_MAP')),
    CONSTRAINT ck_authority_shadow_comparison_holder_kind
        CHECK (expected_holder_kind IS NULL OR expected_holder_kind IN ('AREA_EXPERT', 'FUNCTION', 'CAPABILITY_CLASS')),
    CONSTRAINT ck_authority_shadow_comparison_form CHECK (form IS NULL OR form IN ('KNOWLEDGE', 'DECISION')),
    CONSTRAINT ck_authority_shadow_comparison_ruling
        CHECK (ruling_status IS NULL OR ruling_status IN ('APPROVED', 'PROPOSED_RULING')),
    -- A mismatch always says why; nothing else carries a reason.
    CONSTRAINT ck_authority_shadow_comparison_reason
        CHECK ((outcome = 'MISMATCH') = (mismatch_reason IS NOT NULL)),
    -- Covered means map v2 named a perspective; not covered means it named none.
    CONSTRAINT ck_authority_shadow_comparison_covered
        CHECK ((outcome IN ('MATCH', 'MISMATCH')) = (perspective IS NOT NULL))
);

CREATE INDEX ix_authority_shadow_comparison_decided ON authority_shadow_comparison (decided_at DESC);
CREATE INDEX ix_authority_shadow_comparison_perspective
    ON authority_shadow_comparison (perspective, decided_at DESC);
CREATE INDEX ix_authority_shadow_comparison_outcome ON authority_shadow_comparison (outcome, decided_at DESC);
CREATE INDEX ix_authority_shadow_comparison_areas ON authority_shadow_comparison USING GIN (area_codes);

COMMENT ON TABLE authority_shadow_comparison IS
    'ADR-095 Phase 2: who decided each confirm or reject, next to who authority map v2 says would have. Shadow only: nothing reads it to allow or refuse anything.';
COMMENT ON COLUMN authority_shadow_comparison.fell_back IS
    'Map v2 names no primary holder for the item (no expert named, no capability bound): its fallback would decide.';
COMMENT ON COLUMN authority_shadow_comparison.ruling_status IS
    'PROPOSED_RULING when the map entry rests on a ruling Architecture has not approved (ADR-095 ruling 7).';

-- ---------------------------------------------------------------------------
-- 2. A capability's verdict beside the fallback function's
-- ---------------------------------------------------------------------------

CREATE TABLE authority_shadow_capability_verdict (
    id                        UUID          PRIMARY KEY,
    -- The capability's verdict (aspect_confirmation, confirmed_by_kind CAPABILITY): one row each.
    capability_confirmation_id UUID         NOT NULL REFERENCES aspect_confirmation (id),
    -- The fallback function's latest verdict on the same facet of the same experience version; null while none exists.
    fallback_confirmation_id  UUID          REFERENCES aspect_confirmation (id),
    capability_class          VARCHAR(64)   NOT NULL,
    capability_registry_id    VARCHAR(160)  NOT NULL,
    -- The capability's model or rule version (capability_reference.registry_version) when it gave the verdict.
    capability_version        VARCHAR(64),
    facet_code                VARCHAR(64)   NOT NULL,
    mandatory                 BOOLEAN       NOT NULL DEFAULT false,
    experience_public_id      VARCHAR(32)   NOT NULL,
    -- The experience's newest version when the capability gave its verdict; null when none was on the record.
    experience_version        BIGINT,
    knowledge_public_id       VARCHAR(32)   NOT NULL,
    knowledge_version         BIGINT        NOT NULL,
    map_ref                   VARCHAR(64),
    capability_verdict        VARCHAR(16)   NOT NULL,
    fallback_verdict          VARCHAR(16),
    -- Null while unpaired.
    agrees                    BOOLEAN,
    traceable                 BOOLEAN       NOT NULL,
    void_reason               TEXT,
    capability_refused        BOOLEAN       NOT NULL,
    -- ADR-095 ruling 5, proposed and not approved: what it would have done with this refusal. Null on a confirmation.
    proposed_effect           TEXT,
    proposed_ruling_status    VARCHAR(16),
    proposed_ruling_ref       VARCHAR(64),
    decided_at                TIMESTAMPTZ   NOT NULL,
    recorded_at               TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_authority_shadow_capability_verdict UNIQUE (capability_confirmation_id),
    CONSTRAINT ck_authority_shadow_capability_verdict_capability
        CHECK (capability_verdict IN ('CONFIRMED', 'REJECTED')),
    CONSTRAINT ck_authority_shadow_capability_verdict_fallback
        CHECK (fallback_verdict IS NULL OR fallback_verdict IN ('CONFIRMED', 'REJECTED')),
    CONSTRAINT ck_authority_shadow_capability_verdict_paired
        CHECK ((fallback_confirmation_id IS NULL) = (fallback_verdict IS NULL)
               AND (fallback_verdict IS NULL) = (agrees IS NULL)),
    CONSTRAINT ck_authority_shadow_capability_verdict_void CHECK (traceable = (void_reason IS NULL)),
    CONSTRAINT ck_authority_shadow_capability_verdict_refused
        CHECK (capability_refused = (capability_verdict = 'REJECTED')),
    CONSTRAINT ck_authority_shadow_capability_verdict_ruling
        CHECK (capability_refused = (proposed_ruling_ref IS NOT NULL)
               AND (proposed_ruling_status IS NULL OR proposed_ruling_status = 'PROPOSED_RULING'))
);

CREATE INDEX ix_authority_shadow_capability_verdict_class
    ON authority_shadow_capability_verdict (capability_class, capability_registry_id, facet_code, decided_at DESC);
CREATE INDEX ix_authority_shadow_capability_verdict_experience
    ON authority_shadow_capability_verdict (experience_public_id, facet_code);

COMMENT ON TABLE authority_shadow_capability_verdict IS
    'ADR-095 §6.2: a capability''s verdict beside the fallback function''s on the same facet of the same experience version, toward qualification. Recorded only; a capability stays an advisor.';
COMMENT ON COLUMN authority_shadow_capability_verdict.traceable IS
    'Requirement, evidence, map version and model or rule version are all on the record. Otherwise the verdict is void and never counts.';
