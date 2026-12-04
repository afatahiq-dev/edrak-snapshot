-- ADR-074 (PROPOSED), serving ADR-069: EdrakQi "uses Helix to build
-- experiences and negotiate them with Labeeb and Nawaar". Fix 4 gives the
-- negotiation an object.
--
--   * A negotiation (NEG-) puts one candidate draft (negotiation/CandidateDraft,
--     composed by EdrakQi from the record) to the agents it concerns: Labeeb,
--     for the people who met the pain, and Nawaar, for the domain. It moves
--     OFFERED -> COUNTERED -> REVISED -> ... -> AGREED, or ends WITHDRAWN
--     (a person) or EXPIRED (no answer, or the round limit).
--   * Each round is an immutable draft. A counter names the facets and
--     references to change, with the agent's reasons and, from Labeeb, the
--     person's verbatim words; EdrakQi's revision records what it applied and
--     what it did not, and why.
--   * What the parties agree becomes a PROPOSED experience version with origin
--     SYSTEM and the NEG- as its reference. A person confirms it, or not;
--     nothing here confirms anything (ADR-004, EOC-001).
--
-- Nothing existing is rewritten: there are no rows to migrate.

CREATE SEQUENCE negotiation_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- negotiation: the identity and where it stands.
-- ---------------------------------------------------------------------------
CREATE TABLE negotiation (
    id                          UUID          PRIMARY KEY,
    public_id                   VARCHAR(32)   NOT NULL,
    pain_ref                    VARCHAR(32)   NOT NULL,
    -- The experience the draft remedies or extends; null for a new one.
    experience_ref              VARCHAR(32),
    -- The opportunity whose candidacy composed it, when it was composed that way.
    opportunity_ref             VARCHAR(32),
    -- The pain's area when opened: whose authority decides what is agreed.
    domain_code                 VARCHAR(64)   NOT NULL,
    state                       VARCHAR(16)   NOT NULL,
    current_round               INT           NOT NULL,
    -- [{role: CUSTOMER|DOMAIN, agentId}]: the agents it is put to.
    parties                     JSONB         NOT NULL,
    opened_by                   VARCHAR(160)  NOT NULL,
    opened_via                  VARCHAR(16)   NOT NULL,
    opened_at                   TIMESTAMPTZ   NOT NULL,
    updated_at                  TIMESTAMPTZ   NOT NULL,
    agreed_round                INT,
    proposed_experience_ref     VARCHAR(32),
    proposed_experience_version BIGINT,
    -- Why the agreement did not become a proposal, when it could not.
    proposal_refused            TEXT,
    ended_at                    TIMESTAMPTZ,
    ended_by                    VARCHAR(160),
    end_reason                  TEXT,
    record_version              BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ux_negotiation_public_id UNIQUE (public_id),
    CONSTRAINT ck_negotiation_public_id CHECK (public_id ~ '^NEG-[0-9]{8}$'),
    CONSTRAINT ck_negotiation_pain_ref CHECK (pain_ref ~ '^PAIN-[0-9]{8}$'),
    CONSTRAINT ck_negotiation_experience_ref CHECK (experience_ref IS NULL OR experience_ref ~ '^EXP-[0-9]{8}$'),
    CONSTRAINT ck_negotiation_opportunity_ref CHECK (opportunity_ref IS NULL OR opportunity_ref ~ '^OPP-[0-9]{8}$'),
    CONSTRAINT ck_negotiation_state CHECK (
        state IN ('OFFERED', 'COUNTERED', 'REVISED', 'AGREED', 'WITHDRAWN', 'EXPIRED')),
    CONSTRAINT ck_negotiation_opened_via CHECK (opened_via IN ('COMPOSED', 'PERSON')),
    CONSTRAINT ck_negotiation_round CHECK (current_round >= 1),
    CONSTRAINT ck_negotiation_parties CHECK (jsonb_typeof(parties) = 'array' AND jsonb_array_length(parties) > 0),
    CONSTRAINT ck_negotiation_agreed CHECK (state <> 'AGREED' OR agreed_round IS NOT NULL),
    CONSTRAINT ck_negotiation_ended CHECK (
        state NOT IN ('WITHDRAWN', 'EXPIRED') OR (ended_at IS NOT NULL AND end_reason IS NOT NULL))
);

-- At most one open negotiation per pain and experience (a new one: no experience).
CREATE UNIQUE INDEX ux_negotiation_open ON negotiation (pain_ref, coalesce(experience_ref, ''))
    WHERE state IN ('OFFERED', 'COUNTERED', 'REVISED');
CREATE INDEX ix_negotiation_state ON negotiation (state, updated_at);

COMMENT ON TABLE negotiation IS
    'ADR-074 Negotiation (NEG-): a candidate experience EdrakQi composed, put to Labeeb and Nawaar. '
    'What they agree becomes a PROPOSED experience version; a person confirms it.';

