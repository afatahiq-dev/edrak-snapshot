-- Edrak V103: standing rules confirm knowledge (ADR-075; the owner, 18 October 2026).
--
-- "I don't [want] manually to confirm knowledge when it arrives — let us see
-- how to automate this." The owner chose standing rules: a rule per area
-- (RUL-########) is a governed record that a person with validate authority
-- over that area confirms once. Knowledge that meets every one of its
-- conditions is then confirmed by EdrakQi under that rule, and the validation
-- record names the rule, the person who confirmed it and the date.
--
-- Held here, and none of it changes behaviour by itself: the evaluation is
-- behind edrak.standing-rules.enabled (default false), and with
-- edrak.standing-rules.dry-run (default true) it records what it would do and
-- confirms nothing.
--
--   1. The rule: identity (standing_rule) and versions (standing_rule_version).
--      A version is PROPOSED (by a person or EdrakQi, never an agent),
--      CONFIRMED by a person with validate authority over its area, SUSPENDED
--      or RETIRED. At most one confirmed rule per area.
--   2. The areas kept manual (standing_rule_exclusion). Data, not code: the
--      owner wants confirmation "eventually to be fully automated", so a person
--      with root authority narrows this list as trust is earned. A rule is
--      never proposed or confirmed for an area on it; the trigger below refuses
--      it even if the service were bypassed.
--   3. Verdicts (standing_rule_verdict, SRV-########): WOULD_CONFIRM (dry run),
--      CONFIRMED, ASK, UNDONE. Written by the evaluation (ADR-075 Track A); a
--      person undoes a CONFIRMED one, which archives the knowledge.
--   4. validation_record names the rule a confirmation was made under, the
--      person who confirmed the rule and the date they did.

-- ---------------------------------------------------------------------------
-- 1. The rule
-- ---------------------------------------------------------------------------

CREATE SEQUENCE standing_rule_public_id_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE standing_rule (
    id          UUID         PRIMARY KEY,
    public_id   VARCHAR(32)  NOT NULL,
    created_by  VARCHAR(160) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_standing_rule_public_id UNIQUE (public_id),
    CONSTRAINT ck_standing_rule_public_id CHECK (public_id ~ '^RUL-[0-9]{8}$')
);

CREATE TABLE standing_rule_version (
    id                                     UUID         PRIMARY KEY,
    rule_id                                UUID         NOT NULL REFERENCES standing_rule (id),
    version                                BIGINT       NOT NULL,
    domain_code                            VARCHAR(64)  NOT NULL,
    min_distinct_people                    INTEGER      NOT NULL,
    allow_one_person_plus_confirmed_source BOOLEAN      NOT NULL,
    ceiling                                VARCHAR(32)  NOT NULL,
    daily_cap                              INTEGER      NOT NULL,
    state                                  VARCHAR(16)  NOT NULL,
    note                                   TEXT,
    proposed_by                            VARCHAR(160) NOT NULL,
    proposed_at                            TIMESTAMPTZ  NOT NULL,
    confirmed_by                           VARCHAR(160),
    confirmed_by_function                  VARCHAR(64),
    confirmed_at                           TIMESTAMPTZ,
    suspended_by                           VARCHAR(160),
    suspended_at                           TIMESTAMPTZ,
    retired_by                             VARCHAR(160),
    retired_at                             TIMESTAMPTZ,
    decision_reason                        TEXT,
    CONSTRAINT ux_standing_rule_version UNIQUE (rule_id, version),
    CONSTRAINT ck_standing_rule_version_state
        CHECK (state IN ('PROPOSED', 'CONFIRMED', 'SUSPENDED', 'RETIRED')),
    -- Corroboration never drops below two people: one person suffices only with a confirmed source beside them,
    -- which is what allow_one_person_plus_confirmed_source says.
    CONSTRAINT ck_standing_rule_version_people CHECK (min_distinct_people >= 2),
    -- The rule ceiling (owner, 18 October 2026): nothing above INTERNAL is confirmed by a rule.
    CONSTRAINT ck_standing_rule_version_ceiling CHECK (ceiling IN ('PUBLIC', 'INTERNAL')),
    CONSTRAINT ck_standing_rule_version_cap CHECK (daily_cap BETWEEN 1 AND 1000),
    CONSTRAINT ck_standing_rule_version_confirmed
        CHECK (state <> 'CONFIRMED' OR (confirmed_by IS NOT NULL AND confirmed_at IS NOT NULL)),
    CONSTRAINT ck_standing_rule_version_suspended
        CHECK (state <> 'SUSPENDED' OR (suspended_by IS NOT NULL AND suspended_at IS NOT NULL)),
    CONSTRAINT ck_standing_rule_version_retired
        CHECK (state <> 'RETIRED' OR (retired_by IS NOT NULL AND retired_at IS NOT NULL))
);

-- One confirmed rule per area: two would let the order of two rows decide the cap and the corroboration.
CREATE UNIQUE INDEX ux_standing_rule_version_one_confirmed_per_area
    ON standing_rule_version (domain_code) WHERE state = 'CONFIRMED';
-- One live proposal per rule: a person decides the latest wording, not a queue of drafts.
CREATE UNIQUE INDEX ux_standing_rule_version_one_proposed
    ON standing_rule_version (rule_id) WHERE state = 'PROPOSED';
CREATE INDEX ix_standing_rule_version_domain ON standing_rule_version (domain_code, state);

COMMENT ON TABLE standing_rule_version IS
    'ADR-075: a version of a standing rule. Only a CONFIRMED version is ever applied, and only to knowledge in its area.';
COMMENT ON COLUMN standing_rule_version.confirmed_by IS
    'The person (never an agent, never EdrakQi) with validate authority over the area who confirmed the rule; every confirmation under it is in their name.';
COMMENT ON COLUMN standing_rule_version.confirmed_by_function IS
    'Their function when they confirmed it. A confirmation under the rule re-checks that this function still holds authority over the area.';

-- ---------------------------------------------------------------------------
-- 2. The areas kept manual
-- ---------------------------------------------------------------------------

CREATE TABLE standing_rule_exclusion (
    domain_code  VARCHAR(64)  PRIMARY KEY,
    reason       TEXT         NOT NULL,
    added_by     VARCHAR(160) NOT NULL,
    added_at     TIMESTAMPTZ  NOT NULL
);

COMMENT ON TABLE standing_rule_exclusion IS
    'ADR-075: areas whose knowledge a person always confirms. A person with root authority adds or removes an area.';

INSERT INTO standing_rule_exclusion (domain_code, reason, added_by, added_at) VALUES
    ('kyc',                 'owner, 18 Oct 2026: kept manual', 'migration:V103', now()),
    ('aml',                 'owner, 18 Oct 2026: kept manual', 'migration:V103', now()),
    ('health-consultation', 'owner, 18 Oct 2026: kept manual', 'migration:V103', now()),
    ('telemedicine',        'owner, 18 Oct 2026: kept manual', 'migration:V103', now()),
    ('utility-bills',       'owner, 18 Oct 2026: kept manual', 'migration:V103', now()),
    ('pension',             'owner, 18 Oct 2026: kept manual', 'migration:V103', now()),
    ('merchant',            'owner, 18 Oct 2026: kept manual', 'migration:V103', now());

-- A rule is never proposed or confirmed for an area kept manual. The service refuses it with a reason; this refuses
-- it for any writer. Suspending or retiring a rule in such an area stays possible, which is how adding an area to
-- the list stops the rule that covered it.
CREATE FUNCTION standing_rule_version_refuse_excluded() RETURNS trigger AS $$
BEGIN
    IF NEW.state IN ('PROPOSED', 'CONFIRMED')
       AND EXISTS (SELECT 1 FROM standing_rule_exclusion e WHERE e.domain_code = NEW.domain_code) THEN
        RAISE EXCEPTION 'Area % is kept manual: no standing rule covers it (ADR-075).', NEW.domain_code
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER tr_standing_rule_version_refuse_excluded
    BEFORE INSERT OR UPDATE ON standing_rule_version
    FOR EACH ROW EXECUTE FUNCTION standing_rule_version_refuse_excluded();

-- ---------------------------------------------------------------------------
-- 3. Verdicts
-- ---------------------------------------------------------------------------

CREATE SEQUENCE standing_rule_verdict_public_id_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE standing_rule_verdict (
    id                    UUID          PRIMARY KEY,
    public_id             VARCHAR(32)   NOT NULL,
    rule_public_id        VARCHAR(32)   NOT NULL,
    rule_version          BIGINT        NOT NULL,
    knowledge_version_id  UUID          NOT NULL REFERENCES knowledge_version (id),
    knowledge_public_id   VARCHAR(32)   NOT NULL,
    knowledge_version     BIGINT        NOT NULL,
    verdict               VARCHAR(16)   NOT NULL,
    checks                JSONB         NOT NULL DEFAULT '[]'::jsonb,
    reasons               TEXT[]        NOT NULL DEFAULT '{}',
    inputs_hash           VARCHAR(64)   NOT NULL,
    evaluated_at          TIMESTAMPTZ   NOT NULL,
    reaffirmed_at         TIMESTAMPTZ   NOT NULL,
    acted                 JSONB         NOT NULL DEFAULT '{}'::jsonb,
    CONSTRAINT ux_standing_rule_verdict_public_id UNIQUE (public_id),
    CONSTRAINT ck_standing_rule_verdict_public_id CHECK (public_id ~ '^SRV-[0-9]{8}$'),
    CONSTRAINT ck_standing_rule_verdict_rule_public_id CHECK (rule_public_id ~ '^RUL-[0-9]{8}$'),
    CONSTRAINT ck_standing_rule_verdict CHECK (verdict IN ('WOULD_CONFIRM', 'CONFIRMED', 'ASK', 'UNDONE'))
);

CREATE INDEX ix_standing_rule_verdict_knowledge
    ON standing_rule_verdict (knowledge_public_id, knowledge_version, evaluated_at DESC);
CREATE INDEX ix_standing_rule_verdict_rule_day ON standing_rule_verdict (rule_public_id, evaluated_at);
CREATE INDEX ix_standing_rule_verdict_day ON standing_rule_verdict (evaluated_at, verdict);

COMMENT ON TABLE standing_rule_verdict IS
    'ADR-075: one verdict of one standing rule on one knowledge version. UNDONE is a CONFIRMED verdict a person undid (acted.undone says who, when and why).';

-- ---------------------------------------------------------------------------
-- 4. A confirmation names the rule, its approver and the date
-- ---------------------------------------------------------------------------

ALTER TABLE validation_record ADD COLUMN under_rule_ref VARCHAR(48);
ALTER TABLE validation_record ADD COLUMN rule_approved_by VARCHAR(160);
ALTER TABLE validation_record ADD COLUMN rule_approved_on DATE;
ALTER TABLE validation_record ADD CONSTRAINT ck_validation_record_under_rule
    CHECK (under_rule_ref IS NULL OR (rule_approved_by IS NOT NULL AND rule_approved_on IS NOT NULL));

COMMENT ON COLUMN validation_record.under_rule_ref IS
    'ADR-075: the standing rule (RUL-######## vN) a confirmation was made under; NULL when a person decided directly.';
COMMENT ON COLUMN validation_record.rule_approved_by IS
    'ADR-075: the person who confirmed that rule, in whose name the confirmation stands.';
COMMENT ON COLUMN validation_record.rule_approved_on IS
    'ADR-075: the day that person confirmed the rule.';

-- ---------------------------------------------------------------------------
-- The governance whitelists learn the rule and the new events.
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
                    'SOLUTION_VERSION',
                    'STANDING_RULE_VERSION'));

-- CONVERSATION_SEALED is ADR-075 Track A's (a seal re-opens the evaluation of what cites it); it is admitted here
-- with the rule's own events so the two tracks touch this constraint once.
ALTER TABLE outbox_event DROP CONSTRAINT ck_outbox_event_type;
ALTER TABLE outbox_event ADD CONSTRAINT ck_outbox_event_type CHECK (
    event_type IN (
        'SOURCE_REGISTERED', 'INGESTION_COMPLETED',
        'KNOWLEDGE_PROPOSED', 'KNOWLEDGE_CONFIRMED', 'KNOWLEDGE_SUPERSEDED',
        'KNOWLEDGE_REJECTED', 'KNOWLEDGE_ARCHIVED',
        'CONVERSATION_SEALED',
        'STANDING_RULE_PROPOSED', 'STANDING_RULE_CONFIRMED',
        'STANDING_RULE_SUSPENDED', 'STANDING_RULE_RETIRED',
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
