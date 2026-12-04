-- Edrak V002: source ingestion and the proposal workflow (M2).
--
-- Specification references:
--   section 7    source artifact and provenance
--   section 8    knowledge ingestion pipeline
--   section 8.1  cognitive extraction output
--   section 8.2  ingestion job states
--   section 17   security and governance
--
-- The pipeline of section 8 turns an uploaded document into PROPOSED cognitive
-- objects. Nothing here writes canonical truth: a proposal becomes knowledge
-- only when an authorized validator confirms it (ADR-004).

-- ---------------------------------------------------------------------------
-- Source artifacts gain the fields that only an actual upload can supply.
-- ---------------------------------------------------------------------------
ALTER TABLE source_artifact
    ADD COLUMN original_filename  VARCHAR(512),
    ADD COLUMN size_bytes         BIGINT,
    ADD COLUMN storage_version_id VARCHAR(256);

COMMENT ON COLUMN source_artifact.storage_version_id IS
    'Object store version of the stored original (section 7: S3 object path/version).';

CREATE SEQUENCE ingestion_public_id_seq START 1;
CREATE SEQUENCE proposal_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- ingestion_job: one run of the section 8 pipeline over one uploaded document.
-- ---------------------------------------------------------------------------
CREATE TABLE ingestion_job (
    id                   UUID         PRIMARY KEY,
    public_id            VARCHAR(32)  NOT NULL,
    source_artifact_id   UUID,
    state                VARCHAR(32)  NOT NULL,
    original_filename    VARCHAR(512) NOT NULL,
    declared_mime_type   VARCHAR(160),
    detected_mime_type   VARCHAR(160),
    size_bytes           BIGINT       NOT NULL,
    sha256               VARCHAR(64),
    classification       VARCHAR(32)  NOT NULL,
    source_department    VARCHAR(160),
    business_owner       VARCHAR(160),
    domain_codes         TEXT[]       NOT NULL DEFAULT '{}',
    extraction_method    VARCHAR(160),
    extraction_version   VARCHAR(64),
    fragment_count       INTEGER      NOT NULL DEFAULT 0,
    proposal_count       INTEGER      NOT NULL DEFAULT 0,
    failure_reason       TEXT,
    correlation_id       VARCHAR(64),
    created_by           VARCHAR(160) NOT NULL,
    created_at           TIMESTAMPTZ  NOT NULL,
    updated_at           TIMESTAMPTZ  NOT NULL,
    completed_at         TIMESTAMPTZ,
    record_version       BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_ingestion_job_public_id UNIQUE (public_id),
    CONSTRAINT fk_ingestion_job_artifact
        FOREIGN KEY (source_artifact_id) REFERENCES source_artifact (id),
    -- section 8.2
    CONSTRAINT ck_ingestion_job_state CHECK (state IN (
        'RECEIVED', 'VALIDATED', 'EXTRACTED', 'INTERPRETED', 'PROPOSED',
        'ROUTED', 'COMPLETED', 'FAILED', 'PARTIAL', 'QUARANTINED'
    ))
);

CREATE INDEX ix_ingestion_job_state ON ingestion_job (state);
CREATE INDEX ix_ingestion_job_artifact ON ingestion_job (source_artifact_id);
CREATE INDEX ix_ingestion_job_created ON ingestion_job (created_at);

