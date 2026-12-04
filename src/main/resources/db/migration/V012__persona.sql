-- Edrak V012: Persona becomes a canonical governed aggregate (CC-2).
--
-- Specification references:
--   section 6.1   canonical tables
--   section 10.1  Persona node label
--   section 10.2  EXPERIENCE -[:SERVES]-> PERSONA
--   section 12    "actors/personas" — a required Experience field
--
-- Until now a persona was a string. `experience_version.persona_codes` held
-- free text, and the graph derived a Persona node id by hashing the code. That
-- was defensible while section 6.1 named no persona table, and it was thin in
-- three ways that matter:
--
--   1. Nothing caught a typo. 'small-business-owner' and 'small_business_owner'
--      became two audiences, silently, and the second was served by exactly one
--      experience forever.
--   2. Nothing said what a persona *is*. Section 12 says actors are "human,
--      organization and agent participants", and a string cannot tell you which
--      — although Identity First means something quite different when the actor
--      is a service that holds a credential than when it is a person being
--      asked to prove who they are.
--   3. Nothing was governed. Who the enterprise serves, and what constrains how
--      they can be served, is a claim about the business. It changes, and when
--      it changes every experience aimed at that audience is affected. That is
--      a versioned, confirmed, authority-gated object by every standard this
--      system applies to anything else.
--
-- So the same model as knowledge and experience: stable identity, immutable
-- versions, one confirmed version at a time, content hash, effective dates.

CREATE SEQUENCE persona_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- persona — stable identity.
--
-- The code is what an experience writes in persona_codes and what section 14's
-- EAL will reference, so it is part of the contract with the rest of the
-- Factory rather than an internal convenience.
-- ---------------------------------------------------------------------------
CREATE TABLE persona (
    id         UUID         PRIMARY KEY,
    public_id  VARCHAR(32)  NOT NULL,
    code       VARCHAR(64)  NOT NULL,
    created_by VARCHAR(160) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_persona_public_id UNIQUE (public_id),
    CONSTRAINT ux_persona_code      UNIQUE (code)
);

CREATE TABLE persona_version (
    id                 UUID         PRIMARY KEY,
    persona_id         UUID         NOT NULL REFERENCES persona (id),
    version            BIGINT       NOT NULL,
    name               VARCHAR(256) NOT NULL,
    -- Section 12: human, organization or agent. The one field that most earns
    -- this table, because a check that is right for one is wrong for another.
    actor_type         VARCHAR(32)  NOT NULL,
    description        TEXT         NOT NULL,
    -- What this actor is trying to achieve — why they show up at all.
    goals              TEXT[]       NOT NULL DEFAULT '{}',
    -- What limits how they can be served: no smartphone, limited literacy,
    -- must act through a registered agent. Recorded separately from goals
    -- because a constraint is what a design has to work around, and a design
    -- that never saw it will breach it by default.
    constraints        TEXT[]       NOT NULL DEFAULT '{}',
    -- BCP-47 language tags, e.g. {ar, en}. Edrak is bilingual by requirement,
    -- and which language an audience actually reads is a property of the
    -- audience, not of the retrieval index.
    preferred_languages TEXT[]      NOT NULL DEFAULT '{}',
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
    CONSTRAINT ux_persona_version UNIQUE (persona_id, version),
    CONSTRAINT ck_persona_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    CONSTRAINT ck_persona_actor_type CHECK (
        actor_type IN ('HUMAN', 'ORGANIZATION', 'AGENT'))
);

CREATE UNIQUE INDEX ux_persona_confirmed
    ON persona_version (persona_id) WHERE state = 'CONFIRMED';
CREATE INDEX ix_persona_domains ON persona_version USING GIN (domain_codes);

COMMENT ON TABLE persona IS
    'Section 12 actors/personas, promoted from a free-text code to a governed '
    'canonical object (CC-2). Backs the Persona node label of section 10.1.';

-- ---------------------------------------------------------------------------
-- The governance tables learn the new object (sections 17 and 18.1).
--
-- Both checks are whitelists rather than free text, which is why they have to
-- be widened here: an object type nobody enumerated is a typo, and a typo in an
-- audit trail is a record of something that did not happen.
-- ---------------------------------------------------------------------------
ALTER TABLE validation_record DROP CONSTRAINT ck_validation_object_type;
ALTER TABLE validation_record ADD CONSTRAINT ck_validation_object_type CHECK (
    object_type IN ('KNOWLEDGE_VERSION', 'EXPERIENCE_VERSION', 'PATTERN_VERSION',
                    'PRINCIPLE_VERSION', 'DECISION_RECORD', 'ASSEMBLY_VERSION',
                    'LEARNING_VERSION', 'PERSONA_VERSION'));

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
        'PRINCIPLE_CONFIRMED', 'PRINCIPLE_SUPERSEDED', 'PRINCIPLE_REJECTED',
        'DECISION_RECORDED', 'DECISION_CONFIRMED', 'DECISION_REJECTED',
        'ASSEMBLY_PROPOSED', 'ASSEMBLY_CONFIRMED', 'ASSEMBLY_SUPERSEDED',
        'ASSEMBLY_REJECTED', 'ASSEMBLY_ARCHIVED',
        'EPISODE_RECORDED',
        'LEARNING_PROPOSED', 'LEARNING_CONFIRMED', 'LEARNING_SUPERSEDED',
        'LEARNING_REJECTED', 'LEARNING_ARCHIVED',
        'PROJECTION_REBUILD_REQUESTED'));
