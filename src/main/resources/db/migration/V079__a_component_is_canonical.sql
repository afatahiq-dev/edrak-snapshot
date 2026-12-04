-- BAIP-001 D-2, DECIDED (Architecture, 14 October 2026, relayed by the owner;
-- ADR-059): a Component is a new canonical object, related to a domain by
-- PART_OF and to experiences by COMPOSES, outside the domain registry (which
-- forbids hierarchy: DomainKind).
--
-- Until this migration a component lived only in a directed session's
-- decomposition map (V076, working memory). The map keeps that role; what
-- changes is that a component the expert spoke to, in a session they consented
-- to, gains a canonical identity once something is put on the record in it,
-- and the map carries that reference.
--
-- The public prefix is COMP-, not the CMP- the ruling names: CMP- has been the
-- capability compatibility record's prefix since V014, and one prefix naming two
-- kinds of object would make a reference ambiguous (the names endpoint resolves
-- by prefix). The owner is asked to confirm the spelling (ADR-059).
--
-- Governed like every versioned object (LifecycleState): PROPOSED -> CONFIRMED
-- by a person with validate authority over the component's domain, never an
-- agent; SUPERSEDED, ARCHIVED, REJECTED. Identity is the domain plus the name in
-- its normal form, which is how a second session finds the component a first
-- one proposed instead of minting another.
--
-- Nothing existing is rewritten: no component was ever created, so there are no
-- rows to migrate. The decomposition maps already sealed keep "ref": null for
-- their components; a sealed transcript is never edited.

CREATE SEQUENCE component_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- component: stable identity, for the reason pain and experience hold none of
-- their content here: the wording is refined in versions and remains this
-- component.
-- ---------------------------------------------------------------------------
CREATE TABLE component (
    id               UUID          PRIMARY KEY,
    public_id        VARCHAR(32)   NOT NULL,
    -- Half of the identity: the governed area (a confirmed knowledge_domain
    -- code) the component is PART_OF, and whose confirmer decides it.
    domain_code      VARCHAR(64)   NOT NULL,
    -- The other half: the name in the citation matcher's normal form, so
    -- "Terminal logistics" and "terminal  logistics" are one component.
    normalized_name  VARCHAR(400)  NOT NULL,
    created_by       VARCHAR(160)  NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL,
    archived_by      VARCHAR(160),
    archived_at      TIMESTAMPTZ,
    archive_reason   TEXT,
    CONSTRAINT ux_component_public_id UNIQUE (public_id),
    CONSTRAINT ck_component_public_id CHECK (public_id ~ '^COMP-[0-9]{8}$'),
    CONSTRAINT ck_component_name_present CHECK (length(btrim(normalized_name)) > 0),
    CONSTRAINT ck_component_archive_recorded CHECK (
        (archived_at IS NULL AND archived_by IS NULL)
        OR (archived_at IS NOT NULL AND archived_by IS NOT NULL AND archive_reason IS NOT NULL))
);

-- The no-duplicates rule: one live component per domain and name. A component
-- whose every wording was rejected is retired (archived) and no longer holds
-- its name, so a later session may propose it again for a person to decide.
CREATE UNIQUE INDEX ux_component_identity ON component (domain_code, normalized_name)
    WHERE archived_at IS NULL;
CREATE INDEX ix_component_domain ON component (domain_code);