-- ---------------------------------------------------------------------------
-- extraction_proposal: a typed cognitive object awaiting authority.
--
-- Section 8.1 is explicit that chunks are not memory. A proposal is a typed
-- claim with its own evidence, not a slice of text, and it carries the
-- classification it inherited from its source (section 17).
-- ---------------------------------------------------------------------------
CREATE TABLE extraction_proposal (
    id                      UUID         PRIMARY KEY,
    public_id               VARCHAR(32)  NOT NULL,
    ingestion_job_id        UUID         NOT NULL,
    extraction_class        VARCHAR(32)  NOT NULL,
    knowledge_type          VARCHAR(32)  NOT NULL,
    state                   VARCHAR(32)  NOT NULL,
    title                   TEXT         NOT NULL,
    content                 TEXT         NOT NULL,
    structured_content      JSONB,
    domain_codes            TEXT[]       NOT NULL DEFAULT '{}',
    concept_codes           TEXT[]       NOT NULL DEFAULT '{}',
    classification          VARCHAR(32)  NOT NULL,
    confidence              NUMERIC(5,4),
    content_hash            VARCHAR(64)  NOT NULL,
    assigned_owner_function VARCHAR(64),
    assigned_by             VARCHAR(160),
    assigned_at             TIMESTAMPTZ,
    decided_by              VARCHAR(160),
    decided_at              TIMESTAMPTZ,
    decision_reason         TEXT,
    promoted_knowledge_id   UUID,
    promoted_version        BIGINT,
    extraction_method       VARCHAR(160),
    extraction_version      VARCHAR(64),
    created_at              TIMESTAMPTZ  NOT NULL,
    record_version          BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_extraction_proposal_public_id UNIQUE (public_id),
    CONSTRAINT fk_proposal_job
        FOREIGN KEY (ingestion_job_id) REFERENCES ingestion_job (id),
    CONSTRAINT fk_proposal_promoted_knowledge
        FOREIGN KEY (promoted_knowledge_id) REFERENCES knowledge_entry (id),
    -- section 8.1 extraction classes
    CONSTRAINT ck_proposal_extraction_class CHECK (extraction_class IN (
        'FACT', 'RULE', 'PROCEDURE', 'DECISION', 'RELATIONSHIP',
        'EXPERIENCE', 'ASSEMBLY', 'LEARNING'
    )),
    CONSTRAINT ck_proposal_knowledge_type CHECK (knowledge_type IN (
        'SEMANTIC', 'PROCEDURAL', 'EPISODIC', 'RELATIONAL', 'PROSPECTIVE'
    )),
    CONSTRAINT ck_proposal_state CHECK (state IN (
        'PENDING', 'ROUTED', 'CONFIRMED', 'REJECTED', 'DUPLICATE'
    )),
    CONSTRAINT ck_proposal_confidence CHECK (
        confidence IS NULL OR (confidence >= 0 AND confidence <= 1)
    ),
    -- A confirmed proposal must say what it became: a promotion with no
    -- canonical target would be an untraceable claim.
    CONSTRAINT ck_proposal_promotion CHECK (
        state <> 'CONFIRMED'
        OR (promoted_knowledge_id IS NOT NULL AND promoted_version IS NOT NULL)
    )
);

CREATE INDEX ix_proposal_job ON extraction_proposal (ingestion_job_id);
CREATE INDEX ix_proposal_state ON extraction_proposal (state);
-- The validation queue is read by state and owning function (M2 deliverable).
CREATE INDEX ix_proposal_queue ON extraction_proposal (state, assigned_owner_function);
CREATE INDEX ix_proposal_domains ON extraction_proposal USING GIN (domain_codes);
CREATE INDEX ix_proposal_content_hash ON extraction_proposal (content_hash);

-- ---------------------------------------------------------------------------
-- Provenance: a proposal points at the exact spans it was extracted from.
-- ---------------------------------------------------------------------------
CREATE TABLE proposal_source_ref (
    proposal_id        UUID NOT NULL,
    source_fragment_id UUID NOT NULL,
    PRIMARY KEY (proposal_id, source_fragment_id),
    CONSTRAINT fk_psr_proposal
        FOREIGN KEY (proposal_id) REFERENCES extraction_proposal (id),
    CONSTRAINT fk_psr_fragment
        FOREIGN KEY (source_fragment_id) REFERENCES source_fragment (id)
);

CREATE INDEX ix_psr_fragment ON proposal_source_ref (source_fragment_id);

-- ---------------------------------------------------------------------------
-- proposal_finding: what duplicate/contradiction screening noticed (section 8).
--
-- A finding never decides anything. It is evidence put in front of the
-- validator, because "authority beats similarity" (section 2).
-- ---------------------------------------------------------------------------
CREATE TABLE proposal_finding (
    id                   UUID         PRIMARY KEY,
    proposal_id          UUID         NOT NULL,
    finding_type         VARCHAR(32)  NOT NULL,
    knowledge_id         UUID,
    knowledge_version    BIGINT,
    similarity           NUMERIC(5,4),
    detail               TEXT,
    detected_at          TIMESTAMPTZ  NOT NULL,
    CONSTRAINT fk_finding_proposal
        FOREIGN KEY (proposal_id) REFERENCES extraction_proposal (id),
    CONSTRAINT fk_finding_knowledge
        FOREIGN KEY (knowledge_id) REFERENCES knowledge_entry (id),
    CONSTRAINT ck_finding_type CHECK (finding_type IN ('DUPLICATE', 'CONTRADICTION'))
);

CREATE INDEX ix_finding_proposal ON proposal_finding (proposal_id);
CREATE INDEX ix_finding_knowledge ON proposal_finding (knowledge_id);
