-- Edrak V074: an Interaction Objective governs a session (BAIP-001 §6, B2;
-- decision D-3: every objective is approved by a person; ADR-054).
--
-- "The guidance of the objective constrains all interactions" can be enforced
-- only if the objective is explicit, versioned, approved by a person, and the
-- same thing the guard checks against. A free-text purpose cannot be enforced,
-- so the objective is a governed object: OBJ-.
--
-- One row is one version of one objective. The lifecycle is BAIP-001 §6.3:
--
--   DRAFT -> APPROVED -> ACTIVE -> MET | ABANDONED | SUPERSEDED
--
--   * anyone who may propose drafts: EdrakQi, a business agent, or a person;
--   * only a person with validate authority over the domain approves (never an
--     agent, never a template);
--   * a directed session moves an APPROVED version to ACTIVE (BAIP-001 PR-B);
--   * approving a new version supersedes the version in force;
--   * a person may abandon a version that has not ended, with a reason.
--
-- The exit criteria are tests a rule can decide (§6.3). Each criterion keeps
-- its prose test and the rule that decides it; the rule kinds are a closed set
-- held in code (ExitCriteria), so an objective with a criterion no rule can
-- decide is refused when it is drafted.

CREATE SEQUENCE objective_public_id_seq START 1;

CREATE TABLE interaction_objective (
    id                               UUID         PRIMARY KEY,
    public_id                        VARCHAR(32)  NOT NULL,
    version                          INTEGER      NOT NULL,
    state                            VARCHAR(16)  NOT NULL,
    movement                         VARCHAR(16)  NOT NULL,
    kind                             VARCHAR(32)  NOT NULL,
    statement                        TEXT         NOT NULL,
    domain_code                      VARCHAR(64)  NOT NULL,
    in_scope                         TEXT[]       NOT NULL DEFAULT '{}',
    out_of_scope                     TEXT[]       NOT NULL DEFAULT '{}',
    -- Optional focus inside a running decomposition: keys of the map's components.
    focus_components                 TEXT[]       NOT NULL DEFAULT '{}',
    classification_ceiling           VARCHAR(32)  NOT NULL,
    expert_function                  VARCHAR(64)  NOT NULL,
    expert_expertise                 TEXT,
    expert_language                  VARCHAR(16)  NOT NULL,
    -- [{code, test, rule: {kind, ...}}]; the rule is what decides the test.
    exit_criteria                    JSONB        NOT NULL,
    budget_max_minutes               INTEGER      NOT NULL,
    budget_max_turns                 INTEGER      NOT NULL,
    budget_max_directives_per_minute INTEGER      NOT NULL,
    carries_forward                  VARCHAR(32),
    drafted_by                       VARCHAR(160) NOT NULL,
    drafted_by_function              VARCHAR(64),
    drafted_by_actor                 VARCHAR(16)  NOT NULL,
    drafted_at                       TIMESTAMPTZ  NOT NULL,
    approved_by                      VARCHAR(160),
    approved_by_function             VARCHAR(64),
    approved_at                      TIMESTAMPTZ,
    approval_reason                  TEXT,
    -- The Operating Constitution in force when the version was approved.
    eoc_ref                          VARCHAR(32),
    eoc_sha256                       VARCHAR(64),
    active_since                     TIMESTAMPTZ,
    sessions                         TEXT[]       NOT NULL DEFAULT '{}',
    ended_at                         TIMESTAMPTZ,
    ended_by                         VARCHAR(160),
    end_reason                       TEXT,
    superseded_by_version            INTEGER,
    record_version                   BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_objective_version UNIQUE (public_id, version),
    CONSTRAINT ck_objective_public_id CHECK (public_id ~ '^OBJ-[0-9]{8}$'),
    CONSTRAINT ck_objective_version CHECK (version >= 1),
    CONSTRAINT ck_objective_state CHECK (
        state IN ('DRAFT', 'APPROVED', 'ACTIVE', 'MET', 'ABANDONED', 'SUPERSEDED')),
    CONSTRAINT ck_objective_movement CHECK (movement IN ('EMPATHISE', 'IDENTIFY', 'REMOVE')),
    CONSTRAINT ck_objective_kind CHECK (kind IN ('DOMAIN_DECOMPOSITION', 'EXPERIENCE_DEEPENING',
        'PAIN_DISCOVERY', 'GAP_CLOSURE', 'VALIDATION_WALKTHROUGH')),
    CONSTRAINT ck_objective_ceiling CHECK (
        classification_ceiling IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT ck_objective_drafted_by_actor CHECK (drafted_by_actor IN ('HUMAN', 'AGENT', 'SYSTEM')),
    CONSTRAINT ck_objective_budget CHECK (budget_max_minutes > 0 AND budget_max_turns > 0
        AND budget_max_directives_per_minute > 0),
    CONSTRAINT ck_objective_carries_forward CHECK (
        carries_forward IS NULL OR carries_forward ~ '^OBJ-[0-9]{8}$'),
    CONSTRAINT ck_objective_exit_criteria CHECK (
        jsonb_typeof(exit_criteria) = 'array' AND jsonb_array_length(exit_criteria) >= 1),
    -- Everything past DRAFT was approved by a person, and says who and when.
    CONSTRAINT ck_objective_approved CHECK (
        state NOT IN ('APPROVED', 'ACTIVE', 'MET', 'SUPERSEDED')
        OR (approved_by IS NOT NULL AND approved_at IS NOT NULL AND approval_reason IS NOT NULL)),
    -- An ended version says when, by whom and why.
    CONSTRAINT ck_objective_ended CHECK (
        state NOT IN ('MET', 'ABANDONED', 'SUPERSEDED')
        OR (ended_at IS NOT NULL AND ended_by IS NOT NULL AND end_reason IS NOT NULL))
);

-- One version in force per objective: the one sessions run under.
CREATE UNIQUE INDEX ux_objective_in_force ON interaction_objective (public_id)
    WHERE state IN ('APPROVED', 'ACTIVE');
CREATE INDEX ix_objective_state ON interaction_objective (state, drafted_at);
CREATE INDEX ix_objective_domain ON interaction_objective (domain_code, state);

COMMENT ON TABLE interaction_objective IS
    'BAIP-001 §6: what a directed session is for (OBJ-), one row per version. Approved by a person with authority over the domain.';
COMMENT ON COLUMN interaction_objective.exit_criteria IS
    'Tests a rule can decide against the decomposition map: [{code, test, rule: {kind, ...}}]. The rule kinds are ExitCriteria''s closed set.';
COMMENT ON COLUMN interaction_objective.sessions IS
    'The directed sessions (SES-) that have run under this version.';