-- ---------------------------------------------------------------------------
-- component_version: one immutable wording of the component.
-- ---------------------------------------------------------------------------
CREATE TABLE component_version (
    id                 UUID          PRIMARY KEY,
    component_id       UUID          NOT NULL REFERENCES component (id),
    version            BIGINT        NOT NULL,
    -- As the map named it; the normal form is on the identity.
    name               TEXT          NOT NULL,
    boundary           TEXT,
    owner_function     VARCHAR(64),
    people             TEXT[]        NOT NULL DEFAULT '{}',
    classification     VARCHAR(32)   NOT NULL,
    state              VARCHAR(32)   NOT NULL,
    supersedes_version BIGINT,
    content_hash       VARCHAR(64)   NOT NULL,
    proposed_by        VARCHAR(160)  NOT NULL,
    proposed_at        TIMESTAMPTZ   NOT NULL,
    validated_by       VARCHAR(160),
    validated_at       TIMESTAMPTZ,
    rejection_reason   TEXT,
    -- Only a directed session proposes a component today, on the record, after
    -- the expert agreed (BAIP-001 §12.2). origin_ref is the session (SES-).
    origin             VARCHAR(32)   NOT NULL,
    origin_ref         VARCHAR(128)  NOT NULL,
    record_version     BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ux_component_version UNIQUE (component_id, version),
    CONSTRAINT ck_component_version_positive CHECK (version >= 1),
    CONSTRAINT ck_component_version_name CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_component_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    CONSTRAINT ck_component_classification CHECK (
        classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT ck_component_origin CHECK (origin IN ('DIRECTED_SESSION')),
    CONSTRAINT ck_component_rejection_reason CHECK (state <> 'REJECTED' OR rejection_reason IS NOT NULL)
);

CREATE UNIQUE INDEX ux_component_confirmed ON component_version (component_id) WHERE state = 'CONFIRMED';
CREATE UNIQUE INDEX ux_component_proposed ON component_version (component_id) WHERE state = 'PROPOSED';
CREATE INDEX ix_component_version_state ON component_version (state);

COMMENT ON TABLE component IS
    'BAIP-001 §5.1 Component (COMP-), canonical since D-2 (ADR-059). PART_OF its domain; '
    'COMPOSES experiences through component_composition. Outside the domain registry.';

-- ---------------------------------------------------------------------------
-- component_composition: COMPOSES, an evidenced edge from a component to an
-- experience it holds.
--
-- Its own row and its own decision, as an isc.pain edge is (V070): an
-- experience may be named in a component by one session and in another by the
-- next, and "this experience is lived in this component" is a claim a person
-- confirms, not a property of either end. The experience is referenced by its
-- identity, not a version: the edge is about the experience.
--
-- Decided by a person holding validate authority over the component's domain
-- and every domain of the experience (fixed at proposal, so the bar cannot move
-- under a half-decided edge), and only once the component itself is confirmed.
-- ---------------------------------------------------------------------------
CREATE TABLE component_composition (
    id                   UUID          PRIMARY KEY,
    component_id         UUID          NOT NULL REFERENCES component (id),
    experience_id        UUID          NOT NULL REFERENCES experience (id),
    experience_public_id VARCHAR(32)   NOT NULL,
    state                VARCHAR(32)   NOT NULL,
    -- {"quotes": ["..."], "turns": ["SES-...#t3"]}: the words as proposed.
    -- Resolvable citations live in object_source_ref (COMPONENT_COMPOSITION).
    evidence             JSONB         NOT NULL,
    affected_area_codes  TEXT[]        NOT NULL,
    origin               VARCHAR(32)   NOT NULL,
    origin_ref           VARCHAR(128)  NOT NULL,
    proposed_by          VARCHAR(160)  NOT NULL,
    proposed_at          TIMESTAMPTZ   NOT NULL,
    decided_by           VARCHAR(160),
    decided_at           TIMESTAMPTZ,
    decision_reason      TEXT,
    record_version       BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ck_component_composition_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'REJECTED', 'ARCHIVED')),
    CONSTRAINT ck_component_composition_origin CHECK (origin IN ('DIRECTED_SESSION')),
    CONSTRAINT ck_component_composition_areas CHECK (cardinality(affected_area_codes) >= 1),
    CONSTRAINT ck_component_composition_decided CHECK (
        state = 'PROPOSED' OR (decided_by IS NOT NULL AND decided_at IS NOT NULL)),
    CONSTRAINT ck_component_composition_rejected CHECK (
        state NOT IN ('REJECTED', 'ARCHIVED') OR decision_reason IS NOT NULL)
);

-- One live edge per component and experience.
CREATE UNIQUE INDEX ux_component_composition_live ON component_composition (component_id, experience_id)
    WHERE state IN ('PROPOSED', 'CONFIRMED');
CREATE INDEX ix_component_composition_experience ON component_composition (experience_id);

