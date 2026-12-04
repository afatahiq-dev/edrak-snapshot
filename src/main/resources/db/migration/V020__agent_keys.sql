-- Agent access keys: the bearer tokens an MCP client (a Claude agent, a Hub
-- component) presents to EdrakQi, issued from the console by a human holding
-- the validate scope, and revocable.
--
-- Issuing a key is an act of authority over who may act as an agent, so it is
-- recorded like one: who issued it, for which agent identity, with which
-- function, clearance and scopes, until when — and who withdrew it. The token
-- itself is never stored; only its jti, so a presented token can be refused
-- after revocation without EdrakQi ever holding a secret it could leak.
CREATE SEQUENCE agent_key_public_id_seq START 1;

CREATE TABLE agent_key (
    id                 UUID         PRIMARY KEY,
    public_id          VARCHAR(32)  NOT NULL,
    jti                UUID         NOT NULL,
    agent_id           VARCHAR(160) NOT NULL,
    subject            VARCHAR(160) NOT NULL,
    function_code      VARCHAR(64)  NOT NULL,
    clearance          VARCHAR(32)  NOT NULL,
    scopes             TEXT[]       NOT NULL,
    purpose            TEXT         NOT NULL,
    issued_by          VARCHAR(160) NOT NULL,
    issued_at          TIMESTAMPTZ  NOT NULL,
    expires_at         TIMESTAMPTZ  NOT NULL,
    revoked_by         VARCHAR(160),
    revoked_at         TIMESTAMPTZ,
    revocation_reason  TEXT,
    CONSTRAINT ux_agent_key_public_id UNIQUE (public_id),
    CONSTRAINT ux_agent_key_jti       UNIQUE (jti)
);

CREATE INDEX ix_agent_key_agent ON agent_key (agent_id, issued_at DESC);
