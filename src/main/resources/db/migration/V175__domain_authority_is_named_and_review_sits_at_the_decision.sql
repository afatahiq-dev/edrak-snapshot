-- ---------------------------------------------------------------------------
-- Domain authority is named, and review sits at the decision that needs it
-- (ADR-103 amendment 2, the owner's rulings Q1–Q3 of 11 November 2026).
--
-- Q1. A domain expert is a named person, or an explicitly authorized domain
--     actor, with a defined scope and accountability. Holding an area-function
--     grant does not make anyone a domain expert: grants keep their purposes
--     (and still let a person confirm a pain as PERSON_AREA_AUTHORITY), and
--     domain-expert validation is recorded apart (DOMAIN_EXPERT).
--     The registry is area_expert (ADR-093), extended rather than duplicated:
--     a naming now says who the actor is (HUMAN or AGENT), which validation
--     actions it may take in the area (none, as every naming before this),
--     on what authority source, from when to when; revocation is the naming's
--     removal (removed_at/by/reason, unchanged), and every act is audited.
-- Q2. Nawaar validates only where it is named with actions (actor_type AGENT,
--     person_sub = its agent id). Gathering evidence, proposing pains and
--     asking Helix are different permissions and need no naming.
-- Q3. Review is risk-sensitive, configurable by area, decision type and risk
--     class (review_policy), and applies at the boundary that needs it, never
--     at discovery. Seeded: a qualified review before the consequential
--     regulated decision (hand-off to build) in kyc, aml, health-consultation,
--     telemedicine and pension. No seeded row touches discovery, hypotheses or
--     the Helix-delegated confirmation of a pain. The switch
--     edrak.governance.review-policy.mode (WATCH by default) decides whether a
--     missing review refuses or is only audited; nothing changes on deploy.
-- ---------------------------------------------------------------------------

ALTER TABLE area_expert ADD COLUMN actor_type VARCHAR(16) NOT NULL DEFAULT 'HUMAN';
ALTER TABLE area_expert ADD COLUMN validation_actions TEXT[] NOT NULL DEFAULT '{}';
ALTER TABLE area_expert ADD COLUMN authority_source TEXT;
ALTER TABLE area_expert ADD COLUMN authorized_by VARCHAR(255);
ALTER TABLE area_expert ADD COLUMN authorized_at TIMESTAMPTZ;
ALTER TABLE area_expert ADD COLUMN effective_from TIMESTAMPTZ;
ALTER TABLE area_expert ADD COLUMN effective_to TIMESTAMPTZ;

ALTER TABLE area_expert ADD CONSTRAINT ck_area_expert_actor_type CHECK (actor_type IN ('HUMAN', 'AGENT'));
ALTER TABLE area_expert ADD CONSTRAINT ck_area_expert_actions CHECK (
    validation_actions <@ ARRAY['VALIDATE_PAIN', 'RULE_CORE_PAIN', 'REVIEW_REGULATED_DECISION']::TEXT[]);
-- An action is never held without saying on what authority, by whom, since when.
ALTER TABLE area_expert ADD CONSTRAINT ck_area_expert_authorized CHECK (
    cardinality(validation_actions) = 0
    OR (btrim(coalesce(authority_source, '')) <> '' AND authorized_by IS NOT NULL AND authorized_at IS NOT NULL
        AND effective_from IS NOT NULL));
ALTER TABLE area_expert ADD CONSTRAINT ck_area_expert_period CHECK (
    effective_to IS NULL OR effective_from IS NULL OR effective_to > effective_from);

COMMENT ON COLUMN area_expert.person_sub IS
    'The named actor: a person''s sign-in subject (HUMAN) or an agent''s id (AGENT, e.g. nawaar).';
COMMENT ON COLUMN area_expert.validation_actions IS
    'What the actor may validate in the area (VALIDATE_PAIN, RULE_CORE_PAIN, REVIEW_REGULATED_DECISION). Empty: named, '
    'no authority (ADR-093). Read only when edrak.pain.domain-authority.enabled (V175).';

CREATE TABLE review_policy (
    id               UUID         PRIMARY KEY,
    area_code        VARCHAR(64)  NOT NULL,
    decision_type    VARCHAR(32)  NOT NULL,
    risk_class       VARCHAR(32)  NOT NULL,
    requirement      VARCHAR(32)  NOT NULL,
    reason           TEXT         NOT NULL,
    source           TEXT         NOT NULL,
    created_by       VARCHAR(255) NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL,
    retired_at       TIMESTAMPTZ,
    retired_by       VARCHAR(255),
    CONSTRAINT ck_review_policy_decision CHECK (decision_type IN ('DISCOVER_PAIN', 'CORE_HYPOTHESIS', 'CONFIRM_PAIN',
                                                                  'REGULATED_DECISION', 'EXECUTE_CAPABILITY')),
    CONSTRAINT ck_review_policy_risk CHECK (risk_class IN ('STANDARD', 'REGULATED', 'SAFETY_CRITICAL')),
    CONSTRAINT ck_review_policy_requirement CHECK (requirement IN ('NONE', 'QUALIFIED_REVIEW')),
    CONSTRAINT ck_review_policy_reason CHECK (btrim(reason) <> '' AND btrim(source) <> ''),
    CONSTRAINT ck_review_policy_retired CHECK ((retired_at IS NULL) = (retired_by IS NULL))
);

CREATE UNIQUE INDEX ux_review_policy_live ON review_policy (area_code, decision_type) WHERE retired_at IS NULL;

COMMENT ON TABLE review_policy IS
    'Where a qualified review is required, by area and decision type (the owner''s ruling Q3, 11 November 2026; '
    'V175). Absent row: no review is required for that decision there. Enforced as '
    'edrak.governance.review-policy.mode says (WATCH audits, ENFORCE refuses).';

INSERT INTO review_policy (id, area_code, decision_type, risk_class, requirement, reason, source, created_by,
                           created_at)
SELECT gen_random_uuid(), a.area, 'REGULATED_DECISION', 'REGULATED', 'QUALIFIED_REVIEW',
       'Handing a design to be built is the consequential decision in ' || a.area || '; a qualified reviewer '
           || 'of the area (a domain expert authorized for it, or a person holding authority over it) takes it.',
       'Owner''s ruling Q3, 11 November 2026 (ADR-103 amendment 2): initial candidate areas.', 'migration:V175',
       now()
FROM (VALUES ('kyc'), ('aml'), ('health-consultation'), ('telemedicine'), ('pension')) AS a(area);
