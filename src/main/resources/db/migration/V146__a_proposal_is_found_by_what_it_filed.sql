-- Edrak V146: a proposal's tool call is found by what it filed (ADR-004 amendment 3).
--
-- The own-proposal check now asks, for every decision it watches or refuses, which conversation an agent filed the
-- version in: tool_invocation by result_public_id and result_version. Nothing indexed that pair. Small today (under a
-- thousand rows on production) and read on every confirm and reject, so the read stays an index lookup as it grows.
CREATE INDEX IF NOT EXISTS ix_tool_invocation_result
    ON tool_invocation (result_public_id, result_version)
    WHERE result_public_id IS NOT NULL;
