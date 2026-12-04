-- Edrak V008: EAL and assembly memory (M8).
--
-- Specification references:
--   section 6.1   assembly, assembly_version, assembly_node / edge
--   section 14    Experience Assembly Language
--   section 14.1  EAL validation
--   section 10.2  EXPERIENCE -[:ASSEMBLED_FROM]-> CAPABILITY,
--                 CAPABILITY -[:REQUIRES]-> CAPABILITY
--   section 22    M8: "Confirmed EAL validates capability refs/outcomes;
--                 exact previous assembly retrievable and explainable"
--
-- Section 14 states what EAL is for: "It expresses what capabilities
-- participate and what semantic outcomes connect them. Runtime URLs/classes/
-- topics do not define experience semantics." An assembly is therefore a
-- semantic document, not a deployment descriptor, and it survives the
-- rewriting of every service it happens to be implemented by.
--
-- Section 6.1 is equally clear about the shape: assembly_node and assembly_edge
-- are a "normalized representation for validation/querying; EAL remains
-- canonical document". So the YAML text is the record — it is what an authority
-- confirmed and what the content hash covers — and the rows below are derived
-- from it. They exist so that "which experiences use this capability" is an
-- index lookup rather than a parse of every document in the repository.

CREATE SEQUENCE assembly_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- assembly: stable identity, owned by one experience.
--
-- An assembly is always an assembly *of* something. Section 14's document
-- names its experience in its first line, and an assembly with no experience
-- would be a composition of capabilities for no stated outcome — which is
-- precisely the build-first habit section 13 exists to discourage.
-- ---------------------------------------------------------------------------
CREATE TABLE assembly (
    id            UUID         PRIMARY KEY,
    public_id     VARCHAR(32)  NOT NULL,
    experience_id UUID         NOT NULL REFERENCES experience (id),
    created_by    VARCHAR(160) NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_assembly_public_id UNIQUE (public_id),
    -- One assembly identity per experience. Alternative compositions are
    -- versions of it, so that "what did we try before" is answered by the
    -- version history rather than by a scatter of sibling rows.
    CONSTRAINT ux_assembly_experience UNIQUE (experience_id)
);

-- ---------------------------------------------------------------------------
-- assembly_version: the canonical EAL document.
--
-- Section 14.1: "Assembly version is immutable once CONFIRMED." Enforced the
-- way every other canonical version here is — a change is a new version, and
-- confirming it supersedes the incumbent.
--
-- validation_report records what the validator found at the moment of the
-- decision. Keeping it is what makes a confirmed assembly explainable later:
-- an assembly confirmed with two declared capability gaps was an accepted
-- risk, and a reader who cannot see that will mistake it for an oversight.
-- ---------------------------------------------------------------------------
CREATE TABLE assembly_version (
    id                 UUID         PRIMARY KEY,
    assembly_id        UUID         NOT NULL REFERENCES assembly (id),
    version            BIGINT       NOT NULL,
    -- The EAL text exactly as written. Canonical (section 6.1): the node and
    -- edge rows are derived from this, never the other way round.
    eal_document       TEXT         NOT NULL,
    -- The experience version this composition was written against. An assembly
    -- is a composition for a specific definition of the experience, and a
    -- redesign can invalidate it.
    experience_version BIGINT       NOT NULL,
    intent             VARCHAR(256),
    principle_codes    TEXT[]       NOT NULL DEFAULT '{}',
    -- Outcomes the assembly may assume it already has (section 14.1's
    -- "precondition, or external context").
    preconditions      TEXT[]       NOT NULL DEFAULT '{}',
    success_requires   TEXT[]       NOT NULL DEFAULT '{}',
    validation_report  JSONB        NOT NULL DEFAULT '{}'::jsonb,
    -- Whether the document satisfied every rule of section 14.1 when last
    -- validated. A version that did not cannot be confirmed.
    valid              BOOLEAN      NOT NULL DEFAULT FALSE,
    state              VARCHAR(32)  NOT NULL,
    classification     VARCHAR(32)  NOT NULL,
    authority_level    INTEGER      NOT NULL DEFAULT 0,
    owner_function     VARCHAR(64),
    effective_from     DATE,
    effective_to       DATE,
    content_hash       VARCHAR(64)  NOT NULL,
    supersedes_version BIGINT,
    created_by         VARCHAR(160) NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL,
    validated_by       VARCHAR(160),
    validated_at       TIMESTAMPTZ,
    record_version     BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_assembly_version UNIQUE (assembly_id, version),
    CONSTRAINT ck_assembly_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED'))
);

CREATE UNIQUE INDEX ux_assembly_confirmed
    ON assembly_version (assembly_id) WHERE state = 'CONFIRMED';

