-- Edrak V086: capabilities approve their aspects; the map, the bindings and
-- higher management's vision are governed (ADR-068; the owner, 16 October 2026).
--
-- Three things are held here, and none of them changes behaviour by itself:
-- every reader of them is behind edrak.capability-authority.enabled (default
-- false).
--
--   1. The authority map. For each readiness aspect (an ECD-001 facet), the
--      capability class that approves it, and the function that approves it
--      when no capability of that class is bound. Versioned and governed:
--      anyone who may propose proposes a version; a person holding root
--      authority (the KNOWLEDGE_OFFICE wildcard) confirms or rejects it; agents
--      never. Exactly one version is CONFIRMED at a time, and only that one is
--      ever read. The owner's draft defaults are seeded below as a PROPOSED
--      version 1, so until a person confirms it the map names no authority.
--
--   2. Capability class bindings. A capability may declare a class when it
--      registers (capability_reference.declared_class). A declaration is
--      evidence, never authority: it opens a PROPOSED binding, and the binding
--      counts only once a person whose function is the class's fallback in the
--      confirmed map (or root authority) confirms it.
--
--   3. Vision statements. A third constitution scope, 'vision': higher
--      management's statements, each applying to named areas (domain codes) or
--      to all ('*'). Confirming one takes a CONFIRM grant over the 'vision'
--      authority domain, granted to an executive function through
--      /api/v1/authority. No grant is seeded here. Like 'constitution' and
--      'operating', 'vision' is an authority domain that exists by the grants
--      made over it; neither of those was ever registered as a knowledge_domain
--      (V073 registered nothing), and 'vision' follows them.

-- ---------------------------------------------------------------------------
-- 1. The authority map
-- ---------------------------------------------------------------------------

CREATE SEQUENCE aspect_authority_map_public_id_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE aspect_authority_map (
    id          UUID         PRIMARY KEY,
    public_id   VARCHAR(32)  NOT NULL,
    created_by  VARCHAR(160) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_aspect_authority_map_public_id UNIQUE (public_id),
    CONSTRAINT ck_aspect_authority_map_public_id CHECK (public_id ~ '^AMAP-[0-9]{8}$')
);

CREATE TABLE aspect_authority_map_version (
    id               UUID         PRIMARY KEY,
    map_id           UUID         NOT NULL REFERENCES aspect_authority_map (id),
    version          BIGINT       NOT NULL,
    state            VARCHAR(16)  NOT NULL,
    note             TEXT,
    proposed_by      VARCHAR(160) NOT NULL,
    proposed_at      TIMESTAMPTZ  NOT NULL,
    confirmed_by     VARCHAR(160),
    confirmed_at     TIMESTAMPTZ,
    rejected_by      VARCHAR(160),
    rejected_at      TIMESTAMPTZ,
    superseded_at    TIMESTAMPTZ,
    decision_reason  TEXT,
    record_version   BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_aspect_authority_map_version UNIQUE (map_id, version),
    CONSTRAINT ck_aspect_authority_map_version_state
        CHECK (state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'REJECTED')),
    CONSTRAINT ck_aspect_authority_map_version_confirmed
        CHECK (state NOT IN ('CONFIRMED', 'SUPERSEDED') OR (confirmed_by IS NOT NULL AND confirmed_at IS NOT NULL)),
    CONSTRAINT ck_aspect_authority_map_version_rejected
        CHECK (state <> 'REJECTED' OR (rejected_by IS NOT NULL AND rejected_at IS NOT NULL))
);

-- Exactly one confirmed map in the whole system: two would let the order of two
-- rows decide who approves money-flow.
CREATE UNIQUE INDEX ux_aspect_authority_map_one_confirmed
    ON aspect_authority_map_version ((true)) WHERE state = 'CONFIRMED';

