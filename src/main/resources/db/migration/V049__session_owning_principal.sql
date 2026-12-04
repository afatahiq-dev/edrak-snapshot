-- Whose conversation this is (ADR-049, decisions 1 and 2).
--
-- A conversation belongs to the principal the agent acts for, not to the
-- person at the keyboard and not to the agent: a business is served by
-- several people, and one agent serves several businesses. The principal was
-- already recorded on every session as acting_for_id; it is named here as the
-- owner so that reading a conversation can require standing in it.
--
-- Until this, any holder of the validate scope read every session — 549 of
-- them, 585 turns — because cross-principal sight came free with a scope
-- granted for something else.
ALTER TABLE agent_session ADD COLUMN IF NOT EXISTS owning_principal VARCHAR(160);

-- What the record already says. Sessions acting for nobody stay null: a
-- session with no principal is ISC's own and is not another business's to read.
UPDATE agent_session
SET owning_principal = acting_for_id
WHERE owning_principal IS NULL AND acting_for_id IS NOT NULL AND acting_for_id <> '';

CREATE INDEX IF NOT EXISTS ix_agent_session_principal ON agent_session (owning_principal);