-- ---------------------------------------------------------------------------
-- assembly_node: one step of the composition, normalized out of the EAL.
--
-- capability_gap is section 14.1's escape hatch, and it is a feature rather
-- than a concession: "Every capability ID must resolve in the Capability
-- Registry or be explicitly marked as a Capability Gap." An experience that
-- needs a capability nobody has built yet is exactly what the Factory wants to
-- discover, and forcing the author to invent a plausible-looking id would hide
-- it. Marked explicitly, a gap is a validated, queryable statement that
-- something is missing.
-- ---------------------------------------------------------------------------
CREATE TABLE assembly_node (
    id                  UUID         PRIMARY KEY,
    assembly_version_id UUID         NOT NULL REFERENCES assembly_version (id)
                                     ON DELETE CASCADE,
    -- The step id inside the document: "identity", "eligibility".
    node_key            VARCHAR(64)  NOT NULL,
    -- Position in the document, so a rebuild reproduces the author's order.
    ordinal             INTEGER      NOT NULL,
    capability_ref      VARCHAR(160) NOT NULL,
    capability_gap      BOOLEAN      NOT NULL DEFAULT FALSE,
    -- Resolved against capability_reference at validation time. Null for a
    -- declared gap, and for a capability the registry does not know.
    capability_id       UUID         REFERENCES capability_reference (id),
    requires_outcomes   TEXT[]       NOT NULL DEFAULT '{}',
    produces_outcomes   TEXT[]       NOT NULL DEFAULT '{}',
    CONSTRAINT ux_assembly_node UNIQUE (assembly_version_id, node_key),
    -- A gap has nothing to resolve to; a resolved capability is not a gap.
    CONSTRAINT ck_assembly_node_gap CHECK (
        NOT (capability_gap AND capability_id IS NOT NULL))
);

CREATE INDEX ix_assembly_node_capability ON assembly_node (capability_ref);
CREATE INDEX ix_assembly_node_gap ON assembly_node (capability_gap)
    WHERE capability_gap = TRUE;
CREATE INDEX ix_assembly_node_produces ON assembly_node USING GIN (produces_outcomes);

-- ---------------------------------------------------------------------------
-- assembly_edge: one semantic dependency between two steps.
--
-- Derived, not authored. Section 14's document declares outcomes; the edges
-- are what the validator computed from them — this step requires an outcome
-- that step produces. Storing them is what makes cycle detection, ordering and
-- "what breaks if this capability changes" queries rather than re-parses.
--
-- The outcome is on the edge because it is the reason the dependency exists.
-- Two steps can depend on each other through more than one outcome, and
-- collapsing that to a single unlabelled arrow would lose which one broke.
-- ---------------------------------------------------------------------------
CREATE TABLE assembly_edge (
    id                  UUID         PRIMARY KEY,
    assembly_version_id UUID         NOT NULL REFERENCES assembly_version (id)
                                     ON DELETE CASCADE,
    from_node_key       VARCHAR(64)  NOT NULL,
    to_node_key         VARCHAR(64)  NOT NULL,
    outcome             VARCHAR(160) NOT NULL,
    CONSTRAINT ux_assembly_edge UNIQUE (assembly_version_id, from_node_key,
                                        to_node_key, outcome),
    -- A step that depends on itself is a cycle of length one; section 14.1
    -- rejects cycles, and this one is cheap to refuse outright.
    CONSTRAINT ck_assembly_edge_not_self CHECK (from_node_key <> to_node_key)
);

CREATE INDEX ix_assembly_edge_version ON assembly_edge (assembly_version_id);

-- ---------------------------------------------------------------------------
-- The outbox learns the assembly events (section 18.1).
-- ---------------------------------------------------------------------------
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
        'PRINCIPLE_CONFIRMED', 'PRINCIPLE_SUPERSEDED', 'PRINCIPLE_REJECTED',
        'DECISION_RECORDED', 'DECISION_CONFIRMED', 'DECISION_REJECTED',
        'ASSEMBLY_PROPOSED', 'ASSEMBLY_CONFIRMED', 'ASSEMBLY_SUPERSEDED',
        'ASSEMBLY_REJECTED', 'ASSEMBLY_ARCHIVED',
        'PROJECTION_REBUILD_REQUESTED'));

ALTER TABLE validation_record DROP CONSTRAINT ck_validation_object_type;
ALTER TABLE validation_record ADD CONSTRAINT ck_validation_object_type CHECK (
    object_type IN ('KNOWLEDGE_VERSION', 'EXPERIENCE_VERSION', 'PATTERN_VERSION',
                    'PRINCIPLE_VERSION', 'DECISION_RECORD', 'ASSEMBLY_VERSION'));