-- ---------------------------------------------------------------------------
-- negotiation_round: one immutable draft per round, and how EdrakQi made it.
-- ---------------------------------------------------------------------------
CREATE TABLE negotiation_round (
    id             UUID          PRIMARY KEY,
    negotiation_id UUID          NOT NULL REFERENCES negotiation (id),
    round          INT           NOT NULL,
    draft          JSONB         NOT NULL,
    -- The round it revises; null for the first.
    revises_round  INT,
    applied        JSONB         NOT NULL DEFAULT '[]'::jsonb,
    not_applied    JSONB         NOT NULL DEFAULT '[]'::jsonb,
    composed_by    VARCHAR(160)  NOT NULL,
    created_at     TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_negotiation_round UNIQUE (negotiation_id, round),
    CONSTRAINT ck_negotiation_round_positive CHECK (round >= 1),
    CONSTRAINT ck_negotiation_round_revises CHECK (
        (round = 1 AND revises_round IS NULL) OR (round > 1 AND revises_round = round - 1))
);

CREATE TRIGGER trg_negotiation_round_append_only
    BEFORE UPDATE OR DELETE ON negotiation_round
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'a negotiation round is what was offered; revise into the next round instead.');

-- ---------------------------------------------------------------------------
-- negotiation_move: what a party said to a round. One move per party per round.
-- ---------------------------------------------------------------------------
CREATE TABLE negotiation_move (
    id                UUID          PRIMARY KEY,
    negotiation_id    UUID          NOT NULL REFERENCES negotiation (id),
    round             INT           NOT NULL,
    kind              VARCHAR(16)   NOT NULL,
    party_role        VARCHAR(16)   NOT NULL,
    agent_id          VARCHAR(160)  NOT NULL,
    session_public_id VARCHAR(32)   NOT NULL,
    changes           JSONB         NOT NULL DEFAULT '[]'::jsonb,
    reasons           JSONB         NOT NULL DEFAULT '[]'::jsonb,
    quotes            JSONB         NOT NULL DEFAULT '[]'::jsonb,
    created_at        TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_negotiation_move UNIQUE (negotiation_id, round, agent_id),
    CONSTRAINT ck_negotiation_move_kind CHECK (kind IN ('COUNTER', 'AGREE')),
    CONSTRAINT ck_negotiation_move_role CHECK (party_role IN ('CUSTOMER', 'DOMAIN')),
    CONSTRAINT ck_negotiation_move_counter CHECK (
        kind <> 'COUNTER' OR (jsonb_array_length(changes) > 0 AND jsonb_array_length(reasons) > 0))
);

CREATE TRIGGER trg_negotiation_move_append_only
    BEFORE UPDATE OR DELETE ON negotiation_move
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'a party''s move is what it said; the next round is where it says something else.');

-- ---------------------------------------------------------------------------
-- negotiation_notice: which session of which party was told what, once.
-- ---------------------------------------------------------------------------
CREATE TABLE negotiation_notice (
    id                UUID          PRIMARY KEY,
    negotiation_id    UUID          NOT NULL REFERENCES negotiation (id),
    round             INT           NOT NULL,
    kind              VARCHAR(16)   NOT NULL,
    -- For a relayed counter: whose counter. Empty otherwise.
    about_agent_id    VARCHAR(160)  NOT NULL DEFAULT '',
    agent_id          VARCHAR(160)  NOT NULL,
    session_public_id VARCHAR(32)   NOT NULL,
    intervention_id   VARCHAR(64),
    delivered_at      TIMESTAMPTZ   NOT NULL,
    acknowledged_at   TIMESTAMPTZ,
    CONSTRAINT ux_negotiation_notice UNIQUE (negotiation_id, round, kind, about_agent_id, agent_id),
    CONSTRAINT ck_negotiation_notice_kind CHECK (kind IN ('OFFER', 'COUNTER_OFFER', 'AGREEMENT'))
);

CREATE INDEX ix_negotiation_notice_agent ON negotiation_notice (agent_id);

-- ---------------------------------------------------------------------------
-- experience_version: EdrakQi's own composition, agreed in a negotiation, is
-- a version whose origin is SYSTEM and whose reference is the NEG-. Not an
-- outside agent's suggestion, so no confidence is fixed on it.
-- ---------------------------------------------------------------------------
ALTER TABLE experience_version DROP CONSTRAINT ck_experience_origin;
ALTER TABLE experience_version ADD CONSTRAINT ck_experience_origin CHECK (
    origin IS NULL OR origin IN ('EXTERNAL_AGENT', 'SYSTEM'));
ALTER TABLE experience_version DROP CONSTRAINT ck_experience_origin_ref;
ALTER TABLE experience_version ADD CONSTRAINT ck_experience_origin_ref CHECK (
    origin IS NULL
    OR (origin = 'EXTERNAL_AGENT' AND origin_ref ~ '^ENR-[0-9]{8}$')
    OR (origin = 'SYSTEM' AND origin_ref ~ '^NEG-[0-9]{8}$' AND confidence IS NULL));
