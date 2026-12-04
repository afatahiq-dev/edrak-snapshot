-- Edrak V010: episodes, outcomes and learning (M10).
--
-- Specification references:
--   section 6.1   episode, outcome_measurement, learning, learning_version
--   section 10.2  EXPERIENCE -[:HAS_EPISODE]-> EPISODE,
--                 EXPERIENCE -[:PRODUCES]-> OUTCOME,
--                 EPISODE -[:SUPPORTS]-> LEARNING
--   section 16    edrak.record_episode, edrak.propose_learning
--   section 18.1  EpisodeRecorded, LearningProposed, LearningConfirmed
--   section 22    M10: "Runtime evidence creates proposed learning linked to
--                 exact experience/assembly version; no automatic truth
--                 promotion"
--   section 24    "Runtime later records episode/outcome evidence. Edrak
--                 proposes learning linked to the exact assembly version."
--
-- This is where the loop closes. Everything up to M9 records what the
-- enterprise intends; an episode records what actually happened when it ran.
--
-- The two are governed differently, and the difference is the milestone's whole
-- argument. An episode is an observation: it happened, at a time, to someone,
-- and refusing to record it until a human agreed would make runtime evidence
-- useless — the reviewer would be asked to confirm a fact they were not there
-- for. So an episode is recorded as stated, attributed to whoever stated it,
-- and immutable afterwards.
--
-- A learning is not an observation. "Merchants abandon this step" is a claim
-- about the enterprise, drawn from evidence but going beyond it, and section 22
-- is explicit: "no automatic truth promotion". A learning is therefore proposed
-- and confirmed like any other governed object, and it must cite the episodes
-- it rests on.

CREATE SEQUENCE episode_public_id_seq START 1;
CREATE SEQUENCE learning_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- episode: one observed execution of one exact version.
--
-- Section 6.1: "Observed deployment/execution against exact experience/assembly
-- version." Both versions are recorded, not the identities. An episode against
-- "merchant onboarding" would be worthless the moment the experience was
-- redesigned: the evidence would appear to be about a composition that never
-- ran.
-- ---------------------------------------------------------------------------
CREATE TABLE episode (
    id                  UUID         PRIMARY KEY,
    public_id           VARCHAR(32)  NOT NULL,
    experience_id       UUID         NOT NULL REFERENCES experience (id),
    experience_version  BIGINT       NOT NULL,
    -- Nullable: an experience can run before anyone wrote its assembly down,
    -- and evidence from that is still evidence. A learning drawn from episodes
    -- with no assembly cannot say anything about a composition, and the
    -- proposer says so rather than implying otherwise.
    assembly_version_id UUID         REFERENCES assembly_version (id),
    assembly_version    BIGINT,
    -- How it ended. An abandoned run is the most informative outcome there is
    -- and the easiest to lose by modelling only success and failure.
    status              VARCHAR(32)  NOT NULL,
    -- Where it ran. Evidence from a test environment must not be mistaken for
    -- evidence about production behaviour.
    environment         VARCHAR(64)  NOT NULL,
    -- The step the run reached, when it did not finish. This is what turns
    -- "people abandon onboarding" into "people abandon it at business
    -- verification", which is the difference between a complaint and a lead.
    terminal_step       VARCHAR(64),
    started_at          TIMESTAMPTZ  NOT NULL,
    ended_at            TIMESTAMPTZ,
    -- The runtime's own identifier for this execution, so an episode can be
    -- reconciled with the logs of the system that produced it.
    external_reference  VARCHAR(160),
    notes               TEXT,
    classification      VARCHAR(32)  NOT NULL,
    correlation_id      VARCHAR(64),
    recorded_by         VARCHAR(160) NOT NULL,
    recorded_at         TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_episode_public_id UNIQUE (public_id),
    CONSTRAINT ck_episode_status CHECK (
        status IN ('SUCCEEDED', 'FAILED', 'ABANDONED', 'PARTIAL')),
    CONSTRAINT ck_episode_window CHECK (ended_at IS NULL OR ended_at >= started_at),
    -- An assembly version without the row it belongs to, or the reverse, would
    -- leave the evidence pointing at nothing checkable.
    CONSTRAINT ck_episode_assembly CHECK (
        (assembly_version_id IS NULL) = (assembly_version IS NULL))
);

CREATE INDEX ix_episode_experience ON episode (experience_id, experience_version);
CREATE INDEX ix_episode_assembly ON episode (assembly_version_id);
CREATE INDEX ix_episode_recorded ON episode (recorded_at DESC);

-- The runtime's own id is the natural key for a retry. Recording the same
-- execution twice would double every count drawn from it, which is the quietest
-- way to corrupt evidence.
CREATE UNIQUE INDEX ux_episode_external_reference
    ON episode (external_reference) WHERE external_reference IS NOT NULL;

-- ---------------------------------------------------------------------------
-- outcome_measurement: section 6.1's "Metric/result tied to episode".
--
-- A number on its own cannot be judged. "abandonment: 0.4" is good or bad
-- depending on what was hoped for and which direction is better, so the target
-- and the direction travel with the measurement rather than living in a
-- dashboard nobody versioned.
--
-- Immutable, like the episode. A measurement that could be revised after a
-- learning cited it would let the evidence change under the claim.
-- ---------------------------------------------------------------------------
CREATE TABLE outcome_measurement (
    id            UUID           PRIMARY KEY,
    episode_id    UUID           NOT NULL REFERENCES episode (id) ON DELETE CASCADE,
    -- A stable code, e.g. time_to_complete_seconds, so the same metric can be
    -- compared across episodes and versions.
    metric_code   VARCHAR(64)    NOT NULL,
    value         NUMERIC(18, 6) NOT NULL,
    unit          VARCHAR(32),
    -- What the experience was aiming for, when there is a stated aim.
    target_value  NUMERIC(18, 6),
    direction     VARCHAR(32)    NOT NULL,
    captured_at   TIMESTAMPTZ    NOT NULL,
    CONSTRAINT ux_outcome_measurement UNIQUE (episode_id, metric_code),
    CONSTRAINT ck_outcome_direction CHECK (
        direction IN ('HIGHER_IS_BETTER', 'LOWER_IS_BETTER', 'INFORMATIONAL'))
);

