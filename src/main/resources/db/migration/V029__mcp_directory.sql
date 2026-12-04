-- The MCPs EdrakQi lives among — Labeeb, the capabilities, the enterprise
-- agents — as a person registers and tests them from the console. What is
-- kept is the endpoint and what discovery found there; never a credential:
-- EdrakQi has no standing need to call these servers (it demands, they
-- connect to it), so a test uses a bearer the person supplies and the
-- server forgets.
CREATE TABLE mcp_endpoint (
    id                 UUID PRIMARY KEY,
    name               VARCHAR(160) NOT NULL,
    kind               VARCHAR(32)  NOT NULL,          -- LABEEB | CAPABILITY | ENTERPRISE | OTHER
    url                VARCHAR(512) NOT NULL,          -- base URL, e.g. https://labeeb.isc.local
    transport          VARCHAR(32)  NOT NULL,          -- STREAMABLE_HTTP | SSE
    endpoint_path      VARCHAR(160) NOT NULL,          -- /mcp for streamable HTTP, /sse for SSE
    auth_mode          VARCHAR(32)  NOT NULL,          -- NONE | BEARER
    expected_registry_id VARCHAR(160),                 -- for a capability: the id it should identify itself with
    notes              TEXT,
    created_by         VARCHAR(255) NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL,
    updated_at         TIMESTAMPTZ  NOT NULL,
    last_tested_at     TIMESTAMPTZ,
    last_test_ok       BOOLEAN,
    last_test_message  TEXT,
    discovery          JSONB,                          -- server info, instructions, capabilities, tools, resources, prompts
    CONSTRAINT ux_mcp_endpoint_name UNIQUE (name)
);
