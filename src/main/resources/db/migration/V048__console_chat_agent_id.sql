-- The agent a console chat acts as.
--
-- The chat opens an ARP-001 relationship under the agent id its credential
-- carries, and every later act must present the same id or the session
-- refuses it as another agent's. That id was being composed from the chat's
-- own name instead — which is how one credential provider happens to name it
-- and no other — so wherever the identity provider named it differently every
-- turn sync was refused. It is written down here, beside the subject and the
-- key it belongs with, so it survives a restart and a re-issued credential.
ALTER TABLE console_chat ADD COLUMN IF NOT EXISTS agent_id VARCHAR(160);

-- What is already on the record: the relationship says who opened it.
UPDATE console_chat c
SET agent_id = s.agent_id
FROM agent_session s
WHERE c.relationship_session_id = s.public_id
  AND c.agent_id IS NULL;
