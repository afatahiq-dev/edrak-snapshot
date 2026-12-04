-- Edrak V070: the Pain register (ADR-046 amendment 1, the owner's decision of
-- 12 October 2026).
--
-- Specification references:
--   isc-ontology-v1.md §2   definitions (Pain; Relationship; Ontology)
--   isc-ontology-v1.md §3   Pain identity: the core statement in the person's
--                           words + the area; same pain only by a person's
--                           confirmed merge, never by similarity
--   isc-ontology-v1.md §4.1 isc.pain — only FELT_IN, FELT_LEAVING,
--                           FELT_ENTERING and REMOVES in this cut
--   isc-ontology-v1.md §5   governance: instance authority is the areas';
--                           cross-area edges need every affected area's
--                           confirmer; agents never confirm; every edge carries
--                           ontology id + version and is immutable under the
--                           semantics it was confirmed under
--   isc-ontology-v1.md §6   provenance; only ASSERTED is written in this cut
--   isc-ontology-v1.md §13  storage
--
-- What this migration deliberately does NOT do (ruling M(c), still held): no
-- column, table or trigger here feeds a semantic projection. Pains are never
-- embedded, never in A1's denominator, never in existing recall, and nothing
-- here is projected to Neo4j. The outbox events added below are declared
-- affectsProjections = false for that reason.

CREATE SEQUENCE pain_public_id_seq START 1;
CREATE SEQUENCE pain_relationship_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- pain: stable identity. No content, for the reason persona and experience
-- hold none: the words may be refined in a new version and remain this pain.
--
-- A merge is recorded on the pain that disappears: merged_into names the pain
-- that survives, and the merged pain's live version is archived. A merged pain
-- is never deleted, so a citation or audit row that names it still resolves.
-- ---------------------------------------------------------------------------
CREATE TABLE pain (
    id            UUID         PRIMARY KEY,
    public_id     VARCHAR(32)  NOT NULL,
    created_by    VARCHAR(160) NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    archived_by   VARCHAR(160),
    archived_at   TIMESTAMPTZ,
    archive_reason TEXT,
    merged_into   UUID         REFERENCES pain (id),
    merged_by     VARCHAR(160),
    merged_at     TIMESTAMPTZ,
    merge_reason  TEXT,
    CONSTRAINT ux_pain_public_id UNIQUE (public_id),
    CONSTRAINT ck_pain_public_id CHECK (public_id ~ '^PAIN-[0-9]{8}$'),
    CONSTRAINT ck_pain_not_merged_into_itself CHECK (merged_into IS NULL OR merged_into <> id),
    CONSTRAINT ck_pain_merge_recorded CHECK (
        (merged_into IS NULL AND merged_by IS NULL AND merged_at IS NULL)
        OR (merged_into IS NOT NULL AND merged_by IS NOT NULL AND merged_at IS NOT NULL
            AND merge_reason IS NOT NULL)),
    CONSTRAINT ck_pain_archive_recorded CHECK (
        (archived_at IS NULL AND archived_by IS NULL)
        OR (archived_at IS NOT NULL AND archived_by IS NOT NULL))
);
CREATE INDEX ix_pain_merged_into ON pain (merged_into) WHERE merged_into IS NOT NULL;

