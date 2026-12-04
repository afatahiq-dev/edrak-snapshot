-- Edrak V009: the Constitution critic (M9).
--
-- Specification references:
--   section 13   the ISC Experience Constitution
--   section 12   interaction budget: "expected deliberate actions for dominant intent"
--   section 14   EAL
--   section 22   M9: "Constitution principles as governed objects, applicability
--                recall, interaction budget, critique findings"; the acceptance
--                is that Edrak "flags Identity First / excess-click /
--                explainability violations with evidence"
--   section 24   "Experience Critic evaluates Constitution/policy violations"
--
-- This is the first milestone in which Edrak judges rather than remembers, and
-- the design has to be careful about what that licenses. The critic produces
-- findings, not decisions: a finding says which principle is at issue, which
-- step it concerns, and what evidence led to it, and a person decides what
-- follows. Section 2's rule does not stop applying because the subject is a
-- design rather than a claim.
--
-- Critiques are stored rather than computed and discarded. A critique is
-- evidence about a moment: which principles were confirmed then, what the
-- assembly said then, and what was flagged. Recomputing it later against a
-- revised Constitution would silently rewrite the history of what an author
-- was told.

CREATE SEQUENCE critique_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- assembly_node gains the interaction declaration.
--
-- Section 12 records an interaction budget on the experience: "expected
-- deliberate actions for dominant intent". Nothing could check it, because
-- nothing said which steps cost a person an action — so the number sat in the
-- record unenforced, which is the worst state for a governance number to be in.
--
-- The shape is not invented for convenience. The normative test seeded for
-- "Every Click Must Earn Its Existence" reads: "Every interaction in the
-- assembly maps to a state change, a consent, or a disambiguation; the
-- interaction budget is not exceeded." That sentence requires exactly two
-- things of an assembly: how much each step asks of the person, and which of
-- the three justifications it claims.
--
-- Both are nullable. An assembly written before M9 declares no interactions,
-- and the critic says so rather than reporting a budget of zero as compliance.
-- ---------------------------------------------------------------------------
ALTER TABLE assembly_node ADD COLUMN interaction_cost INTEGER;
ALTER TABLE assembly_node ADD COLUMN interaction_justification VARCHAR(32);

ALTER TABLE assembly_node ADD CONSTRAINT ck_assembly_node_interaction_cost CHECK (
    interaction_cost IS NULL OR interaction_cost >= 0);

-- The three justifications of section 13, and no others. A free-text
-- justification would let an assembly satisfy the principle by asserting
-- compliance in prose, which is the failure mode the principle exists to stop.
ALTER TABLE assembly_node ADD CONSTRAINT ck_assembly_node_interaction_justification CHECK (
    interaction_justification IS NULL
    OR interaction_justification IN ('STATE_CHANGE', 'CONSENT', 'DISAMBIGUATION'));

-- ---------------------------------------------------------------------------
-- critique: one evaluation of one experience against the Constitution.
--
-- Bound to the exact experience version and, when there is one, the exact
-- assembly version. A critique of "merchant onboarding" without saying which
-- version could not be acted on: the finding may already have been fixed.
-- ---------------------------------------------------------------------------
CREATE TABLE critique (
    id                  UUID         PRIMARY KEY,
    public_id           VARCHAR(32)  NOT NULL,
    experience_id       UUID         NOT NULL REFERENCES experience (id),
    experience_version  BIGINT       NOT NULL,
    assembly_version_id UUID         REFERENCES assembly_version (id),
    -- Principles that were confirmed when this ran. Recorded because the
    -- Constitution is versioned: a critique that found nothing under six
    -- principles has not been checked against the seventh.
    principles_checked  TEXT[]       NOT NULL DEFAULT '{}',
    -- Principles no rule can decide mechanically. Reported rather than passed
    -- over: "Emotional Interaction" is not satisfied by silence, and an author
    -- shown a clean report would reasonably think it had been checked.
    principles_deferred TEXT[]       NOT NULL DEFAULT '{}',
    violation_count     INTEGER      NOT NULL DEFAULT 0,
    advisory_count      INTEGER      NOT NULL DEFAULT 0,
    requested_by        VARCHAR(160) NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ux_critique_public_id UNIQUE (public_id)
);

CREATE INDEX ix_critique_experience ON critique (experience_id, created_at DESC);

-- ---------------------------------------------------------------------------
-- critique_finding: one thing the critic noticed, with its evidence.
--
-- Section 22's acceptance for M9 is that violations are flagged "with
-- evidence". A finding naming a principle and nothing else is an accusation;
-- one naming the step, the outcome and the numbers is something an author can
-- check and, when the critic is wrong, refute.
-- ---------------------------------------------------------------------------
CREATE TABLE critique_finding (
    id             UUID         PRIMARY KEY,
    critique_id    UUID         NOT NULL REFERENCES critique (id) ON DELETE CASCADE,
    -- The principle breached, by its stable code (section 13).
    principle_code VARCHAR(64)  NOT NULL,
    -- The rule that fired, e.g. RECOLLECTION, BUDGET_EXCEEDED.
    code           VARCHAR(64)  NOT NULL,
    severity       VARCHAR(16)  NOT NULL,
    -- The assembly step at issue, when the finding is about one.
    step_key       VARCHAR(64),
    message        TEXT         NOT NULL,
    -- What led to the finding: the outcomes, counts and step ids involved.
    evidence       JSONB        NOT NULL DEFAULT '{}'::jsonb,
    CONSTRAINT ck_critique_finding_severity CHECK (
        severity IN ('VIOLATION', 'ADVISORY'))
);

CREATE INDEX ix_critique_finding_critique ON critique_finding (critique_id);
CREATE INDEX ix_critique_finding_principle ON critique_finding (principle_code);
