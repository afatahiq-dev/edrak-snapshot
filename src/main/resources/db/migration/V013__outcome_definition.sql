-- Edrak V013: OutcomeDefinition, and measurements that point at one (CC-3).
--
-- Specification references:
--   section 6.1   outcome_measurement — "metric/result tied to episode"
--   section 10.1  Outcome node label
--   section 10.2  EXPERIENCE -[:PRODUCES]-> OUTCOME
--   section 12    "desired business outcome"
--   section 25    non-functional targets, which are outcome definitions by
--                 another name
--
-- M10 let whoever recorded an episode supply the metric's meaning along with
-- its value: the code, the unit, the target and the direction all arrived in
-- the same payload. That is the right shape for the value and the wrong one for
-- everything else, because the value is an observation and the rest is a
-- standing enterprise commitment.
--
-- Four things went wrong with it, and the fourth is the serious one:
--
--   1. Nothing agreed the code. 'time_to_complete_seconds' and
--      'time-to-complete-seconds' were two metrics, aggregated separately,
--      forever.
--   2. Nothing agreed the unit. Two runtimes could report the same metric in
--      seconds and milliseconds, and the mean of those numbers is not a
--      quantity.
--   3. Nothing agreed the direction. One episode could declare
--      abandonment_rate LOWER_IS_BETTER and the next HIGHER_IS_BETTER, and a
--      learning drawn across them would be arithmetic on contradictory
--      judgements.
--   4. Nothing agreed the target. Whether an experience met its goal was
--      decided by what the runtime believed the target was at the moment it
--      reported -- so the enterprise's own commitment was being asserted by the
--      thing being measured. A target is a claim the business makes about
--      itself. It belongs on the governed side of the line, next to the
--      experience whose success it defines.
--
-- So the definition becomes a governed object, and a measurement pins the
-- version of the definition it was judged against, exactly as an episode pins
-- the experience version it ran. A target tightened next year does not silently
-- reclassify last year's evidence as failure.

CREATE SEQUENCE outcome_public_id_seq START 1;

CREATE TABLE outcome_definition (
    id         UUID         PRIMARY KEY,
    public_id  VARCHAR(32)  NOT NULL,
    -- The metric code a runtime reports. Part of the contract with the rest of
    -- the Factory, which is why it is here rather than invented per episode.
    code       VARCHAR(64)  NOT NULL,
    created_by VARCHAR(160) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_outcome_public_id UNIQUE (public_id),
    CONSTRAINT ux_outcome_code      UNIQUE (code)
);

CREATE TABLE outcome_definition_version (
    id                 UUID         PRIMARY KEY,
    outcome_id         UUID         NOT NULL REFERENCES outcome_definition (id),
    version            BIGINT       NOT NULL,
    name               VARCHAR(256) NOT NULL,
    -- What is actually being counted. A metric whose definition lives in
    -- somebody's head is a number two teams will compute differently.
    description        TEXT         NOT NULL,
    unit               VARCHAR(32)  NOT NULL,
    direction          VARCHAR(32)  NOT NULL,
    -- Null for an informational metric, and for one the enterprise measures
    -- without yet committing to a level. Absence of a target is a real state
    -- and is not the same as a target of zero.
    target_value       NUMERIC(18,6),
    domain_codes       TEXT[]       NOT NULL DEFAULT '{}',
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
    CONSTRAINT ux_outcome_version UNIQUE (outcome_id, version),
    CONSTRAINT ck_outcome_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    CONSTRAINT ck_outcome_direction CHECK (
        direction IN ('HIGHER_IS_BETTER', 'LOWER_IS_BETTER', 'INFORMATIONAL')),
    -- An informational metric with a target would manufacture pass and fail
    -- where neither applies, which is the thing INFORMATIONAL exists to avoid.
    CONSTRAINT ck_outcome_informational_has_no_target CHECK (
        direction <> 'INFORMATIONAL' OR target_value IS NULL)
);

CREATE UNIQUE INDEX ux_outcome_confirmed
    ON outcome_definition_version (outcome_id) WHERE state = 'CONFIRMED';
CREATE INDEX ix_outcome_domains
    ON outcome_definition_version USING GIN (domain_codes);

COMMENT ON TABLE outcome_definition IS
    'CC-3: what a metric means, what it is measured in, which way is better and '
    'what the enterprise is committing to. Governed, because a target is a claim '
    'the business makes about itself.';

-- ---------------------------------------------------------------------------
-- outcome_measurement points at a definition version.
--
-- No episodes exist in any environment this migration will meet -- M10 shipped
-- three weeks ago and nothing has run against it -- so the columns are replaced
-- rather than backfilled. A deployment holding measurements would need to
-- resolve each metric_code to a definition first; there is nothing to resolve.
--
-- unit, target_value and direction leave the table. Keeping a copy alongside
-- the pinned version would be two sources of truth for the same fact, and the
-- one in the measurement is the one nobody governs.
-- ---------------------------------------------------------------------------
DELETE FROM outcome_measurement;

ALTER TABLE outcome_measurement DROP COLUMN metric_code;
ALTER TABLE outcome_measurement DROP COLUMN unit;
ALTER TABLE outcome_measurement DROP COLUMN target_value;
ALTER TABLE outcome_measurement DROP COLUMN direction;

-- The version in force when the measurement was judged, pinned the way an
-- episode pins the experience version it ran. A target tightened next year must
-- not reclassify last year's evidence as failure, and a learning citing this
-- measurement can still say what meeting the target meant when the run
-- happened.
ALTER TABLE outcome_measurement
    ADD COLUMN outcome_version_id UUID NOT NULL
        REFERENCES outcome_definition_version (id);

-- The identity behind that version, denormalised so the constraint below can
-- exist: Postgres cannot index across a join, and "one measurement per metric
-- per episode" is a rule about the identity, not about the version. Both are
-- set from the same resolved definition in one constructor, so they cannot
-- diverge.
ALTER TABLE outcome_measurement
    ADD COLUMN outcome_id UUID NOT NULL REFERENCES outcome_definition (id);

CREATE INDEX ix_measurement_outcome ON outcome_measurement (outcome_id);

-- One measurement per metric per episode. Two values for the same metric in one
-- run are either a duplicate or a disagreement, and an aggregate over them is
-- neither.
CREATE UNIQUE INDEX ux_measurement_episode_outcome
    ON outcome_measurement (episode_id, outcome_id);

-- ---------------------------------------------------------------------------
-- Governance tables learn the new object.
-- ---------------------------------------------------------------------------
ALTER TABLE validation_record DROP CONSTRAINT ck_validation_object_type;
ALTER TABLE validation_record ADD CONSTRAINT ck_validation_object_type CHECK (
    object_type IN ('KNOWLEDGE_VERSION', 'EXPERIENCE_VERSION', 'PATTERN_VERSION',
                    'PRINCIPLE_VERSION', 'DECISION_RECORD', 'ASSEMBLY_VERSION',
                    'LEARNING_VERSION', 'PERSONA_VERSION', 'OUTCOME_VERSION'));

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
        'ASSEMBLY_PROPOSED', 'ASSEMBLY_CONFIRMED', 'ASSEMBLY_SUPERSEDED',
        'ASSEMBLY_REJECTED', 'ASSEMBLY_ARCHIVED',
        'EPISODE_RECORDED',
        'LEARNING_PROPOSED', 'LEARNING_CONFIRMED', 'LEARNING_SUPERSEDED',
        'LEARNING_REJECTED', 'LEARNING_ARCHIVED',
        'PROJECTION_REBUILD_REQUESTED'));
