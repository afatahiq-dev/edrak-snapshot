-- Edrak V046: what happened at each step of a run, not only where it stopped.
--
-- Specification references:
--   section 6.1   episode — "observed deployment/execution against exact
--                 experience/assembly version"
--   section 6.1   assembly_node — "normalized representation for
--                 validation/querying; EAL remains canonical document"
--   section 22    M10: runtime evidence linked to the exact experience and
--                 assembly version
--
-- V010 gave an episode a `terminal_step`: the one place a run got to before it
-- stopped. That answers "where did it end" and nothing else. It cannot say
-- which steps were reached at all, which of them succeeded, which failed and
-- with what, how long any of them took, or whether the run had already
-- retried a step twice before the person gave up. An experience with five
-- steps and a 40% abandonment rate is, today, a single number attached to a
-- whole composition, and every conversation about it starts by arguing over
-- which step is to blame.
--
-- This table is the evidence that ends that argument. It is evidence only:
-- counts of what was observed at a named step. It draws no conclusion, names
-- no cause, and holds no lifecycle. Deciding what a cluster of failures at one
-- step *means* is a later layer's work, behind a gate that is not open, and
-- nothing here anticipates its vocabulary.
--
-- ---------------------------------------------------------------------------
-- Why a step is not a string
-- ---------------------------------------------------------------------------
--
-- `terminal_step` is free text, and it shows: an episode can name a step that
-- never existed, and two runtimes can spell the same step differently with
-- nothing to notice. A tally built on free text counts spellings.
--
-- So a step record names an assembly version and a `node_key` within it —
-- exactly the pair `assembly_node` is keyed by (V008: `ux_assembly_node UNIQUE
-- (assembly_version_id, node_key)`). The step's position and the capability it
-- runs are not copied here; they are read from that node, which is where the
-- enterprise states them.
--
-- The database enforces the half of that which is safe to enforce, and the
-- service enforces the other half. That split is deliberate:
--
--   * The composite foreign key below ties a step record to an episode *and*
--     to the assembly version that episode recorded. It is impossible to
--     attach step detail to an episode that named no assembly version, and
--     impossible for a step to claim a different version from the run it
--     belongs to. That is a fact about two immutable rows, so the database
--     holds it.
--
--   * There is deliberately NO foreign key to `assembly_node`. Those rows are
--     a derivation of the canonical EAL document, and `AssemblyService`
--     replaces them wholesale every time a version is validated — deleted and
--     re-inserted inside one transaction. A foreign key from observed evidence
--     into a projection would let a recorded run veto the re-derivation, and
--     so block the confirmation of a design someone had since improved.
--     Evidence must never acquire that power. The node key is therefore
--     checked when the step is recorded, against the version it names, and the
--     refusal there says which keys exist. Evidence is validated at the moment
--     it is stated, which is the moment the claim is made.
--
-- An episode that names no assembly version can still be recorded, and still
-- carries `terminal_step` as before. It simply has no step vocabulary to point
-- at, and inventing one would put fiction in the evidence base.
--
-- ---------------------------------------------------------------------------
-- Absence is the normal case
-- ---------------------------------------------------------------------------
--
-- Almost every episode already recorded has no step detail and never will: the
-- runs are over and nobody was watching at that resolution. Nothing here makes
-- an episode without step rows invalid, incomplete or second-class. The read
-- built on this table reports how many of the episodes it counted actually
-- carried step detail, so nobody mistakes a tally over three instrumented runs
-- for a statement about three hundred.

-- ---------------------------------------------------------------------------
-- The target of the composite key.
--
-- `episode.id` is already unique on its own; this pair exists so a step can be
-- tied to the episode and its assembly version in one enforced statement
-- rather than two hopeful ones. Because both referencing columns are NOT NULL,
-- the default MATCH SIMPLE semantics check it on every row.
-- ---------------------------------------------------------------------------
ALTER TABLE episode
    ADD CONSTRAINT ux_episode_identity_assembly UNIQUE (id, assembly_version_id);