-- ---------------------------------------------------------------------------
-- pain_version: one immutable wording of the pain, in the person's words.
-- ---------------------------------------------------------------------------
CREATE TABLE pain_version (
    id                 UUID         PRIMARY KEY,
    pain_id            UUID         NOT NULL REFERENCES pain (id),
    version            BIGINT       NOT NULL,
    -- The person's words, verbatim. Never a paraphrase by an agent: identity
    -- (§3) is this statement plus the area.
    statement          TEXT         NOT NULL,
    -- BCP-47 tag, e.g. ar, en, ar-IQ. The statement is kept in the language it
    -- was spoken in; a translation is a different statement.
    statement_language VARCHAR(16)  NOT NULL,
    -- The governed area (a confirmed knowledge_domain code) the pain belongs
    -- to, and whose confirmer decides it.
    area_code          VARCHAR(64)  NOT NULL,
    persona_codes      TEXT[]       NOT NULL DEFAULT '{}',
    -- Who feels it, as the person said it. Free text on purpose: the felt-by
    -- is testimony, not a persona reference.
    felt_by            TEXT,
    classification     VARCHAR(32)  NOT NULL,
    state              VARCHAR(32)  NOT NULL,
    supersedes_version BIGINT,
    content_hash       VARCHAR(64)  NOT NULL,
    proposed_by        VARCHAR(160) NOT NULL,
    proposed_at        TIMESTAMPTZ  NOT NULL,
    validated_by       VARCHAR(160),
    validated_at       TIMESTAMPTZ,
    rejection_reason   TEXT,
    origin             VARCHAR(32)  NOT NULL,
    -- The console chat id, agent-conversation session id, or review reference
    -- the pain was proposed from; null only for SEED.
    origin_ref         VARCHAR(128),
    record_version     BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_pain_version UNIQUE (pain_id, version),
    CONSTRAINT ck_pain_version_positive CHECK (version >= 1),
    CONSTRAINT ck_pain_statement_present CHECK (length(btrim(statement)) > 0),
    CONSTRAINT ck_pain_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    CONSTRAINT ck_pain_classification CHECK (
        classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT ck_pain_origin CHECK (
        origin IN ('CONVERSATION', 'AGENT_CONVERSATION', 'REVIEW', 'SEED')),
    CONSTRAINT ck_pain_origin_ref CHECK (origin = 'SEED' OR origin_ref IS NOT NULL),
    CONSTRAINT ck_pain_rejection_reason CHECK (state <> 'REJECTED' OR rejection_reason IS NOT NULL)
);

CREATE UNIQUE INDEX ux_pain_confirmed ON pain_version (pain_id) WHERE state = 'CONFIRMED';
-- The no-duplicates rule: one pending wording per pain at a time.
CREATE UNIQUE INDEX ux_pain_proposed ON pain_version (pain_id) WHERE state = 'PROPOSED';
CREATE INDEX ix_pain_version_area_state ON pain_version (area_code, state);
CREATE INDEX ix_pain_version_personas ON pain_version USING GIN (persona_codes);

COMMENT ON TABLE pain IS
    'ISC Ontology v1 §3 Pain (PAIN-), canonical. Not semantically projected: '
    'ruling M(c) holds until O1 qualifies a separate typed projection.';

-- ---------------------------------------------------------------------------
-- ontology_relation_type: the registry rows for isc.pain v1, this cut only.
--
-- Defining a type is the wildcard authority's act (§5); there is no route that
-- writes this table. A new type or a new version arrives by migration, with
-- the Knowledge Office's decision, never from a conversation.
-- ---------------------------------------------------------------------------
CREATE TABLE ontology_relation_type (
    ontology_id      VARCHAR(64)  NOT NULL,
    ontology_version INTEGER      NOT NULL,
    relation_type    VARCHAR(64)  NOT NULL,
    domain_kind      VARCHAR(32)  NOT NULL,
    range_kind       VARCHAR(32)  NOT NULL,
    description      TEXT         NOT NULL,
    CONSTRAINT pk_ontology_relation_type PRIMARY KEY (ontology_id, ontology_version, relation_type),
    CONSTRAINT ck_ontology_relation_kinds CHECK (
        domain_kind IN ('PAIN', 'EXPERIENCE') AND range_kind IN ('PAIN', 'EXPERIENCE'))
);

INSERT INTO ontology_relation_type
    (ontology_id, ontology_version, relation_type, domain_kind, range_kind, description) VALUES
    ('isc.pain', 1, 'FELT_IN', 'PAIN', 'EXPERIENCE',
     'The person meets this pain inside this experience. Many-to-many.'),
    ('isc.pain', 1, 'FELT_LEAVING', 'PAIN', 'EXPERIENCE',
     'The pain begins as the person leaves this experience. With FELT_ENTERING on another experience it places the pain between two kernels: a seam pain.'),
    ('isc.pain', 1, 'FELT_ENTERING', 'PAIN', 'EXPERIENCE',
     'The pain is met as the person enters this experience.'),
    ('isc.pain', 1, 'REMOVES', 'EXPERIENCE', 'PAIN',
     'This experience is built to remove this pain. An experience may remove several pains; ECD-001 gate 2 asks whether it does.');

-- ---------------------------------------------------------------------------
-- pain_relationship: an evidenced edge between one pain and one experience.
--
-- The edge is stored pain-first whatever its direction (pain_id, experience_id);
-- the direction is the relation type's (FELT_* run Pain -> Experience, REMOVES
-- runs Experience -> Pain). The experience is referenced by its identity, not a
-- version: the edge is about the experience, and §5 archives it when an end is
-- superseded and not re-asserted.
--
-- Immutable once decided: ontology_id, ontology_version, relation_type, the two
-- ends, provenance and evidence never change. A merge re-points by archiving
-- this row and writing a new one whose repointed_from names it.
-- ---------------------------------------------------------------------------
CREATE TABLE pain_relationship (
    id                  UUID         PRIMARY KEY,
    public_id           VARCHAR(32)  NOT NULL,
    ontology_id         VARCHAR(64)  NOT NULL,
    ontology_version    INTEGER      NOT NULL,
    relation_type       VARCHAR(64)  NOT NULL,
    pain_id             UUID         NOT NULL REFERENCES pain (id),
    experience_id       UUID         NOT NULL REFERENCES experience (id),
    state               VARCHAR(32)  NOT NULL,
    provenance          VARCHAR(32)  NOT NULL,
    -- {"quote": "...", "speakerFunction": "...", "sourceRefs": ["..."]}: the
    -- words as proposed. Resolvable citations live in object_source_ref
    -- (object_type PAIN_RELATIONSHIP), as for every other governed object.
    evidence            JSONB        NOT NULL,
    -- The areas whose confirmers must each confirm (§5), fixed when the edge
    -- is proposed: the pain's area plus the experience's areas. Snapshotted so
    -- the bar cannot move under a half-confirmed edge.
    affected_area_codes TEXT[]       NOT NULL,
    origin              VARCHAR(32)  NOT NULL,
    origin_ref          VARCHAR(128),
    proposed_by         VARCHAR(160) NOT NULL,
    proposed_at         TIMESTAMPTZ  NOT NULL,
    confirmed_at        TIMESTAMPTZ,
    rejected_by         VARCHAR(160),
    rejected_at         TIMESTAMPTZ,
    rejection_reason    TEXT,
    archived_by         VARCHAR(160),
    archived_at         TIMESTAMPTZ,
    archive_reason      TEXT,
    repointed_from      UUID         REFERENCES pain_relationship (id),
    record_version      BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_pain_relationship_public_id UNIQUE (public_id),
    CONSTRAINT ck_pain_relationship_public_id CHECK (public_id ~ '^PREL-[0-9]{8}$'),
    CONSTRAINT fk_pain_relationship_type FOREIGN KEY (ontology_id, ontology_version, relation_type)
        REFERENCES ontology_relation_type (ontology_id, ontology_version, relation_type),
    CONSTRAINT ck_pain_relationship_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'REJECTED', 'ARCHIVED')),
    CONSTRAINT ck_pain_relationship_provenance CHECK (
        provenance IN ('ASSERTED', 'INFERRED', 'OBSERVED', 'LEARNED')),
    -- This cut writes ASSERTED only. INFERRED is never canonical (§6); OBSERVED
    -- and LEARNED arrive with the rules that produce them. Widening this is a
    -- migration, not a code path.
    CONSTRAINT ck_pain_relationship_asserted_only CHECK (provenance = 'ASSERTED'),
    CONSTRAINT ck_pain_relationship_evidence_quote CHECK (
        jsonb_typeof(evidence -> 'quote') = 'string'
        AND length(btrim(evidence ->> 'quote')) > 0),
    CONSTRAINT ck_pain_relationship_areas CHECK (cardinality(affected_area_codes) >= 1),
    CONSTRAINT ck_pain_relationship_origin CHECK (
        origin IN ('CONVERSATION', 'AGENT_CONVERSATION', 'REVIEW', 'SEED')),
    CONSTRAINT ck_pain_relationship_rejected CHECK (
        state <> 'REJECTED' OR (rejected_by IS NOT NULL AND rejection_reason IS NOT NULL)),
    CONSTRAINT ck_pain_relationship_confirmed CHECK (state <> 'CONFIRMED' OR confirmed_at IS NOT NULL)
);

