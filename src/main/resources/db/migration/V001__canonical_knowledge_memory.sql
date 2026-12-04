-- Edrak V001: canonical knowledge memory.
--
-- Specification references:
--   section 6.1  required tables / aggregates
--   section 6.3  required knowledge fields
--   section 6.4  concurrency and immutability
--   section 7    source artifact and provenance
--   section 22   Sprint 1 backlog item 4
--
-- PostgreSQL is the system of record. Qdrant and Neo4j projections are derived
-- from these tables and must be fully rebuildable from them (ADR-003).

-- ---------------------------------------------------------------------------
-- Business-readable public identifiers (section 2: one identity per object).
-- ---------------------------------------------------------------------------
CREATE SEQUENCE source_public_id_seq START 1;
CREATE SEQUENCE knowledge_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- source_artifact: the original evidence. Never mutated after registration.
-- ---------------------------------------------------------------------------
CREATE TABLE source_artifact (
    id                  UUID         PRIMARY KEY,
    public_id           VARCHAR(32)  NOT NULL,
    sha256              VARCHAR(64)  NOT NULL,
    object_uri          TEXT         NOT NULL,
    mime_type           VARCHAR(160) NOT NULL,
    source_department   VARCHAR(160),
    business_owner      VARCHAR(160),
    classification      VARCHAR(32)  NOT NULL,
    effective_from      DATE,
    effective_to        DATE,
    received_at         TIMESTAMPTZ  NOT NULL,
    extraction_method   VARCHAR(160),
    extraction_version  VARCHAR(64),
    created_by          VARCHAR(160) NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL,
    record_version      BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_source_artifact_public_id UNIQUE (public_id),
    -- section 7: sha256 is the duplicate/integrity detection key.
    CONSTRAINT ux_source_artifact_sha256 UNIQUE (sha256)
);

CREATE INDEX ix_source_artifact_classification ON source_artifact (classification);
CREATE INDEX ix_source_artifact_department ON source_artifact (source_department);

-- ---------------------------------------------------------------------------
-- source_fragment: the exact span of evidence a knowledge claim rests on.
-- ---------------------------------------------------------------------------
CREATE TABLE source_fragment (
    id                  UUID         PRIMARY KEY,
    source_artifact_id  UUID         NOT NULL,
    locator_type        VARCHAR(32)  NOT NULL,
    locator             TEXT         NOT NULL,
    excerpt             TEXT,
    extraction_method   VARCHAR(160),
    extraction_version  VARCHAR(64),
    created_at          TIMESTAMPTZ  NOT NULL,
    CONSTRAINT fk_source_fragment_artifact
        FOREIGN KEY (source_artifact_id) REFERENCES source_artifact (id),
    CONSTRAINT ux_source_fragment_locator
        UNIQUE (source_artifact_id, locator_type, locator)
);

CREATE INDEX ix_source_fragment_artifact ON source_fragment (source_artifact_id);

-- ---------------------------------------------------------------------------
-- knowledge_entry: stable knowledge identity. Content lives in versions only.
-- ---------------------------------------------------------------------------
CREATE TABLE knowledge_entry (
    id          UUID         PRIMARY KEY,
    public_id   VARCHAR(32)  NOT NULL,
    type        VARCHAR(32)  NOT NULL,
    created_by  VARCHAR(160) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_knowledge_entry_public_id UNIQUE (public_id),
    CONSTRAINT ck_knowledge_entry_type CHECK (
        type IN ('SEMANTIC', 'PROCEDURAL', 'EPISODIC', 'RELATIONAL', 'PROSPECTIVE')
    )
);

-- ---------------------------------------------------------------------------
-- knowledge_version: immutable versioned content (section 6.3).
--
-- Section 6.4: the semantic content of a CONFIRMED version is never updated in
-- place. A change is a new row with a higher version number. Only lifecycle and
-- validation columns change on an existing row.
-- ---------------------------------------------------------------------------
CREATE TABLE knowledge_version (
    id                  UUID         PRIMARY KEY,
    knowledge_id        UUID         NOT NULL,
    version             BIGINT       NOT NULL,
    title               TEXT         NOT NULL,
    content             TEXT         NOT NULL,
    structured_content  JSONB,
    domain_codes        TEXT[]       NOT NULL DEFAULT '{}',
    concept_codes       TEXT[]       NOT NULL DEFAULT '{}',
    state               VARCHAR(32)  NOT NULL,
    authority_level     INTEGER      NOT NULL DEFAULT 0,
    owner_function      VARCHAR(64),
    classification      VARCHAR(32)  NOT NULL,
    effective_from      DATE,
    effective_to        DATE,
    confidence          NUMERIC(5,4),
    supersedes_version  BIGINT,
    content_hash        VARCHAR(64)  NOT NULL,
    signature           TEXT,
    created_by          VARCHAR(160) NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL,
    validated_by        VARCHAR(160),
    validated_at        TIMESTAMPTZ,
    record_version      BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT fk_knowledge_version_entry
        FOREIGN KEY (knowledge_id) REFERENCES knowledge_entry (id),
    -- section 6.4: unique constraint on (knowledge_id, version).
    CONSTRAINT ux_knowledge_version UNIQUE (knowledge_id, version),
    CONSTRAINT ck_knowledge_version_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')
    ),
    CONSTRAINT ck_knowledge_version_effective_range CHECK (
        effective_to IS NULL OR effective_from IS NULL OR effective_to >= effective_from
    ),
    CONSTRAINT ck_knowledge_version_confidence CHECK (
        confidence IS NULL OR (confidence >= 0 AND confidence <= 1)
    )
);