CREATE TABLE episode_step (
    id                  UUID         PRIMARY KEY,
    episode_id          UUID         NOT NULL,
    -- Repeated from the episode rather than joined for it, because it is half
    -- of the key that ties this row to a real step. Kept honest by the
    -- composite foreign key below: it cannot differ from the episode's.
    assembly_version_id UUID         NOT NULL,
    -- The step, as `assembly_node` keys it.
    node_key            VARCHAR(64)  NOT NULL,
    -- Which pass through this step. A run that retried business verification
    -- twice before succeeding is a different story from one that walked
    -- through it once, and collapsing the two would lose the more interesting
    -- one. Left at 1 by every runtime that does not retry.
    attempt             INTEGER      NOT NULL DEFAULT 1,
    -- What became of the step. REACHED is the honest minimum: the run got
    -- here and nothing further is claimed. Without it a runtime reporting a
    -- step it could not resolve would have to guess between success and
    -- failure, and a guess in the evidence base is worse than a gap.
    outcome             VARCHAR(32)  NOT NULL,
    -- Both nullable, and for the same reason. A runtime with a clock reports
    -- them and the read can then say how long a step takes; a person
    -- reconstructing a run from a support ticket knows the step and the
    -- outcome and not the minute, and requiring a time would have them invent
    -- one. The counts that locate a problem do not need the clock.
    entered_at          TIMESTAMPTZ,
    exited_at           TIMESTAMPTZ,
    -- A stable code for why it went that way — a timeout, a rejected
    -- document, a branch that did not apply. Separate from the prose because a
    -- code can be counted, and "eleven runs stopped here for the same reason"
    -- is a different finding from "eleven runs stopped here".
    reason_code         VARCHAR(64),
    -- What a reader needs that the fields do not carry. Prose, uncounted.
    detail              TEXT,
    -- Where to look in the system that produced this: a trace id, a span, a
    -- ticket. The step-level counterpart of the episode's external_reference,
    -- and the thing that makes a count checkable against the runtime's own
    -- record rather than merely believable.
    evidence_ref        VARCHAR(160),
    -- Attribution, as for the episode. Steps can be appended after the episode
    -- was recorded, by a different caller than the one who recorded it, so
    -- inheriting the episode's attribution would credit the wrong actor.
    recorded_by         VARCHAR(160) NOT NULL,
    recorded_at         TIMESTAMPTZ  NOT NULL,
    -- One report per pass through a step. Reporting the same pass twice —
    -- which a retried HTTP call would do — would double every count drawn
    -- from it, the same quiet corruption V010 guards the episode against.
    CONSTRAINT ux_episode_step UNIQUE (episode_id, node_key, attempt),
    CONSTRAINT fk_episode_step_episode FOREIGN KEY (episode_id, assembly_version_id)
        REFERENCES episode (id, assembly_version_id),
    CONSTRAINT ck_episode_step_outcome CHECK (
        outcome IN ('REACHED', 'SUCCEEDED', 'FAILED', 'ABANDONED', 'SKIPPED')),
    CONSTRAINT ck_episode_step_attempt CHECK (attempt >= 1),
    CONSTRAINT ck_episode_step_window CHECK (
        exited_at IS NULL OR entered_at IS NULL OR exited_at >= entered_at)
);

CREATE INDEX ix_episode_step_episode ON episode_step (episode_id);

-- The read this table exists for: for one assembly version, how did each step
-- turn out. Leading with the version because that is the unit evidence is
-- pooled in — episodes of different compositions counted together produce a
-- signal about nothing in particular (the argument V010 makes for pinning the
-- version, and EvidenceAggregator for scoping to it).
CREATE INDEX ix_episode_step_tally ON episode_step (assembly_version_id, node_key, outcome);

-- Append-only, for the reason V015 gives for the episode itself: a learning
-- cites episodes, and if the evidence underneath could be edited afterwards
-- every integrity check in the system would still pass while the claim quietly
-- changed meaning. A step record is observed evidence of the same kind. The
-- correction for a wrong step report is another observation, not an edit.
CREATE TRIGGER trg_episode_step_append_only
    BEFORE UPDATE OR DELETE ON episode_step
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation();

COMMENT ON TABLE episode_step IS
    'What happened at one step of one observed run. Evidence only: no cause, '
    'no lifecycle, no judgement. Absent for most episodes, and that is valid.';
