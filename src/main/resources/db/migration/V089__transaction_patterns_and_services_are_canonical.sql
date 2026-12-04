-- ADR-070 (PROPOSED), serving ADR-069: the owner's identity of 17 October 2026
-- names transaction patterns "the real value" of breaking a domain down, beside
-- experiences and services. Neither had an object; an agent told to bring one
-- found no tool and no table. This migration gives both a canonical identity.
--
--   * A transaction pattern (TXP-) is how value changes hands in an experience:
--     the parties, who gives what to whom and when, the ordered steps (order,
--     offer, accept, pay, hold, deliver, verify, release, refund, dispute,
--     settle), where money flows, how it settles, the trust and dispute rules,
--     who carries which risk, and where else in the world it is seen.
--   * A service (SVC-) is something a domain offers that experiences use: a
--     name, a description, its domain, optionally the component (COMP-) it
--     belongs to, the experiences it serves and the capabilities it rests on.
--
-- Governed like every versioned object (LifecycleState): agents propose (Nawaar
-- with its experts; Helix's suggestions through the enrichment path, origin
-- EXTERNAL_AGENT at confidence 0.5 with the ENR- request); a person with
-- validate authority over the object's domains confirms or rejects; never an
-- agent. Identity is the (first) domain plus the name in its normal form, as a
-- component's is, so a second proposal of the same pattern finds the first.
--
-- References are held as public ids (EXP-, SVC-, COMP-), checked to exist when
-- proposed: the version is about them at the moment it was proposed, and a
-- reference that later names a retired object still resolves to its history.
--
-- Nothing existing is rewritten: there are no rows to migrate.

CREATE SEQUENCE transaction_pattern_public_id_seq START 1;
CREATE SEQUENCE service_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- transaction_pattern: stable identity; the content is in its versions.
-- ---------------------------------------------------------------------------
CREATE TABLE transaction_pattern (
    id               UUID          PRIMARY KEY,
    public_id        VARCHAR(32)   NOT NULL,
    -- Half of the identity: the first governed domain the pattern was filed under.
    domain_code      VARCHAR(64)   NOT NULL,
    -- The other half: the name in the citation matcher's normal form.
    normalized_name  VARCHAR(400)  NOT NULL,
    created_by       VARCHAR(160)  NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL,
    archived_by      VARCHAR(160),
    archived_at      TIMESTAMPTZ,
    archive_reason   TEXT,
    CONSTRAINT ux_transaction_pattern_public_id UNIQUE (public_id),
    CONSTRAINT ck_transaction_pattern_public_id CHECK (public_id ~ '^TXP-[0-9]{8}$'),
    CONSTRAINT ck_transaction_pattern_name_present CHECK (length(btrim(normalized_name)) > 0),
    CONSTRAINT ck_transaction_pattern_archive_recorded CHECK (
        (archived_at IS NULL AND archived_by IS NULL)
        OR (archived_at IS NOT NULL AND archived_by IS NOT NULL AND archive_reason IS NOT NULL))
);

CREATE UNIQUE INDEX ux_transaction_pattern_identity ON transaction_pattern (domain_code, normalized_name)
    WHERE archived_at IS NULL;