CREATE INDEX ix_outcome_metric ON outcome_measurement (metric_code);

-- ---------------------------------------------------------------------------
-- learning / learning_version
--
-- Section 6.1: "Proposed/confirmed learned knowledge with evidence." The last
-- two words are the constraint. A learning that does not cite the episodes it
-- rests on cannot be checked, cannot be re-examined when more evidence
-- arrives, and is indistinguishable from an opinion someone typed in.
--
-- Versioned, because a learning is revised as evidence accumulates: "merchants
-- abandon at business verification" becomes "merchants abandon at business
-- verification when the register is slow", and both statements should remain
-- readable with the evidence each was drawn from.
-- ---------------------------------------------------------------------------
CREATE TABLE learning (
    id         UUID         PRIMARY KEY,
    public_id  VARCHAR(32)  NOT NULL,
    -- The experience this was learned about. A learning belonging to nothing
    -- would never be recalled by anyone designing anything.
    experience_id UUID      NOT NULL REFERENCES experience (id),
    created_by VARCHAR(160) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_learning_public_id UNIQUE (public_id)
);

CREATE INDEX ix_learning_experience ON learning (experience_id);

CREATE TABLE learning_version (
    id                  UUID         PRIMARY KEY,
    learning_id         UUID         NOT NULL REFERENCES learning (id),
    version             BIGINT       NOT NULL,
    -- What was learned, as a statement someone can act on.
    statement           TEXT         NOT NULL,
    -- What in the evidence led to it, stated separately so a reader can judge
    -- the inference rather than only the conclusion.
    observation         TEXT         NOT NULL,
    -- What the enterprise should do differently, when the learning implies
    -- something. Nullable: an observation can be worth keeping without a
    -- recommendation attached, and inventing one would be the model putting
    -- words in the enterprise's mouth.
    recommendation      TEXT,
    -- The exact versions this was learned about (section 22).
    experience_version  BIGINT       NOT NULL,
    assembly_version_id UUID         REFERENCES assembly_version (id),
    -- How the learning came about: an agent's proposal, a person's, or Edrak's
    -- own aggregation of episodes. Recorded because a reader weighs a
    -- statistical signal differently from a practitioner's observation.
    origin              VARCHAR(32)  NOT NULL,
    domain_codes        TEXT[]       NOT NULL DEFAULT '{}',
    state               VARCHAR(32)  NOT NULL,
    classification      VARCHAR(32)  NOT NULL,
    authority_level     INTEGER      NOT NULL DEFAULT 0,
    owner_function      VARCHAR(64),
    effective_from      DATE,
    effective_to        DATE,
    content_hash        VARCHAR(64)  NOT NULL,
    supersedes_version  BIGINT,
    created_by          VARCHAR(160) NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL,
    validated_by        VARCHAR(160),
    validated_at        TIMESTAMPTZ,
    record_version      BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_learning_version UNIQUE (learning_id, version),
    CONSTRAINT ck_learning_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    CONSTRAINT ck_learning_origin CHECK (
        origin IN ('AGENT_PROPOSED', 'HUMAN_PROPOSED', 'EVIDENCE_AGGREGATED'))
);

CREATE UNIQUE INDEX ux_learning_confirmed
    ON learning_version (learning_id) WHERE state = 'CONFIRMED';
CREATE INDEX ix_learning_version_domains
    ON learning_version USING GIN (domain_codes);

-- ---------------------------------------------------------------------------
-- learning_evidence: which episodes a learning rests on.
--
-- A join table rather than an array of ids, so the link is a foreign key the
-- database enforces. Section 6.1 calls a learning "learned knowledge with
-- evidence"; evidence that can dangle is not evidence.
-- ---------------------------------------------------------------------------
CREATE TABLE learning_evidence (
    learning_version_id UUID NOT NULL REFERENCES learning_version (id) ON DELETE CASCADE,
    episode_id          UUID NOT NULL REFERENCES episode (id),
    PRIMARY KEY (learning_version_id, episode_id)
);

CREATE INDEX ix_learning_evidence_episode ON learning_evidence (episode_id);

-- ---------------------------------------------------------------------------
-- Events and validation objects this milestone produces (sections 18.1, 6.1).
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
        'EPISODE_RECORDED',
        'LEARNING_PROPOSED', 'LEARNING_CONFIRMED', 'LEARNING_SUPERSEDED',
        'LEARNING_REJECTED', 'LEARNING_ARCHIVED',
        'PROJECTION_REBUILD_REQUESTED'));

ALTER TABLE validation_record DROP CONSTRAINT ck_validation_object_type;
ALTER TABLE validation_record ADD CONSTRAINT ck_validation_object_type CHECK (
    object_type IN ('KNOWLEDGE_VERSION', 'EXPERIENCE_VERSION', 'PATTERN_VERSION',
                    'PRINCIPLE_VERSION', 'DECISION_RECORD', 'ASSEMBLY_VERSION',
                    'LEARNING_VERSION'));
