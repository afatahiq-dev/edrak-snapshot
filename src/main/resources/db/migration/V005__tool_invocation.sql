-- Edrak V005: MCP tool invocations (M5).
--
-- Specification references:
--   section 16.2  "Write tools are idempotent where a retry is possible and
--                  include correlation/request ID"
--   section 17    every MCP call is attributed to a registered agent identity
--   section 19    correlation IDs propagate through Edrak
--
-- An agent that times out on propose_knowledge will retry, and a retry that
-- creates a second PROPOSED object puts the same claim in the validation queue
-- twice for a human to notice and reject. Recording the request identifier and
-- what it produced turns a retry into the same answer instead of a duplicate.

CREATE TABLE tool_invocation (
    id              UUID         PRIMARY KEY,
    request_id      VARCHAR(128) NOT NULL,
    tool_name       VARCHAR(96)  NOT NULL,
    caller_subject  VARCHAR(160) NOT NULL,
    agent_id        VARCHAR(160),
    -- What the call produced, so a replay returns it rather than repeating the
    -- work: the canonical identity of the object created.
    result_public_id VARCHAR(32),
    result_version  BIGINT,
    correlation_id  VARCHAR(64),
    invoked_at      TIMESTAMPTZ  NOT NULL,
    -- The request identifier is scoped to the caller. Two agents choosing the
    -- same identifier are not retrying each other's call, and one must not
    -- receive the other's result.
    CONSTRAINT ux_tool_invocation UNIQUE (caller_subject, tool_name, request_id)
);

CREATE INDEX ix_tool_invocation_invoked ON tool_invocation (invoked_at);
CREATE INDEX ix_tool_invocation_correlation ON tool_invocation (correlation_id);