-- One row per facet per version. capability_class NULL means no capability
-- class approves the facet: people only (the fallback function). The
-- structural facets stay as they are today (read from the record's own
-- fields) and may not be mapped; 'capabilities' may.
CREATE TABLE aspect_authority_entry (
    version_id         UUID        NOT NULL REFERENCES aspect_authority_map_version (id),
    facet_code         VARCHAR(64) NOT NULL,
    capability_class   VARCHAR(64),
    fallback_function  VARCHAR(64) NOT NULL,
    CONSTRAINT pk_aspect_authority_entry PRIMARY KEY (version_id, facet_code),
    CONSTRAINT ck_aspect_authority_entry_not_structural
        CHECK (facet_code NOT IN ('pain', 'outcome', 'personas', 'journey', 'principles')),
    CONSTRAINT ck_aspect_authority_entry_class
        CHECK (capability_class IS NULL OR capability_class ~ '^[A-Z][A-Z0-9_]{0,63}$'),
    CONSTRAINT ck_aspect_authority_entry_fallback
        CHECK (fallback_function ~ '^[A-Z][A-Z0-9_]{0,63}$')
);

COMMENT ON TABLE aspect_authority_map_version IS
    'ADR-068: a version of the authority map. Only the single CONFIRMED version is read; a PROPOSED map names no authority.';
COMMENT ON COLUMN aspect_authority_entry.capability_class IS
    'The capability class that approves the facet; NULL means people only (the fallback function).';
COMMENT ON COLUMN aspect_authority_entry.fallback_function IS
    'The function that approves the facet when no capability of the class is bound; AREA means the function holding CONFIRM authority over the experience''s area.';

-- The owner's draft defaults (ADR-068), PROPOSED and not confirmed.
INSERT INTO aspect_authority_map (id, public_id, created_by, created_at)
VALUES ('0d3e8a52-8f1c-4c55-9a8e-068000000001',
        'AMAP-' || lpad(nextval('aspect_authority_map_public_id_seq')::text, 8, '0'),
        'migration:V086', now());

INSERT INTO aspect_authority_map_version (id, map_id, version, state, note, proposed_by, proposed_at)
VALUES ('0d3e8a52-8f1c-4c55-9a8e-068000000101', '0d3e8a52-8f1c-4c55-9a8e-068000000001', 1, 'PROPOSED',
        'The owner''s draft defaults (ADR-068). Proposed, not confirmed: a person with root authority confirms or amends it.',
        'migration:V086', now());

INSERT INTO aspect_authority_entry (version_id, facet_code, capability_class, fallback_function) VALUES
    ('0d3e8a52-8f1c-4c55-9a8e-068000000101', 'business-model', 'COMMERCIAL',           'COMMERCIAL'),
    ('0d3e8a52-8f1c-4c55-9a8e-068000000101', 'cost-owners',    'COMMERCIAL',           'COMMERCIAL'),
    ('0d3e8a52-8f1c-4c55-9a8e-068000000101', 'money-flow',     'FINANCE',              'FINANCE'),
    ('0d3e8a52-8f1c-4c55-9a8e-068000000101', 'trust',          'SECURITY',             'SECURITY'),
    ('0d3e8a52-8f1c-4c55-9a8e-068000000101', 'data-consent',   'SECURITY',             'SECURITY'),
    ('0d3e8a52-8f1c-4c55-9a8e-068000000101', 'dispute',        'RISK',                 'RISK'),
    ('0d3e8a52-8f1c-4c55-9a8e-068000000101', 'compliance',     'RISK',                 'RISK'),
    ('0d3e8a52-8f1c-4c55-9a8e-068000000101', 'operations',     'OPERATIONS',           'AREA'),
    ('0d3e8a52-8f1c-4c55-9a8e-068000000101', 'feedback',       'OPERATIONS',           'AREA'),
    ('0d3e8a52-8f1c-4c55-9a8e-068000000101', 'boundaries',     NULL,                   'AREA'),
    ('0d3e8a52-8f1c-4c55-9a8e-068000000101', 'capabilities',   'CAPABILITY_AUTHORITY', 'ARCHITECTURE');

-- ---------------------------------------------------------------------------
-- 2. Capability class bindings
-- ---------------------------------------------------------------------------

ALTER TABLE capability_reference ADD COLUMN declared_class VARCHAR(64);
ALTER TABLE capability_reference ADD CONSTRAINT ck_capability_reference_declared_class
    CHECK (declared_class IS NULL OR declared_class ~ '^[A-Z][A-Z0-9_]{0,63}$');

COMMENT ON COLUMN capability_reference.declared_class IS
    'ADR-068: the capability class the capability declared when it registered. Evidence, never authority: only a confirmed capability_class_binding counts.';

