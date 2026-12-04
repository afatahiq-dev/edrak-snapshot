-- Edrak V137: an agent's turn is the question it asked (ADR-094; owner, 1 November 2026: "go with option A and start
-- building").
--
-- Under ARP-001 v1.2 an agent syncs, for its own turns, the question it put to the person (at most 300 characters)
-- instead of its whole reply, and the sha256 of that reply, so the record shows the reply existed without holding it.
-- The person's turns are unchanged: verbatim, the evidence everything rests on. Turns recorded under v1.1 keep their
-- text and have no fingerprint.
ALTER TABLE agent_session_turn ADD COLUMN said_sha256 VARCHAR(64);

COMMENT ON COLUMN agent_session_turn.said_sha256 IS
    'ADR-094: under ARP-001 v1.2, the sha256 of the agent''s whole reply; its text is the question it asked. Null otherwise.';
