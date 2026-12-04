-- How each session's principal came to be recorded (ADR-049 ruling, E1).
--
-- V049 named the owning principal and said nothing about where it came from.
-- Architecture ratified that backfill on one condition: that the record shows
-- the assignment was DERIVED and not invented — its source, the evidence it
-- rested on, which migration did it, when — and that it stays reversible.
-- A later governance model must not be able to silently reinterpret whom a
-- historical session represented.
ALTER TABLE agent_session ADD COLUMN IF NOT EXISTS principal_source VARCHAR(32);
ALTER TABLE agent_session ADD COLUMN IF NOT EXISTS principal_evidence VARCHAR(200);
ALTER TABLE agent_session ADD COLUMN IF NOT EXISTS principal_assigned_by VARCHAR(32);
ALTER TABLE agent_session ADD COLUMN IF NOT EXISTS principal_assigned_at TIMESTAMP WITH TIME ZONE;

-- What V049 did, stated as what it was: derived from the acting context the
-- session already carried in its own envelope, by a migration, at a time.
UPDATE agent_session
SET principal_source = 'BACKFILL',
    principal_evidence = 'acting_for_id=' || acting_for_id,
    principal_assigned_by = 'V049',
    principal_assigned_at = now()
WHERE owning_principal IS NOT NULL
  AND principal_source IS NULL;

-- Reversible, and this is how: acting_for_id was never written to, so undoing
-- the backfill is
--
--   UPDATE agent_session SET owning_principal = NULL, principal_source = NULL,
--          principal_evidence = NULL, principal_assigned_by = NULL,
--          principal_assigned_at = NULL
--   WHERE principal_source = 'BACKFILL';
--
-- which returns every session to what it said before, with nothing lost.
CREATE INDEX IF NOT EXISTS ix_agent_session_principal_source ON agent_session (principal_source);
