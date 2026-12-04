-- ADR-071 (PROPOSED), serving ADR-069: Labeeb faces the people who met a pain
-- in an experience, and it brings two things: the pain in the person's words
-- (edrak.propose_pain, fix 2) and the solution it proposes. The second had no
-- object, so it stayed in a transcript. This migration gives it one.
--
--   * A solution proposal (SOL-) is answered against one pain (PAIN-): what
--     kind of answer it is (a REMEDY of an existing experience, a
--     NEW_EXPERIENCE, an EXTENSION of one), the solution in one or two
--     sentences, how it removes the pain, its steps, the capabilities,
--     services (SVC-) and transaction patterns (TXP-) it rests on, the outcome
--     expected, and whom it serves.
--
-- Governed like every versioned object (LifecycleState): agents propose
-- (Labeeb, with the person's words from its own session); a person with
-- validate authority over the pain's area confirms or rejects; never an agent.
-- The area is the pain's at the moment the solution was proposed, held on the
-- identity and on every version, so the confirmer does not move under it.
-- Identity is the pain plus the title in its normal form, so a second proposal
-- of the same solution to the same pain finds the first.
--
-- References are held as public ids (PAIN-, EXP-, SVC-, TXP-), checked to exist
-- when proposed, as ADR-070's are.
--
-- Nothing existing is rewritten: there are no rows to migrate.

CREATE SEQUENCE solution_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- solution: stable identity; the content is in its versions.
-- ---------------------------------------------------------------------------
CREATE TABLE solution (
    id               UUID          PRIMARY KEY,
    public_id        VARCHAR(32)   NOT NULL,
    -- Half of the identity: the pain it answers.
    pain_ref         VARCHAR(32)   NOT NULL,
    -- The pain's area when first proposed: whose authority decides.
    domain_code      VARCHAR(64)   NOT NULL,
    -- The other half: the title in the citation matcher's normal form.
    normalized_title VARCHAR(400)  NOT NULL,
    created_by       VARCHAR(160)  NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL,
    archived_by      VARCHAR(160),
    archived_at      TIMESTAMPTZ,
    archive_reason   TEXT,
    CONSTRAINT ux_solution_public_id UNIQUE (public_id),
    CONSTRAINT ck_solution_public_id CHECK (public_id ~ '^SOL-[0-9]{8}$'),
    CONSTRAINT ck_solution_pain_ref CHECK (pain_ref ~ '^PAIN-[0-9]{8}$'),
    CONSTRAINT ck_solution_title_present CHECK (length(btrim(normalized_title)) > 0),
    CONSTRAINT ck_solution_archive_recorded CHECK (
        (archived_at IS NULL AND archived_by IS NULL)
        OR (archived_at IS NOT NULL AND archived_by IS NOT NULL AND archive_reason IS NOT NULL))
);

CREATE UNIQUE INDEX ux_solution_identity ON solution (pain_ref, normalized_title) WHERE archived_at IS NULL;
CREATE INDEX ix_solution_pain ON solution (pain_ref);

-- ---------------------------------------------------------------------------
-- solution_version: one immutable wording of the solution.
-- ---------------------------------------------------------------------------
CREATE TABLE solution_version (
    id                       UUID          PRIMARY KEY,
    solution_id              UUID          NOT NULL REFERENCES solution (id),
    version                  BIGINT        NOT NULL,
    pain_ref                 VARCHAR(32)   NOT NULL,
    -- The experience the pain is felt in, or the one the solution remedies.
    experience_ref           VARCHAR(32),
    -- REMEDY (of an existing experience), NEW_EXPERIENCE, EXTENSION.
    kind                     VARCHAR(32)   NOT NULL,
    title                    TEXT          NOT NULL,
    -- The solution in one or two sentences.
    summary                  TEXT          NOT NULL,
    how_it_removes_the_pain  TEXT          NOT NULL,
    steps                    TEXT[]        NOT NULL DEFAULT '{}',
    -- Capability registry ids, as an experience names them (free strings).
    capability_refs          TEXT[]        NOT NULL DEFAULT '{}',
    service_refs             TEXT[]        NOT NULL DEFAULT '{}',
    transaction_pattern_refs TEXT[]        NOT NULL DEFAULT '{}',
    expected_outcome         TEXT,
    -- Whom it serves, in words.
    proposed_for             TEXT,
    domain_code              VARCHAR(64)   NOT NULL,
    -- The session the person's words came from (quote provenance).
    session_ref              VARCHAR(32),
    -- {"quotes": [...], "turns": [...]} as proposed; resolvable citations
    -- live in object_source_ref (SOLUTION_VERSION).
    evidence                 JSONB         NOT NULL DEFAULT '{}',
    classification           VARCHAR(32)   NOT NULL,
    state                    VARCHAR(32)   NOT NULL,
    supersedes_version       BIGINT,
    content_hash             VARCHAR(64)   NOT NULL,
    proposed_by              VARCHAR(160)  NOT NULL,
    proposed_at              TIMESTAMPTZ   NOT NULL,
    validated_by             VARCHAR(160),
    validated_at             TIMESTAMPTZ,
    rejection_reason         TEXT,
    origin                   VARCHAR(32)   NOT NULL,
    confidence               NUMERIC(5, 4),
    external_ref             VARCHAR(32),
    record_version           BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ux_solution_version UNIQUE (solution_id, version),
    CONSTRAINT ck_solution_version_positive CHECK (version >= 1),
    CONSTRAINT ck_solution_version_title CHECK (length(btrim(title)) > 0),
    CONSTRAINT ck_solution_version_summary CHECK (length(btrim(summary)) > 0),
    CONSTRAINT ck_solution_version_how CHECK (length(btrim(how_it_removes_the_pain)) > 0),
    CONSTRAINT ck_solution_kind CHECK (kind IN ('REMEDY', 'NEW_EXPERIENCE', 'EXTENSION')),
    -- A remedy or an extension is of an experience, and names it.
    CONSTRAINT ck_solution_kind_experience CHECK (kind = 'NEW_EXPERIENCE' OR experience_ref IS NOT NULL),
    CONSTRAINT ck_solution_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    CONSTRAINT ck_solution_classification CHECK (
        classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT ck_solution_origin CHECK (origin IN ('PERSON', 'AGENT', 'EXTERNAL_AGENT')),
    CONSTRAINT ck_solution_external CHECK (
        (origin = 'EXTERNAL_AGENT' AND external_ref ~ '^ENR-[0-9]{8}$' AND confidence = 0.5)
        OR (origin <> 'EXTERNAL_AGENT' AND external_ref IS NULL AND confidence IS NULL)),
    CONSTRAINT ck_solution_rejection_reason CHECK (state <> 'REJECTED' OR rejection_reason IS NOT NULL)
);

CREATE UNIQUE INDEX ux_solution_confirmed ON solution_version (solution_id) WHERE state = 'CONFIRMED';
CREATE UNIQUE INDEX ux_solution_proposed ON solution_version (solution_id) WHERE state = 'PROPOSED';
CREATE INDEX ix_solution_version_state ON solution_version (state);
CREATE INDEX ix_solution_version_experience ON solution_version (experience_ref);

COMMENT ON TABLE solution IS
    'ADR-071 Solution proposal (SOL-): what an agent (Labeeb) or a person proposes against a pain (PAIN-). '
    'Identity here; content in solution_version. A proposal is not truth until a person confirms it.';

-- ---------------------------------------------------------------------------
-- The governance whitelists learn the new object.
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
                    'ASPECT_AUTHORITY_MAP_VERSION', 'CAPABILITY_CLASS_BINDING',
                    'TRANSACTION_PATTERN_VERSION', 'SERVICE_VERSION',
                    'SOLUTION_VERSION'));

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
        'OPPORTUNITY_PROPOSED', 'OPPORTUNITY_CONFIRMED', 'OPPORTUNITY_REJECTED',
        'OPPORTUNITY_ARCHIVED', 'OPPORTUNITY_MOVED',
        'TRANSACTION_PATTERN_PROPOSED', 'TRANSACTION_PATTERN_CONFIRMED',
        'TRANSACTION_PATTERN_SUPERSEDED', 'TRANSACTION_PATTERN_REJECTED',
        'TRANSACTION_PATTERN_ARCHIVED',
        'SERVICE_PROPOSED', 'SERVICE_CONFIRMED', 'SERVICE_SUPERSEDED',
        'SERVICE_REJECTED', 'SERVICE_ARCHIVED',
        'SOLUTION_PROPOSED', 'SOLUTION_CONFIRMED', 'SOLUTION_SUPERSEDED',
        'SOLUTION_REJECTED', 'SOLUTION_ARCHIVED',
        'PROJECTION_REBUILD_REQUESTED'));
