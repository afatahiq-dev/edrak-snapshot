-- Edrak V007: the experience repository (M7).
--
-- Specification references:
--   section 6.1  experience, experience_version, experience_pattern,
--                experience_pattern_version, decision_record,
--                constitution_principle, constitution_version
--   section 12   Experience Repository
--   section 13   ISC Experience Constitution in Edrak
--   section 10   node labels these tables stand behind
--
-- Section 12 opens with the claim this milestone has to make true: "Experience
-- memory is what differentiates Edrak from ordinary enterprise RAG." An
-- experience is not a document about a process. It is a governed record of an
-- intended human and business outcome, and of how reusable capabilities were
-- composed to reach it — versioned, authorized and traceable like any other
-- canonical object.
--
-- Everything here follows the knowledge model of V001 for the same reasons:
-- stable identity separated from immutable versioned content, one confirmed
-- version at a time, and a content hash so a stored record can be shown not to
-- have drifted since it was validated.

CREATE SEQUENCE experience_public_id_seq START 1;
CREATE SEQUENCE pattern_public_id_seq START 1;
CREATE SEQUENCE decision_public_id_seq START 1;
CREATE SEQUENCE principle_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- constitution_principle / constitution_version
--
-- Section 13: "Constitution principles are canonical governed objects, not
-- static system-prompt text." That sentence is the whole design. A principle
-- kept in a prompt cannot be versioned, cannot carry an owner or an authority,
-- cannot be cited as the reason a design was rejected, and changes silently.
-- Held here, "Identity First" has an identity, a normative test, a list of
-- anti-patterns and a validation history — so an agent can be shown which
-- principle it violated and where that principle came from.
--
-- The critic that enforces them arrives at M9. The governed objects it will
-- enforce exist from here.
-- ---------------------------------------------------------------------------
CREATE TABLE constitution_principle (
    id            UUID         PRIMARY KEY,
    public_id     VARCHAR(32)  NOT NULL,
    -- Stable slug: "identity-first". EAL and experience versions cite
    -- principles by this, so it must survive rewording of the principle itself.
    code          VARCHAR(64)  NOT NULL,
    created_by    VARCHAR(160) NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_principle_public_id UNIQUE (public_id),
    CONSTRAINT ux_principle_code      UNIQUE (code)
);

CREATE TABLE constitution_version (
    id                 UUID         PRIMARY KEY,
    principle_id       UUID         NOT NULL REFERENCES constitution_principle (id),
    version            BIGINT       NOT NULL,
    title              VARCHAR(256) NOT NULL,
    -- Section 13's "required agent/design interpretation": what an agent must
    -- actually do differently because this principle exists.
    interpretation     TEXT         NOT NULL,
    -- How a violation is recognised. A principle no one can test is advice.
    normative_test     TEXT,
    anti_patterns      TEXT[]       NOT NULL DEFAULT '{}',
    owner_function     VARCHAR(64),
    authority_level    INTEGER      NOT NULL DEFAULT 0,
    state              VARCHAR(32)  NOT NULL,
    classification     VARCHAR(32)  NOT NULL,
    effective_from     DATE,
    effective_to       DATE,
    content_hash       VARCHAR(64)  NOT NULL,
    supersedes_version BIGINT,
    created_by         VARCHAR(160) NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL,
    validated_by       VARCHAR(160),
    validated_at       TIMESTAMPTZ,
    record_version     BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_constitution_version UNIQUE (principle_id, version),
    CONSTRAINT ck_constitution_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED'))
);

CREATE UNIQUE INDEX ux_constitution_confirmed
    ON constitution_version (principle_id) WHERE state = 'CONFIRMED';

-- ---------------------------------------------------------------------------
-- experience_pattern / experience_pattern_version
--
-- Section 12 lists "pattern references: known reusable pattern". A pattern is
-- the shape an experience takes when it has been seen enough times to be worth
-- naming — "progressive trust onboarding" — with the conditions under which it
-- applies. It exists as its own object so an experience can say which pattern
-- it instantiates, which is what makes "Assemble Before Build" (section 13)
-- answerable rather than aspirational.
-- ---------------------------------------------------------------------------
CREATE TABLE experience_pattern (
    id         UUID         PRIMARY KEY,
    public_id  VARCHAR(32)  NOT NULL,
    code       VARCHAR(64)  NOT NULL,
    created_by VARCHAR(160) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_pattern_public_id UNIQUE (public_id),
    CONSTRAINT ux_pattern_code      UNIQUE (code)
);