CREATE INDEX ix_knowledge_version_knowledge ON knowledge_version (knowledge_id);
CREATE INDEX ix_knowledge_version_state ON knowledge_version (state);
CREATE INDEX ix_knowledge_version_domain_codes ON knowledge_version USING GIN (domain_codes);
CREATE INDEX ix_knowledge_version_concept_codes ON knowledge_version USING GIN (concept_codes);
CREATE INDEX ix_knowledge_version_effective ON knowledge_version (effective_from, effective_to);

-- At most one CONFIRMED version per knowledge entry: default recall resolves a
-- single current authoritative version (section 6.2).
CREATE UNIQUE INDEX ux_knowledge_version_single_confirmed
    ON knowledge_version (knowledge_id)
    WHERE state = 'CONFIRMED';

-- ---------------------------------------------------------------------------
-- Provenance link: knowledge version -> source fragment (Sprint 1 item 9).
-- ---------------------------------------------------------------------------
CREATE TABLE knowledge_version_source_ref (
    knowledge_version_id  UUID NOT NULL,
    source_fragment_id    UUID NOT NULL,
    PRIMARY KEY (knowledge_version_id, source_fragment_id),
    CONSTRAINT fk_ksr_version
        FOREIGN KEY (knowledge_version_id) REFERENCES knowledge_version (id),
    CONSTRAINT fk_ksr_fragment
        FOREIGN KEY (source_fragment_id) REFERENCES source_fragment (id)
);

CREATE INDEX ix_ksr_fragment ON knowledge_version_source_ref (source_fragment_id);

-- ---------------------------------------------------------------------------
-- validation_record: approve / reject / supersede decisions with reason.
-- ---------------------------------------------------------------------------
CREATE TABLE validation_record (
    id                    UUID         PRIMARY KEY,
    knowledge_version_id  UUID         NOT NULL,
    decision              VARCHAR(32)  NOT NULL,
    reason                TEXT,
    decided_by            VARCHAR(160) NOT NULL,
    decided_by_function   VARCHAR(64),
    decided_authority     INTEGER,
    decided_at            TIMESTAMPTZ  NOT NULL,
    correlation_id        VARCHAR(64),
    CONSTRAINT fk_validation_record_version
        FOREIGN KEY (knowledge_version_id) REFERENCES knowledge_version (id),
    CONSTRAINT ck_validation_decision CHECK (
        decision IN ('APPROVE', 'REJECT', 'SUPERSEDE', 'ARCHIVE')
    )
);

CREATE INDEX ix_validation_record_version ON validation_record (knowledge_version_id);

-- ---------------------------------------------------------------------------
-- audit_event: section 17 requires 100% coverage of lifecycle/write/admin acts.
-- ---------------------------------------------------------------------------
CREATE TABLE audit_event (
    id              UUID         PRIMARY KEY,
    occurred_at     TIMESTAMPTZ  NOT NULL,
    actor           VARCHAR(160) NOT NULL,
    actor_type      VARCHAR(32)  NOT NULL,
    agent_id        VARCHAR(160),
    action          VARCHAR(64)  NOT NULL,
    object_type     VARCHAR(64),
    object_id       UUID,
    object_public_id VARCHAR(32),
    object_version  BIGINT,
    outcome         VARCHAR(32)  NOT NULL,
    correlation_id  VARCHAR(64),
    detail          JSONB,
    CONSTRAINT ck_audit_actor_type CHECK (actor_type IN ('HUMAN', 'AGENT', 'SYSTEM')),
    CONSTRAINT ck_audit_outcome CHECK (outcome IN ('ALLOWED', 'DENIED', 'FAILED'))
);

CREATE INDEX ix_audit_event_occurred ON audit_event (occurred_at);
CREATE INDEX ix_audit_event_object ON audit_event (object_type, object_id);
CREATE INDEX ix_audit_event_actor ON audit_event (actor);
CREATE INDEX ix_audit_event_correlation ON audit_event (correlation_id);
