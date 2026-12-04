-- A conversation EdrakQi leads with an agent (Labeeb) is the same conversation
-- it leads with a person, on the same record: who the counterpart is decides
-- what counts as evidence and how EdrakQi opens.
ALTER TABLE console_chat
    ADD COLUMN counterpart          VARCHAR(16) NOT NULL DEFAULT 'HUMAN',   -- HUMAN | AGENT
    ADD COLUMN counterpart_agent_id VARCHAR(160);