CREATE TABLE experience_pattern_version (
    id                 UUID         PRIMARY KEY,
    pattern_id         UUID         NOT NULL REFERENCES experience_pattern (id),
    version            BIGINT       NOT NULL,
    name               VARCHAR(256) NOT NULL,
    summary            TEXT         NOT NULL,
    -- When this pattern is the right one to reach for, and when it is not.
    applicability      TEXT,
    -- Capability registry ids the pattern typically composes. Registry ids
    -- rather than Edrak's own: a pattern outlives any one cached reference.
    capability_refs    TEXT[]       NOT NULL DEFAULT '{}',
    principle_codes    TEXT[]       NOT NULL DEFAULT '{}',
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
    CONSTRAINT ux_pattern_version UNIQUE (pattern_id, version),
    CONSTRAINT ck_pattern_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED'))
);

CREATE UNIQUE INDEX ux_pattern_confirmed
    ON experience_pattern_version (pattern_id) WHERE state = 'CONFIRMED';
CREATE INDEX ix_pattern_domains
    ON experience_pattern_version USING GIN (domain_codes);

-- ---------------------------------------------------------------------------
-- experience / experience_version
--
-- The fields are section 12's table, in order. Every one of them is required
-- by the specification to be part of the record rather than left implicit:
--
--   intent                  outcome-oriented purpose
--   actors/personas         human, organization and agent participants
--   trigger                 what begins the experience
--   preconditions           required contextual state
--   desired human outcome   what the person should achieve, understand or feel
--   desired business outcome business success
--   constitution principles applicable ISC Experience Constitution rules
--   interaction budget      expected deliberate actions for dominant intent
--   capability references   stable ids from the capability registry
--   pattern references      known reusable pattern
--   policy/knowledge refs   governance and context
--   decisions/alternatives  why this composition was selected
--
-- The assembly graph (section 14's EAL) is deliberately absent: it is M8, and
-- modelling it here as a loose column would create a second, weaker
-- representation of the thing that milestone exists to make canonical.
-- Episodes, outcomes and learnings are M10 for the same reason.
-- ---------------------------------------------------------------------------
CREATE TABLE experience (
    id         UUID         PRIMARY KEY,
    public_id  VARCHAR(32)  NOT NULL,
    -- "merchant-onboarding": the name the business uses. EAL references an
    -- experience by this (section 14), so identity has to be legible.
    code       VARCHAR(64)  NOT NULL,
    created_by VARCHAR(160) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_experience_public_id UNIQUE (public_id),
    CONSTRAINT ux_experience_code      UNIQUE (code)
);

CREATE TABLE experience_version (
    id                       UUID         PRIMARY KEY,
    experience_id            UUID         NOT NULL REFERENCES experience (id),
    version                  BIGINT       NOT NULL,
    name                     VARCHAR(256) NOT NULL,
    intent                   TEXT         NOT NULL,
    trigger_description      TEXT,
    preconditions            TEXT[]       NOT NULL DEFAULT '{}',
    persona_codes            TEXT[]       NOT NULL DEFAULT '{}',
    desired_human_outcome    TEXT         NOT NULL,
    desired_business_outcome TEXT         NOT NULL,
    principle_codes          TEXT[]       NOT NULL DEFAULT '{}',
    -- Section 12: "expected deliberate actions for dominant intent". The number
    -- that makes "Every Click Must Earn Its Existence" measurable. Null means
    -- not yet budgeted, which is different from a budget of zero.
    interaction_budget       INTEGER,
    capability_refs          TEXT[]       NOT NULL DEFAULT '{}',
    pattern_codes            TEXT[]       NOT NULL DEFAULT '{}',
    -- Public ids of governing knowledge: the policies this experience must
    -- honour. Held as ids so the text stays in one place and is read through
    -- the same gates as any other knowledge.
    knowledge_refs           TEXT[]       NOT NULL DEFAULT '{}',
    domain_codes             TEXT[]       NOT NULL DEFAULT '{}',
    state                    VARCHAR(32)  NOT NULL,
    classification           VARCHAR(32)  NOT NULL,
    authority_level          INTEGER      NOT NULL DEFAULT 0,
    owner_function           VARCHAR(64),
    effective_from           DATE,
    effective_to             DATE,
    content_hash             VARCHAR(64)  NOT NULL,
    supersedes_version       BIGINT,
    created_by               VARCHAR(160) NOT NULL,
    created_at               TIMESTAMPTZ  NOT NULL,
    validated_by             VARCHAR(160),
    validated_at             TIMESTAMPTZ,
    record_version           BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_experience_version UNIQUE (experience_id, version),
    CONSTRAINT ck_experience_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    -- A negative budget is not a stricter budget; it is a data error.
    CONSTRAINT ck_experience_budget CHECK (
        interaction_budget IS NULL OR interaction_budget >= 0)
);

-- One confirmed version per experience, enforced by the database rather than by
-- every writer remembering to supersede the incumbent first.
CREATE UNIQUE INDEX ux_experience_confirmed
    ON experience_version (experience_id) WHERE state = 'CONFIRMED';
CREATE INDEX ix_experience_domains
    ON experience_version USING GIN (domain_codes);
CREATE INDEX ix_experience_capabilities
    ON experience_version USING GIN (capability_refs);
CREATE INDEX ix_experience_principles
    ON experience_version USING GIN (principle_codes);

-- ---------------------------------------------------------------------------
-- decision_record
--
-- Section 6.1: "architecture/business decision, alternatives, rationale."
-- Section 13 requires that "important decisions, failures and exceptions must
-- be understandable and traceable". A decision without its rejected
-- alternatives is not traceable: it records what was chosen and destroys the
-- evidence of what was weighed, which is precisely what a later reader needs.
--
-- Not versioned. A decision is a historical fact — it was taken, on a date, by
-- someone. Changing one's mind is a new decision that supersedes it, which is
-- why supersedes_decision_id points at the earlier record rather than
-- rewriting it.
-- ---------------------------------------------------------------------------
CREATE TABLE decision_record (
    id                     UUID         PRIMARY KEY,
    public_id              VARCHAR(32)  NOT NULL,
    title                  VARCHAR(256) NOT NULL,
    context                TEXT         NOT NULL,
    decision               TEXT         NOT NULL,
    rationale              TEXT         NOT NULL,
    -- What was considered and not chosen, and why. JSON because an alternative
    -- is a small structure, and because the shape of "why not" varies.
    alternatives           JSONB        NOT NULL DEFAULT '[]'::jsonb,
    consequences           TEXT,
    -- The experience this decision was taken about, when there is one. A
    -- decision may also stand alone: not every architectural choice belongs to
    -- a single experience.
    experience_id          UUID         REFERENCES experience (id),
    knowledge_refs         TEXT[]       NOT NULL DEFAULT '{}',
    domain_codes           TEXT[]       NOT NULL DEFAULT '{}',
    state                  VARCHAR(32)  NOT NULL,
    classification         VARCHAR(32)  NOT NULL,
    authority_level        INTEGER      NOT NULL DEFAULT 0,
    owner_function         VARCHAR(64),
    decided_on             DATE,
    content_hash           VARCHAR(64)  NOT NULL,
    supersedes_decision_id UUID         REFERENCES decision_record (id),
    created_by             VARCHAR(160) NOT NULL,
    created_at             TIMESTAMPTZ  NOT NULL,
    validated_by           VARCHAR(160),
    validated_at           TIMESTAMPTZ,
    record_version         BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_decision_public_id UNIQUE (public_id),
    CONSTRAINT ck_decision_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    CONSTRAINT ck_decision_not_self CHECK (supersedes_decision_id IS DISTINCT FROM id)
);

CREATE INDEX ix_decision_experience ON decision_record (experience_id);
CREATE INDEX ix_decision_domains ON decision_record USING GIN (domain_codes);

-- ---------------------------------------------------------------------------
-- validation_record becomes what section 6.1 describes: the approve, reject
-- and supersede decisions taken on any governed object, not only on knowledge.
--
-- It was created in V001 with a foreign key to knowledge_version, which was
-- right while knowledge was the only governed object. It no longer is:
-- experiences, patterns, Constitution principles and decisions all pass
-- through the same authority gate, and their decisions belong in the same
-- place. A per-aggregate validation table would give the enterprise four
-- partial answers to "who approved this and why".
--
-- The foreign key goes with it. It cannot point at four tables, and the
-- alternative — four nullable columns of which exactly one is set — encodes
-- the same thing less clearly. object_type says what the id refers to.
-- ---------------------------------------------------------------------------
ALTER TABLE validation_record DROP CONSTRAINT fk_validation_record_version;
ALTER TABLE validation_record RENAME COLUMN knowledge_version_id TO canonical_object_id;
ALTER INDEX ix_validation_record_version RENAME TO ix_validation_record_object;

ALTER TABLE validation_record ADD COLUMN object_type VARCHAR(32);
UPDATE validation_record SET object_type = 'KNOWLEDGE_VERSION' WHERE object_type IS NULL;
ALTER TABLE validation_record ALTER COLUMN object_type SET NOT NULL;

ALTER TABLE validation_record ADD CONSTRAINT ck_validation_object_type CHECK (
    object_type IN ('KNOWLEDGE_VERSION', 'EXPERIENCE_VERSION', 'PATTERN_VERSION',
                    'PRINCIPLE_VERSION', 'DECISION_RECORD'));

-- ---------------------------------------------------------------------------
-- The outbox learns the events this milestone produces (section 18.1).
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
        'PROJECTION_REBUILD_REQUESTED'));