-- ---------------------------------------------------------------------------
-- transaction_pattern_version: one immutable wording of the pattern.
-- ---------------------------------------------------------------------------
CREATE TABLE transaction_pattern_version (
    id                 UUID          PRIMARY KEY,
    pattern_id         UUID          NOT NULL REFERENCES transaction_pattern (id),
    version            BIGINT        NOT NULL,
    name               TEXT          NOT NULL,
    -- What is transacted, in one sentence.
    summary            TEXT          NOT NULL,
    -- Governed domains (DomainGuard); every one's confirmer must agree.
    domain_codes       TEXT[]        NOT NULL,
    -- [{"role", "description"}]
    parties            JSONB         NOT NULL DEFAULT '[]',
    -- [{"from", "to", "what", "when"}]: value given by whom to whom.
    exchanges          JSONB         NOT NULL DEFAULT '[]',
    -- [{"order", "actor", "action", "kind"}], ordered; kind is ORDER, OFFER,
    -- ACCEPT, PAY, HOLD, DELIVER, VERIFY, RELEASE, REFUND, DISPUTE, SETTLE, OTHER.
    steps              JSONB         NOT NULL DEFAULT '[]',
    money_flow         TEXT,
    settlement         TEXT,
    trust_rules        TEXT[]        NOT NULL DEFAULT '{}',
    dispute_rules      TEXT[]        NOT NULL DEFAULT '{}',
    -- [{"risk", "carriedBy"}]
    risk_carriers      JSONB         NOT NULL DEFAULT '[]',
    -- Where else in the world it is seen (an outside agent's suggestions say so).
    seen_in            TEXT[]        NOT NULL DEFAULT '{}',
    experience_refs    TEXT[]        NOT NULL DEFAULT '{}',
    service_refs       TEXT[]        NOT NULL DEFAULT '{}',
    -- {"quotes": [...], "turns": ["SES-...#t3"]} as proposed; resolvable
    -- citations live in object_source_ref (TRANSACTION_PATTERN_VERSION).
    evidence           JSONB         NOT NULL DEFAULT '{}',
    classification     VARCHAR(32)   NOT NULL,
    state              VARCHAR(32)   NOT NULL,
    supersedes_version BIGINT,
    content_hash       VARCHAR(64)   NOT NULL,
    proposed_by        VARCHAR(160)  NOT NULL,
    proposed_at        TIMESTAMPTZ   NOT NULL,
    validated_by       VARCHAR(160),
    validated_at       TIMESTAMPTZ,
    rejection_reason   TEXT,
    origin             VARCHAR(32)   NOT NULL,
    origin_ref         VARCHAR(128),
    confidence         NUMERIC(5, 4),
    external_ref       VARCHAR(32),
    record_version     BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ux_transaction_pattern_version UNIQUE (pattern_id, version),
    CONSTRAINT ck_transaction_pattern_version_positive CHECK (version >= 1),
    CONSTRAINT ck_transaction_pattern_version_name CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_transaction_pattern_version_summary CHECK (length(btrim(summary)) > 0),
    CONSTRAINT ck_transaction_pattern_version_domains CHECK (cardinality(domain_codes) >= 1),
    CONSTRAINT ck_transaction_pattern_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    CONSTRAINT ck_transaction_pattern_classification CHECK (
        classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT ck_transaction_pattern_origin CHECK (origin IN ('PERSON', 'AGENT', 'EXTERNAL_AGENT')),
    -- An outside agent's suggestion names its ENR- request and carries 0.5,
    -- proposed and adopted alike (ExternalSuggestion); nothing else does.
    CONSTRAINT ck_transaction_pattern_external CHECK (
        (origin = 'EXTERNAL_AGENT' AND external_ref ~ '^ENR-[0-9]{8}$' AND confidence = 0.5)
        OR (origin <> 'EXTERNAL_AGENT' AND external_ref IS NULL AND confidence IS NULL)),
    CONSTRAINT ck_transaction_pattern_rejection_reason CHECK (state <> 'REJECTED' OR rejection_reason IS NOT NULL)
);

CREATE UNIQUE INDEX ux_transaction_pattern_confirmed ON transaction_pattern_version (pattern_id)
    WHERE state = 'CONFIRMED';
CREATE UNIQUE INDEX ux_transaction_pattern_proposed ON transaction_pattern_version (pattern_id)
    WHERE state = 'PROPOSED';
CREATE INDEX ix_transaction_pattern_version_state ON transaction_pattern_version (state);
CREATE INDEX ix_transaction_pattern_version_experiences ON transaction_pattern_version USING gin (experience_refs);
CREATE INDEX ix_transaction_pattern_version_services ON transaction_pattern_version USING gin (service_refs);

COMMENT ON TABLE transaction_pattern IS
    'ADR-070 Transaction pattern (TXP-): how value changes hands in an experience, the real value of a '
    'domain broken down (ADR-069). Identity here; content in transaction_pattern_version.';

-- ---------------------------------------------------------------------------
-- business_service: stable identity of a service (SVC-). "service" is the
-- word the owner uses; the table says business_ to keep it apart from every
-- technical service in the codebase.
-- ---------------------------------------------------------------------------
CREATE TABLE business_service (
    id               UUID          PRIMARY KEY,
    public_id        VARCHAR(32)   NOT NULL,
    domain_code      VARCHAR(64)   NOT NULL,
    normalized_name  VARCHAR(400)  NOT NULL,
    created_by       VARCHAR(160)  NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL,
    archived_by      VARCHAR(160),
    archived_at      TIMESTAMPTZ,
    archive_reason   TEXT,
    CONSTRAINT ux_business_service_public_id UNIQUE (public_id),
    CONSTRAINT ck_business_service_public_id CHECK (public_id ~ '^SVC-[0-9]{8}$'),
    CONSTRAINT ck_business_service_name_present CHECK (length(btrim(normalized_name)) > 0),
    CONSTRAINT ck_business_service_archive_recorded CHECK (
        (archived_at IS NULL AND archived_by IS NULL)
        OR (archived_at IS NOT NULL AND archived_by IS NOT NULL AND archive_reason IS NOT NULL))
);

CREATE UNIQUE INDEX ux_business_service_identity ON business_service (domain_code, normalized_name)
    WHERE archived_at IS NULL;

CREATE TABLE business_service_version (
    id                 UUID          PRIMARY KEY,
    service_id         UUID          NOT NULL REFERENCES business_service (id),
    version            BIGINT        NOT NULL,
    name               TEXT          NOT NULL,
    description        TEXT,
    -- The COMP- it belongs to, when named; checked to exist when proposed.
    component_ref      VARCHAR(32),
    experience_refs    TEXT[]        NOT NULL DEFAULT '{}',
    -- Capability registry ids, as an experience names them (free strings).
    capability_refs    TEXT[]        NOT NULL DEFAULT '{}',
    evidence           JSONB         NOT NULL DEFAULT '{}',
    classification     VARCHAR(32)   NOT NULL,
    state              VARCHAR(32)   NOT NULL,
    supersedes_version BIGINT,
    content_hash       VARCHAR(64)   NOT NULL,
    proposed_by        VARCHAR(160)  NOT NULL,
    proposed_at        TIMESTAMPTZ   NOT NULL,
    validated_by       VARCHAR(160),
    validated_at       TIMESTAMPTZ,
    rejection_reason   TEXT,
    origin             VARCHAR(32)   NOT NULL,
    origin_ref         VARCHAR(128),
    confidence         NUMERIC(5, 4),
    external_ref       VARCHAR(32),
    record_version     BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ux_business_service_version UNIQUE (service_id, version),
    CONSTRAINT ck_business_service_version_positive CHECK (version >= 1),
    CONSTRAINT ck_business_service_version_name CHECK (length(btrim(name)) > 0),
    CONSTRAINT ck_business_service_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    CONSTRAINT ck_business_service_classification CHECK (
        classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT ck_business_service_origin CHECK (origin IN ('PERSON', 'AGENT', 'EXTERNAL_AGENT')),
    CONSTRAINT ck_business_service_external CHECK (
        (origin = 'EXTERNAL_AGENT' AND external_ref ~ '^ENR-[0-9]{8}$' AND confidence = 0.5)
        OR (origin <> 'EXTERNAL_AGENT' AND external_ref IS NULL AND confidence IS NULL)),
    CONSTRAINT ck_business_service_rejection_reason CHECK (state <> 'REJECTED' OR rejection_reason IS NOT NULL)
);

CREATE UNIQUE INDEX ux_business_service_confirmed ON business_service_version (service_id) WHERE state = 'CONFIRMED';
CREATE UNIQUE INDEX ux_business_service_proposed ON business_service_version (service_id) WHERE state = 'PROPOSED';
CREATE INDEX ix_business_service_version_state ON business_service_version (state);

COMMENT ON TABLE business_service IS
    'ADR-070 Service (SVC-): something a domain offers that experiences use. Identity here; content in '
    'business_service_version.';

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
                    'COMPONENT_VERSION', 'COMPONENT_COMPOSITION',
                    'OPPORTUNITY_VERSION',
                    'ASPECT_AUTHORITY_MAP_VERSION', 'CAPABILITY_CLASS_BINDING',
                    'TRANSACTION_PATTERN_VERSION', 'SERVICE_VERSION'));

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
        'PROJECTION_REBUILD_REQUESTED'));