CREATE TABLE capability_class_binding (
    id                UUID         PRIMARY KEY,
    capability_id     UUID         NOT NULL REFERENCES capability_reference (id),
    registry_id       VARCHAR(160) NOT NULL,
    capability_class  VARCHAR(64)  NOT NULL,
    state             VARCHAR(16)  NOT NULL,
    proposed_by       VARCHAR(160) NOT NULL,
    proposed_at       TIMESTAMPTZ  NOT NULL,
    confirmed_by      VARCHAR(160),
    confirmed_at      TIMESTAMPTZ,
    revoked_by        VARCHAR(160),
    revoked_at        TIMESTAMPTZ,
    note              TEXT,
    record_version    BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ck_capability_class_binding_class CHECK (capability_class ~ '^[A-Z][A-Z0-9_]{0,63}$'),
    CONSTRAINT ck_capability_class_binding_state CHECK (state IN ('PROPOSED', 'CONFIRMED', 'REVOKED')),
    CONSTRAINT ck_capability_class_binding_confirmed
        CHECK (state <> 'CONFIRMED' OR (confirmed_by IS NOT NULL AND confirmed_at IS NOT NULL)),
    CONSTRAINT ck_capability_class_binding_revoked
        CHECK (state <> 'REVOKED' OR (revoked_by IS NOT NULL AND revoked_at IS NOT NULL))
);

-- At most one live binding per capability: a capability speaks for one class.
CREATE UNIQUE INDEX ux_capability_class_binding_live
    ON capability_class_binding (capability_id) WHERE state IN ('PROPOSED', 'CONFIRMED');
CREATE INDEX ix_capability_class_binding_registry ON capability_class_binding (registry_id);
CREATE INDEX ix_capability_class_binding_confirmed
    ON capability_class_binding (capability_class) WHERE state = 'CONFIRMED';

-- ---------------------------------------------------------------------------
-- 3. Vision statements
-- ---------------------------------------------------------------------------

ALTER TABLE constitution_principle DROP CONSTRAINT ck_constitution_principle_scope;
ALTER TABLE constitution_principle
    ADD CONSTRAINT ck_constitution_principle_scope CHECK (scope IN ('experience', 'operating', 'vision'));

COMMENT ON COLUMN constitution_principle.scope IS
    'Which constitution the principle belongs to: experience (ISC Experience Constitution), operating (EOC-001) or vision (higher management''s vision, ADR-068). Fixed for the life of the principle.';

-- On the version, not the principle: a revision of a vision statement may
-- widen or narrow where it applies, and that is confirmed with its wording.
ALTER TABLE constitution_version ADD COLUMN applies_to TEXT[] NOT NULL DEFAULT '{*}';
ALTER TABLE constitution_version
    ADD CONSTRAINT ck_constitution_version_applies_to CHECK (cardinality(applies_to) > 0);

COMMENT ON COLUMN constitution_version.applies_to IS
    'The areas (domain codes) a vision statement applies to, or * for all. {*} for experience and operating principles, which apply everywhere.';

-- ---------------------------------------------------------------------------
-- Validation records for the two new governed objects
-- ---------------------------------------------------------------------------

ALTER TABLE validation_record DROP CONSTRAINT ck_validation_object_type;
ALTER TABLE validation_record ADD CONSTRAINT ck_validation_object_type CHECK (
    object_type IN ('KNOWLEDGE_VERSION', 'EXPERIENCE_VERSION', 'PATTERN_VERSION',
                    'PRINCIPLE_VERSION', 'DECISION_RECORD', 'ASSEMBLY_VERSION',
                    'LEARNING_VERSION', 'PERSONA_VERSION', 'OUTCOME_VERSION',
                    'CAPABILITY_COMPATIBILITY', 'DOMAIN_VERSION',
                    'OUTCOME_STATE', 'OUTCOME_STATE_BINDING',
                    'PAIN_VERSION', 'PAIN_RELATIONSHIP',
                    'COMPONENT_VERSION', 'COMPONENT_COMPOSITION',
                    'OPPORTUNITY_VERSION',
                    'ASPECT_AUTHORITY_MAP_VERSION', 'CAPABILITY_CLASS_BINDING'));
