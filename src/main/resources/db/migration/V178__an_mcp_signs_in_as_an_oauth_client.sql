-- An MCP server EdrakQi signs in to as an OAuth 2.0 client (client credentials grant).
-- The client secret is the endpoint's kept credential (credential_enc, sealed in the vault); these columns say
-- where EdrakQi asks for a token and as whom. Nothing here is secret. Tokens are never stored: they live in memory
-- until shortly before they expire.
ALTER TABLE mcp_endpoint
    ADD COLUMN oauth_token_url VARCHAR(512),
    ADD COLUMN oauth_client_id VARCHAR(256),
    ADD COLUMN oauth_scope     VARCHAR(512),
    ADD COLUMN oauth_audience  VARCHAR(512);
