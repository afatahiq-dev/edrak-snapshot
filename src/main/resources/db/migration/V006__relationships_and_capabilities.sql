-- Edrak V006: canonical relationships and capability references (M6).
--
-- Specification references:
--   section 6.1   knowledge_relationship, capability_reference
--   section 10    Neo4j cognitive and experience graph
--   section 10.3  "Neo4j relationship creation is driven from canonical
--                  PostgreSQL relationships/outbox events"
--   section 15    Edrak does not replace the Capability Registry
--   section 18    events and projection architecture
--
-- The graph is a projection, so the relationships it draws have to exist as
-- canonical rows first. A relationship asserted only in Neo4j could not survive
-- the rebuild that section 20.1 requires, and nothing could say who asserted it
-- or whether an authority ever agreed.

-- ---------------------------------------------------------------------------
-- capability_reference: a cached identity from the Capability Registry.
--
-- Section 15 is explicit that Edrak does not replace that registry. This table
-- holds the stable identity and enough metadata to talk about a capability —
-- what Edrak adds is the memory of where and why it was used. Contracts,
-- discovery and configuration stay with the registry that owns them.
-- ---------------------------------------------------------------------------
CREATE SEQUENCE capability_public_id_seq START 1;
CREATE SEQUENCE relationship_public_id_seq START 1;

CREATE TABLE capability_reference (
    id                UUID         PRIMARY KEY,
    public_id         VARCHAR(32)  NOT NULL,
    registry_id       VARCHAR(160) NOT NULL,
    name              VARCHAR(256) NOT NULL,
    description       TEXT,
    owner_function    VARCHAR(64),
    classification    VARCHAR(32)  NOT NULL,
    registry_source   VARCHAR(160),
    registry_version  VARCHAR(64),
    created_by        VARCHAR(160) NOT NULL,
    created_at        TIMESTAMPTZ  NOT NULL,
    updated_at        TIMESTAMPTZ  NOT NULL,
    record_version    BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_capability_public_id UNIQUE (public_id),
    -- The registry's identifier is the natural key: two rows for one capability
    -- would let two halves of Edrak's memory attach to different copies of it.
    CONSTRAINT ux_capability_registry_id UNIQUE (registry_id)
);

CREATE INDEX ix_capability_owner ON capability_reference (owner_function);

-- ---------------------------------------------------------------------------
-- knowledge_relationship: typed relationships between canonical objects.
--
-- Governed like knowledge itself (ADR-004): an agent may assert a relationship,
-- and it becomes part of the graph only once an authority confirms it. A
-- relationship is a claim about the enterprise — "this policy governs that
-- capability" — and an unreviewed one is exactly as consequential as an
-- unreviewed rule.
--
-- Endpoints are (type, id) pairs rather than foreign keys, because the object
-- types on either end grow with the milestones: EXPERIENCE, POLICY, PERSONA and
-- the rest arrive at M7 to M10. The application rejects a relationship whose
-- endpoint type has no canonical table yet, naming the milestone it waits for.
-- ---------------------------------------------------------------------------
CREATE TABLE knowledge_relationship (
    id                 UUID         PRIMARY KEY,
    public_id          VARCHAR(32)  NOT NULL,
    relationship_type  VARCHAR(48)  NOT NULL,
    source_object_type VARCHAR(32)  NOT NULL,
    source_object_id   UUID         NOT NULL,
    target_object_type VARCHAR(32)  NOT NULL,
    target_object_id   UUID         NOT NULL,
    state              VARCHAR(32)  NOT NULL,
    domain_codes       TEXT[]       NOT NULL DEFAULT '{}',
    confidence         NUMERIC(5,4),
    created_by         VARCHAR(160) NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL,
    validated_by       VARCHAR(160),
    validated_at       TIMESTAMPTZ,
    decision_reason    TEXT,
    record_version     BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_relationship_public_id UNIQUE (public_id),
    -- One relationship of a given type between two objects. Asserting it twice
    -- is the same claim, not a stronger one.
    CONSTRAINT ux_relationship_edge
        UNIQUE (relationship_type, source_object_id, target_object_id),
    CONSTRAINT ck_relationship_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'REJECTED', 'ARCHIVED')
    ),
    -- A relationship from an object to itself carries no information and would
    -- draw a self-loop in every traversal.
    CONSTRAINT ck_relationship_not_self CHECK (source_object_id <> target_object_id)
);

CREATE INDEX ix_relationship_source ON knowledge_relationship (source_object_id, state);
CREATE INDEX ix_relationship_target ON knowledge_relationship (target_object_id, state);
CREATE INDEX ix_relationship_state ON knowledge_relationship (state);
CREATE INDEX ix_relationship_domains ON knowledge_relationship USING GIN (domain_codes);

-- ---------------------------------------------------------------------------
-- The outbox learns the events these objects emit (section 18.1).
-- ---------------------------------------------------------------------------
ALTER TABLE outbox_event DROP CONSTRAINT ck_outbox_event_type;
ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_event_type CHECK (event_type IN (
    'SOURCE_REGISTERED',
    'INGESTION_COMPLETED',
    'KNOWLEDGE_PROPOSED',
    'KNOWLEDGE_CONFIRMED',
    'KNOWLEDGE_SUPERSEDED',
    'KNOWLEDGE_REJECTED',
    'KNOWLEDGE_ARCHIVED',
    'CAPABILITY_REGISTERED',
    'RELATIONSHIP_PROPOSED',
    'RELATIONSHIP_CONFIRMED',
    'RELATIONSHIP_REJECTED',
    'RELATIONSHIP_ARCHIVED',
    'PROJECTION_REBUILD_REQUESTED'
));
