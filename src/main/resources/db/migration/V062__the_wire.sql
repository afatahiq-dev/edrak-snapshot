-- Every exchange on EdrakQi's wire, as it happened.
--
-- Ammar asked why he cannot see all the traffic to EdrakQi, wanting what
-- Wireshark gives: not a summary of what was decided, but what was asked and
-- what came back. The answer was that nothing recorded it. The console shows
-- turns an agent chose to sync, events EdrakQi pushed, and audit rows naming
-- the EFFECT of a call. No table anywhere held a tool call's arguments or its
-- result, so of 3,657 recorded calls by one agent, the content of every single
-- one was gone. `tool_invocation` is an idempotency ledger over three write
-- tools with no payload and no session.
--
-- This is the capture. One row per exchange, both directions: a tool call
-- arriving from an agent, and a consult EdrakQi makes of somebody else.
--
-- Two deliberate limits, because a capture of governed content is not a free
-- good:
--
--   * Payloads are capped and the cap is RECORDED, not hidden. request_bytes
--     and response_bytes are the true sizes; request_body and response_body
--     may be shorter. A reader can always tell they are looking at part of
--     something rather than all of it, which is the difference between a
--     truncated capture and a misleading one.
--   * Anything that looks like a credential is replaced before it is stored.
--     A capture that records tokens is a second place to steal them from.
--
-- Retention is deliberately not implemented here. These rows carry governed
-- enterprise content and their disposal is a governed act; the existing
-- retention machinery already refuses to purge without a signature, and this
-- table joins that regime rather than inventing a private one.

create table mcp_exchange (
    id                  uuid primary key,
    occurred_at         timestamptz   not null,
    direction           varchar(16)   not null,
    tool_name           varchar(200)  not null,
    caller_subject      varchar(400),
    actor_type          varchar(32),
    agent_id            varchar(200),
    session_public_id   varchar(64),
    mcp_session_id      varchar(200),
    correlation_id      varchar(200),
    endpoint_name       varchar(200),
    outcome             varchar(16)   not null,
    error_text          text,
    duration_ms         bigint,
    request_body        jsonb,
    response_body       text,
    request_bytes       bigint        not null default 0,
    response_bytes      bigint        not null default 0,
    truncated           boolean       not null default false,

    constraint mcp_exchange_direction check (direction in ('INBOUND', 'OUTBOUND')),
    constraint mcp_exchange_outcome   check (outcome in ('ANSWERED', 'REFUSED', 'FAILED'))
);

-- The reader's questions, in the order a person asks them: what just happened,
-- what did this agent do, what happened in this conversation, and what did
-- this tool do.
create index mcp_exchange_recent      on mcp_exchange (occurred_at desc);
create index mcp_exchange_by_agent    on mcp_exchange (agent_id, occurred_at desc);
create index mcp_exchange_by_session  on mcp_exchange (session_public_id, occurred_at desc);
create index mcp_exchange_by_tool     on mcp_exchange (tool_name, occurred_at desc);
