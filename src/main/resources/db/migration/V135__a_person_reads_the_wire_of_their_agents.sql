-- Edrak V135: a person reads the wire of the agents they are given (ADR-092; owner, 29 October 2026).
--
-- Until now the wire was a validator's alone, and a validator reads every agent. The owner asked to let other people
-- into it, each for the agents named: Labeeb's traffic, Nawaar's, or every agent's. The grant is EdrakQi's to keep,
-- not the identity provider's: it names agents the wire hears, which Keycloak knows nothing of, and taking it back
-- must hold on the very next read.
--
--   * person_sub: the person's subject as their sign-in carries it (for a person added in the console, the
--     identity provider's user id, access_request.idp_user_id);
--   * every_agent, or agents: the agent ids, lower-case, matched as the wire's agent filter matches a row
--     (lower(agent_id) or lower(endpoint_name));
--   * one live grant per person: a change rewrites it, a removal closes it, and a later grant is a new row.

CREATE TABLE person_wire_access (
    id            uuid PRIMARY KEY,
    person_sub    varchar(255) NOT NULL,
    every_agent   boolean      NOT NULL DEFAULT false,
    agents        text[]       NOT NULL DEFAULT '{}',
    reason        text         NOT NULL,
    granted_by    varchar(255) NOT NULL,
    granted_at    timestamptz  NOT NULL,
    changed_by    varchar(255),
    changed_at    timestamptz,
    revoked_at    timestamptz,
    revoked_by    varchar(255),
    CONSTRAINT ck_person_wire_access_names_agents CHECK (every_agent OR cardinality(agents) > 0),
    CONSTRAINT ck_person_wire_access_revoked CHECK ((revoked_at IS NULL) = (revoked_by IS NULL))
);

CREATE UNIQUE INDEX ux_person_wire_access_live
    ON person_wire_access (person_sub)
    WHERE revoked_at IS NULL;

-- A grant holder's reading asks for the rows of a set of parties, on either side, newest first: the same rule the
-- agent filter reads, case-insensitively. Without these the list walked the whole capture for a holder of one agent.
CREATE INDEX IF NOT EXISTS mcp_exchange_by_party_agent
    ON mcp_exchange (lower(agent_id), occurred_at DESC);

CREATE INDEX IF NOT EXISTS mcp_exchange_by_party_endpoint
    ON mcp_exchange (lower(endpoint_name), occurred_at DESC)
    WHERE endpoint_name IS NOT NULL;
