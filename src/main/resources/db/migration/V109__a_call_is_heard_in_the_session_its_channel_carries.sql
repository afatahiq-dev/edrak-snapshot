-- A call is heard in the session its MCP channel carries.
--
-- On 19 October 2026 the owner looked at the Agent conversations page and did
-- not see EdrakQi's side. Part of it was not on the page at all: 120 MCP
-- calls in seven days (edrak.recall_experience 74, get_definitions,
-- get_constitution, get_experience, find_similar_experiences, ...) were
-- written with no session, because the wire took the session from a
-- sessionId argument and those reads take none. Their mcp_session_id ties
-- each to the channel relationship_open or relationship_resume bound to one
-- conversation. New rows are named at record time from that binding; the
-- dialogue finds the rows already written by their channel, and the channel's
-- sessions by the same index, so neither read scans the wire.
--
-- Numbered V109: production stands at V107 and V108 belongs to another track.

create index mcp_exchange_by_mcp_session on mcp_exchange (mcp_session_id, occurred_at desc)
    where mcp_session_id is not null;

-- An agent chat's own record (the tools EdrakQi called in it) is found by the
-- relationship session the chat holds.
create index console_chat_by_relationship on console_chat (relationship_session_id)
    where relationship_session_id is not null;
