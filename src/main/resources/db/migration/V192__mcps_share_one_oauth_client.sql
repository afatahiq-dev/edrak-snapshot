-- One OAuth client, many MCPs (owner, 11 December 2026: "I have same OAuth credentials to access multiple MCPs").
-- A shared client is saved once: its token URL, client id, default scope and audience, and its secret sealed in the
-- vault (EDRAK_MCP_SECRETS_KEY), never returned. An MCP that signs in as it names it; the MCP's own oauth_scope and
-- oauth_audience, when set, are asked for in place of the client's (one Microsoft client, a scope per server).
-- Changing the secret once changes it for every MCP that uses the client. Tokens are never stored.
CREATE TABLE mcp_oauth_client (
    id              UUID          PRIMARY KEY,
    name            VARCHAR(160)  NOT NULL,
    token_url       VARCHAR(512)  NOT NULL,
    client_id       VARCHAR(256)  NOT NULL,
    scope           VARCHAR(512),
    audience        VARCHAR(512),
    secret_enc      BYTEA         NOT NULL,
    secret_set_at   TIMESTAMPTZ   NOT NULL,
    created_by      VARCHAR(160)  NOT NULL,
    created_at      TIMESTAMPTZ   NOT NULL,
    updated_at      TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_mcp_oauth_client_name UNIQUE (name)
);

ALTER TABLE mcp_endpoint
    ADD COLUMN oauth_client_ref UUID REFERENCES mcp_oauth_client (id) ON DELETE RESTRICT;

CREATE INDEX ix_mcp_endpoint_oauth_client ON mcp_endpoint (oauth_client_ref) WHERE oauth_client_ref IS NOT NULL;
