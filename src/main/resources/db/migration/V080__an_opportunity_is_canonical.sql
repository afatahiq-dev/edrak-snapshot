-- BAIP-001 D-9, DECIDED (Architecture, 14 October 2026, relayed by the owner;
-- ADR-059): the opportunity (OPP-) is a new canonical object between a confirmed
-- demanded experience and a build request (BLD-), with the lifecycle of §12A.2.
--
-- V077 built it as working state "pending Architecture D-9" and said promoting
-- it would be a rename and a versioning, not a redesign. This is that
-- versioning. The opportunity row keeps its identity, its wire shape as last
-- evaluated and its lifecycle (CANDIDATE -> QUALIFIED -> OFFERED -> TAKEN_UP ->
-- BUILD_REQUESTED -> BUILT, or DECLINED / WITHDRAWN), exactly as before; no
-- column is renamed and no state changes meaning.
--
-- What it gains is versions, governed like every other versioned object
-- (LifecycleState). A version is one immutable snapshot of the wire shape that
-- EdrakQi put to a person:
--   * EdrakQi proposes one when the candidate rule first holds, and again when
--     an evaluation changes what a candidate shows (PROPOSED);
--   * QUALIFIED is the confirmation: a person with authority over the area
--     confirms the latest proposed version, and older ones are overtaken
--     (REJECTED, as an experience's older proposals are);
--   * a withdrawal rejects what was pending and archives what was confirmed.
-- After qualification the register keeps counting demand on the row, as V077
-- did; the confirmed version stands as what the person qualified.
--
-- The content hash is computed by PostgreSQL over the shape's jsonb text, here
-- and by the application alike, so an existing row and a new one are hashed the
-- same way and an unchanged evaluation never cuts a version.

CREATE TABLE opportunity_version (
    id                 UUID          PRIMARY KEY,
    opportunity_id     UUID          NOT NULL REFERENCES opportunity (id),
    version            BIGINT        NOT NULL,
    state              VARCHAR(32)   NOT NULL,
    -- The demanded experience at the version the rule was decided on.
    experience_version BIGINT        NOT NULL,
    -- The wire shape of §12A.2 as it was put to the person: experience, folded
    -- experiences, domain, areas, component, pain, challenges, demand,
    -- completeness, outside suggestions, sessions, objectives, captured by.
    shape              JSONB         NOT NULL,
    content_hash       VARCHAR(64)   NOT NULL,
    supersedes_version BIGINT,
    proposed_by        VARCHAR(160)  NOT NULL,
    proposed_at        TIMESTAMPTZ   NOT NULL,
    validated_by       VARCHAR(160),
    validated_at       TIMESTAMPTZ,
    rejection_reason   TEXT,
    record_version     BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ux_opportunity_version UNIQUE (opportunity_id, version),
    CONSTRAINT ck_opportunity_version_positive CHECK (version >= 1),
    CONSTRAINT ck_opportunity_version_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    CONSTRAINT ck_opportunity_version_rejection CHECK (state <> 'REJECTED' OR rejection_reason IS NOT NULL),
    CONSTRAINT ck_opportunity_version_validated CHECK (
        state = 'PROPOSED' OR (validated_by IS NOT NULL AND validated_at IS NOT NULL))
);

CREATE UNIQUE INDEX ux_opportunity_confirmed ON opportunity_version (opportunity_id) WHERE state = 'CONFIRMED';
CREATE INDEX ix_opportunity_version_state ON opportunity_version (state);

COMMENT ON TABLE opportunity IS
    'BAIP-001 §12A.2 Opportunity (OPP-), canonical since D-9 (ADR-059): identity, lifecycle and the '
    'wire shape as last evaluated. Its versions are in opportunity_version.';

-- ---------------------------------------------------------------------------
-- Every opportunity already on the record gains version 1: the shape the row
-- holds now. Its standing follows what a person already did to it:
--   CANDIDATE                         -> PROPOSED (nobody has decided it)
--   qualified, and not withdrawn      -> CONFIRMED by the person who qualified it
--   qualified, then withdrawn         -> ARCHIVED by the person who qualified it
--   withdrawn before qualification    -> REJECTED by the person who withdrew it
-- Forward-safe: an insert per existing row, nothing updated or deleted.
-- ---------------------------------------------------------------------------
INSERT INTO opportunity_version (id, opportunity_id, version, state, experience_version, shape, content_hash,
                                 proposed_by, proposed_at, validated_by, validated_at, rejection_reason)
SELECT gen_random_uuid(), o.id, 1,
       CASE
           WHEN o.state = 'CANDIDATE' THEN 'PROPOSED'
           WHEN o.state = 'WITHDRAWN' AND o.qualified_at IS NOT NULL THEN 'ARCHIVED'
           WHEN o.state = 'WITHDRAWN' THEN 'REJECTED'
           ELSE 'CONFIRMED'
       END,
       o.experience_version,
       s.shape,
       encode(sha256(convert_to(s.shape::text, 'UTF8')), 'hex'),
       'edrakqi', o.created_at,
       CASE
           WHEN o.state = 'CANDIDATE' THEN NULL
           WHEN o.qualified_at IS NOT NULL THEN coalesce(o.qualified_by, 'unrecorded')
           ELSE coalesce(o.withdrawn_by, 'unrecorded')
       END,
       CASE
           WHEN o.state = 'CANDIDATE' THEN NULL
           WHEN o.qualified_at IS NOT NULL THEN o.qualified_at
           ELSE coalesce(o.withdrawn_at, o.updated_at)
       END,
       CASE
           WHEN o.state = 'WITHDRAWN' AND o.qualified_at IS NULL THEN coalesce(o.withdraw_reason, 'withdrawn')
       END
FROM opportunity o
CROSS JOIN LATERAL (SELECT jsonb_build_object(
        'experience', o.experience_public_id,
        'experienceVersion', o.experience_version,
        'foldedExperiences', to_jsonb(o.folded_experiences),
        'domain', o.domain_code,
        'areas', to_jsonb(o.areas),
        'crossDomain', o.cross_domain,
        'component', o.component,
        'pain', o.pain,
        'challenges', o.challenges,
        'demand', o.demand,
        'completeness', o.completeness,
        'outsideSuggestions', to_jsonb(o.outside_suggestions),
        'sessions', to_jsonb(o.sessions),
        'objectives', to_jsonb(o.objectives),
        'capturedBy', o.captured_by) AS shape) s
WHERE NOT EXISTS (SELECT 1 FROM opportunity_version v WHERE v.opportunity_id = o.id);

-- ---------------------------------------------------------------------------
-- The governance whitelists learn the opportunity's versions and events.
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
                    'OPPORTUNITY_VERSION'));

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
        'PROJECTION_REBUILD_REQUESTED'));
