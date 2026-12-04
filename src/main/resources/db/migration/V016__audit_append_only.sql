-- Edrak V016: the audit log becomes append-only too (architect ruling, 2026-09-07).
--
-- Specification references:
--   section 17   "100% coverage of lifecycle/write/admin acts" — the audit
--                requirement this table exists to satisfy
--   section 25   audit coverage as a non-functional target
--
-- ADR-021 closed the same gap for episodes and noted that audit_event has the
-- same character and the same absence of enforcement. The architect team ruled
-- that it should get the same guard, and it is a stronger case than the episode
-- one for two reasons.
--
-- First, what the rows are for. An audit row is the record that an authorization
-- decision was made and how it came out. A DENIED row is the evidence that
-- somebody was refused. Editing that row to ALLOWED, or removing it, erases the
-- only trace of a violation — and does so in the table whose entire purpose is
-- to make such traces impossible to lose. Section 17 asks for complete coverage;
-- coverage of a log that can be rewritten afterwards is not coverage.
--
-- Second, what protects them today: nothing. An episode at least had a foreign
-- key from learning_evidence, so a cited one could not be deleted. Audit rows
-- carry no public id, no version, and nothing references them, so every row is
-- structurally free to be removed without leaving a dangling anything. What
-- stood behind the guarantee was Hibernate's updatable = false — an instruction
-- to Hibernate, silent to a native query, a psql session or a bulk update.
--
-- The refusal function gains a per-table message. V015 wrote guidance specific
-- to episodes into the function itself, which was right when one table used it
-- and wrong the moment a second did: "record a correcting observation" is not
-- what to tell someone who has just tried to edit an audit entry.

CREATE OR REPLACE FUNCTION edrak_refuse_mutation() RETURNS trigger AS $$
DECLARE
    guidance text := 'Record a new entry instead.';
BEGIN
    IF TG_NARGS > 0 THEN
        guidance := TG_ARGV[0];
    END IF;
    RAISE EXCEPTION 'Table % is append-only: %', TG_TABLE_NAME, guidance
        USING ERRCODE = 'restrict_violation';
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION edrak_refuse_mutation() IS
    'Refuses UPDATE and DELETE on append-only tables, with per-table guidance '
    'passed as the trigger argument (CC-7, ADR-021).';

-- Recreated so the episode triggers pass their own guidance rather than relying
-- on it being baked into the shared function.
DROP TRIGGER IF EXISTS trg_episode_append_only ON episode;
DROP TRIGGER IF EXISTS trg_outcome_measurement_append_only ON outcome_measurement;

CREATE TRIGGER trg_episode_append_only
    BEFORE UPDATE OR DELETE ON episode
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'an episode is an observation, and editing or deleting one would let the '
        'evidence move under a learning that cites it (ADR-013, ADR-021). '
        'Record a correcting observation instead.');

CREATE TRIGGER trg_outcome_measurement_append_only
    BEFORE UPDATE OR DELETE ON outcome_measurement
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'a measurement belongs to an observation, and revising one would change '
        'the evidence under a learning that cites the episode (ADR-013, '
        'ADR-021). Record a correcting observation instead.');

CREATE TRIGGER trg_audit_event_append_only
    BEFORE UPDATE OR DELETE ON audit_event
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'the audit log is the record that a decision was made and how it came '
        'out, including the refusals (section 17). A log that can be rewritten '
        'afterwards is not a log. Nothing corrects an audit entry; the next '
        'action writes its own.');

-- Retention, again, and more urgently than for episodes: every recall writes an
-- audit row, so this table grows with read traffic and will need a policy. The
-- policy needs a migration, and the migration disables the trigger for its own
-- duration and writes down what it removed and why:
--
--     ALTER TABLE audit_event DISABLE TRIGGER trg_audit_event_append_only;
--     -- ... the deliberate purge, with its retention decision recorded ...
--     ALTER TABLE audit_event ENABLE TRIGGER trg_audit_event_append_only;
--
-- Deliberately not automated here. What may be discarded from an audit log, and
-- after how long, is a compliance decision rather than an engineering one.