-- One live edge per (type, pain, experience) — the no-duplicates rule.
CREATE UNIQUE INDEX ux_pain_relationship_live
    ON pain_relationship (relation_type, pain_id, experience_id)
    WHERE state IN ('PROPOSED', 'CONFIRMED');
CREATE INDEX ix_pain_relationship_pain ON pain_relationship (pain_id);
CREATE INDEX ix_pain_relationship_experience ON pain_relationship (experience_id);
CREATE INDEX ix_pain_relationship_state ON pain_relationship (state);

-- ---------------------------------------------------------------------------
-- pain_relationship_confirmation: who confirmed for which area.
--
-- The edge becomes CONFIRMED when every code in affected_area_codes has a row
-- here. One row per area; a person may confirm for several areas they hold
-- authority over, each recorded separately. Agents never appear here.
-- ---------------------------------------------------------------------------
CREATE TABLE pain_relationship_confirmation (
    id              UUID         PRIMARY KEY,
    relationship_id UUID         NOT NULL REFERENCES pain_relationship (id),
    area_code       VARCHAR(64)  NOT NULL,
    confirmed_by    VARCHAR(160) NOT NULL,
    confirmed_at    TIMESTAMPTZ  NOT NULL,
    reason          TEXT,
    CONSTRAINT ux_pain_relationship_confirmation UNIQUE (relationship_id, area_code)
);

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
                    'PAIN_VERSION', 'PAIN_RELATIONSHIP'));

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
        'PROJECTION_REBUILD_REQUESTED'));