-- ---------------------------------------------------------------------------
-- The governance whitelists learn the new objects.
-- ---------------------------------------------------------------------------
ALTER TABLE validation_record DROP CONSTRAINT ck_validation_object_type;
ALTER TABLE validation_record ADD CONSTRAINT ck_validation_object_type CHECK (
    object_type IN ('KNOWLEDGE_VERSION', 'EXPERIENCE_VERSION', 'PATTERN_VERSION',
                    'PRINCIPLE_VERSION', 'DECISION_RECORD', 'ASSEMBLY_VERSION',
                    'LEARNING_VERSION', 'PERSONA_VERSION', 'OUTCOME_VERSION',
                    'CAPABILITY_COMPATIBILITY', 'DOMAIN_VERSION',
                    'OUTCOME_STATE', 'OUTCOME_STATE_BINDING',
                    'PAIN_VERSION', 'PAIN_RELATIONSHIP',
                    'COMPONENT_VERSION', 'COMPONENT_COMPOSITION'));

ALTER TABLE outbox_event DROP CONSTRAINT ck_outbox_event_type;
ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_event_type CHECK (
    event_type IN (
        'SOURCE_REGISTERED', 'INGESTION_COMPLETED',
        'KNOWLEDGE_PROPOSED', 'KNOWLEDGE_CONFIRMED', 'KNOWLEDGE_SUPERSEDED',
        'KNOWLEDGE_REJECTED', 'KNOWLEDGE_ARCHIVED',
        'CAPABILITY_REGISTERED',
        'RELATIONSHIP_PROPOSED', 'RELATIONSHIP_CONFIRMED',
        'RELATIONSHIP_REJECTED', 'RELATIONSHIP_ARCHIVED',
        'EXPERIENCE_PROPOSED', 'EXPERIENCE_CONFIRMED', 'EXPERIENCE_SUPERSEDED',
        'EXPERIENCE_REJECTED', 'EXPERIENCE_ARCHIVED',
        'PATTERN_CONFIRMED', 'PATTERN_SUPERSEDED', 'PATTERN_REJECTED',
        'PERSONA_CONFIRMED', 'PERSONA_SUPERSEDED', 'PERSONA_REJECTED',
        'OUTCOME_CONFIRMED', 'OUTCOME_SUPERSEDED', 'OUTCOME_REJECTED',
        'PRINCIPLE_CONFIRMED', 'PRINCIPLE_SUPERSEDED', 'PRINCIPLE_REJECTED',
        'DECISION_RECORDED', 'DECISION_CONFIRMED', 'DECISION_REJECTED',
        'REVIEW_DEFERRED',
        'ASSEMBLY_PROPOSED', 'ASSEMBLY_CONFIRMED', 'ASSEMBLY_SUPERSEDED',
        'ASSEMBLY_REJECTED', 'ASSEMBLY_ARCHIVED',
        'EPISODE_RECORDED',
        'LEARNING_PROPOSED', 'LEARNING_CONFIRMED', 'LEARNING_SUPERSEDED',
        'LEARNING_REJECTED', 'LEARNING_ARCHIVED',
        'PAIN_PROPOSED', 'PAIN_CONFIRMED', 'PAIN_SUPERSEDED', 'PAIN_REJECTED',
        'PAIN_ARCHIVED', 'PAIN_MERGED',
        'PAIN_RELATIONSHIP_PROPOSED', 'PAIN_RELATIONSHIP_CONFIRMED',
        'PAIN_RELATIONSHIP_REJECTED', 'PAIN_RELATIONSHIP_ARCHIVED',
        'COMPONENT_PROPOSED', 'COMPONENT_CONFIRMED', 'COMPONENT_SUPERSEDED',
        'COMPONENT_REJECTED', 'COMPONENT_ARCHIVED',
        'COMPONENT_COMPOSITION_PROPOSED', 'COMPONENT_COMPOSITION_CONFIRMED',
        'COMPONENT_COMPOSITION_REJECTED', 'COMPONENT_COMPOSITION_ARCHIVED',
        'PROJECTION_REBUILD_REQUESTED'));
