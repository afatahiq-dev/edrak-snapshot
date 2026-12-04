-- The wire hears every channel, not only MCP tool calls.
--
-- On 17 October 2026 the owner asked that the whole conversation between
-- EdrakQi and the other agents be captured "on all levels, stream and API".
-- V062 captured MCP tool calls arriving and the MCP consults EdrakQi makes.
-- It did not hear a REST call to /api/v1, a frame EdrakQi pushes down a
-- server-sent stream (session events, a directed session's turns), or the
-- HTTP exchange EdrakQi holds with an external agent such as Helix.
--
-- So each row now says which channel it was heard on:
--
--   MCP   a tool call or notification over the MCP transport (every row so far)
--   REST  a request to EdrakQi's HTTP API and the answer it got
--   SSE   a frame EdrakQi pushed down a server-sent event stream
--   HTTP  an HTTP exchange EdrakQi started with another agent (Helix)
--
-- and, for REST and HTTP, the status the exchange ended with.

alter table mcp_exchange add column channel varchar(8) not null default 'MCP';
alter table mcp_exchange add column status_code integer;

alter table mcp_exchange add constraint mcp_exchange_channel
    check (channel in ('MCP', 'REST', 'SSE', 'HTTP'));

create index mcp_exchange_by_channel on mcp_exchange (channel, occurred_at desc);
