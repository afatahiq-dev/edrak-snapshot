-- A model that counts nothing back has its usage estimated by EdrakQi, and
-- the estimate is marked as one wherever it is shown (LabeebLLM, whose MCP
-- endpoint reports no usage at all, probed 11 October 2026). Conversations
-- recorded before this carry the zeros they were given; those are not
-- re-estimated, because a number written now about a past call would be read
-- as a measurement taken then.
ALTER TABLE console_chat ADD COLUMN tokens_estimated boolean NOT NULL DEFAULT false;
