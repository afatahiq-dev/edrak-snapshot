-- EdrakQi talks to Labeeb (owner's rule, 16 Sep): a registered MCP may be
-- consulted from the conversation. That needs a standing credential, kept
-- encrypted at rest under a key that lives only in the environment, and a
-- list — chosen by a person — of which of the server's tools EdrakQi may use.
ALTER TABLE mcp_endpoint
    ADD COLUMN credential_enc     BYTEA,
    ADD COLUMN credential_set_at  TIMESTAMPTZ,
    ADD COLUMN consult_tools      JSONB NOT NULL DEFAULT '[]'::jsonb;
