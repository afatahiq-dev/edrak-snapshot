-- When a registered MCP last moved house.
--
-- A credential kept for one address is rarely valid at the next, and the
-- console says so — but it was comparing against `updated_at`, which every
-- test bumps, so a fresh credential looked stale after one test. The moment
-- the address changed is its own fact; nothing else may move it.
--
-- Backfilled from updated_at: the best evidence available for rows that
-- predate this column, and correct for the endpoints whose address changed
-- most recently.
ALTER TABLE mcp_endpoint ADD COLUMN address_changed_at TIMESTAMPTZ;
UPDATE mcp_endpoint SET address_changed_at = COALESCE(updated_at, created_at);
ALTER TABLE mcp_endpoint ALTER COLUMN address_changed_at SET NOT NULL;
