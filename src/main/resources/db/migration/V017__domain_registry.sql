-- Edrak V017: Domain becomes a governed definition (architect ruling, 2026-09-11).
--
-- A domain code was a free-form string, and by the time anyone looked it was
-- deciding four things that are not descriptive metadata:
--
--   * which business function may confirm an object (authority routing);
--   * what an authority grant is granted over;
--   * how recall narrows and how the authorization filter is built;
--   * which objects a governance review has to consider.
--
-- A value that participates in those decisions cannot stay uncontrolled. A
-- mistyped domain does not create a harmless synonym the way a mistyped persona
-- did — it creates an object nobody is authorized to confirm, or worse, one the
-- wrong function is.
--
-- So the same model as persona and knowledge: stable identity, immutable
-- versions, one confirmed version at a time, content hash, effective dates.
--
-- WHAT THIS IS NOT. There is no parent, no child, no adjacency and no
-- specialization. The ruling is explicit that a domain is a governed
-- institutional vocabulary with authority implications, not an ontology, and
-- that hierarchy needs evidence from how agents actually navigate rather than
-- from what the model would allow. Adding a nullable parent_id "for later"
-- would be that evidence-free ontology arriving early and quietly.

CREATE SEQUENCE domain_public_id_seq START 1;

CREATE TABLE knowledge_domain (
    id         UUID         PRIMARY KEY,
    public_id  VARCHAR(32)  NOT NULL,
    code       VARCHAR(64)  NOT NULL,
    created_by VARCHAR(160) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_domain_public_id UNIQUE (public_id),
    CONSTRAINT ux_domain_code      UNIQUE (code)
);

CREATE TABLE knowledge_domain_version (
    id                 UUID         PRIMARY KEY,
    domain_id          UUID         NOT NULL REFERENCES knowledge_domain (id),
    version            BIGINT       NOT NULL,
    name               VARCHAR(256) NOT NULL,
    description        TEXT         NOT NULL,
    -- Spelling variants a migration mapped onto this domain, kept so the
    -- mapping is inspectable rather than lost in a one-off script. Ruling 7:
    -- do not silently convert variants. An alias records that somebody decided.
    aliases            TEXT[]       NOT NULL DEFAULT '{}',
    -- The business functions that may confirm objects in this domain. This is
    -- the field that makes a domain governed rather than descriptive, and the
    -- reason an unconfirmed domain must not establish confirmation authority:
    -- until someone has agreed this list, "who may confirm here" has no answer.
    confirmation_authorities TEXT[] NOT NULL DEFAULT '{}',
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
    CONSTRAINT ux_domain_version UNIQUE (domain_id, version),
    CONSTRAINT ck_domain_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED'))
);

CREATE UNIQUE INDEX ux_domain_confirmed
    ON knowledge_domain_version (domain_id) WHERE state = 'CONFIRMED';
CREATE INDEX ix_domain_aliases ON knowledge_domain_version USING GIN (aliases);

COMMENT ON TABLE knowledge_domain IS
    'Governed institutional vocabulary with authority implications (architect '
    'ruling 2026-09-11). Deliberately not an ontology: no hierarchy, no '
    'adjacency, no specialization until agent navigation gives evidence for one.';

-- The whitelist is widened, not rewritten. It already carried OUTCOME_VERSION
-- and CAPABILITY_COMPATIBILITY from V013 and V014, and dropping either while
-- adding a new one would make a governance decision on an existing object type
-- unrecordable — a constraint violation at the moment somebody confirms
-- something, which is the worst possible time to discover it.
ALTER TABLE validation_record DROP CONSTRAINT ck_validation_object_type;
ALTER TABLE validation_record ADD CONSTRAINT ck_validation_object_type CHECK (
    object_type IN ('KNOWLEDGE_VERSION', 'EXPERIENCE_VERSION', 'PATTERN_VERSION',
                    'PRINCIPLE_VERSION', 'DECISION_RECORD', 'ASSEMBLY_VERSION',
                    'LEARNING_VERSION', 'PERSONA_VERSION', 'OUTCOME_VERSION',
                    'CAPABILITY_COMPATIBILITY', 'DOMAIN_VERSION'));
