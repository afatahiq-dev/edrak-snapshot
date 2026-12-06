-- Edrak V189: a turn is kept as it was recorded, and says who is accountable for a person's words (checklist C-07).
--
-- C-07: stored turns distinguish a person's words from an agent's reading. The application holds it: every column
-- of agent_session_turn is written once (AgentSessionTurn, updatable = false), AgentSessionService.record is the only
-- writer, a HUMAN turn is built only first-hand (the authenticated principal recorded it) or relayed by a named,
-- authenticated agent, and only a HUMAN turn EdrakQi did not compose is a citable statement. The database held only
-- one part of that (ck_agent_session_turn_first_hand_is_human, V066). A native UPDATE could turn an agent's sentence
-- into a person's, or drop the name of the agent that relayed it; a DELETE could take testimony out from under a
-- statement that cites it.
--
-- Nothing in the code updates or deletes these rows (checked 6 Dec 2026). Production on 6 Dec 2026: 25,826 AGENT
-- turns, none first-hand or relayed; 23,246 HUMAN turns relayed; 338 HUMAN first-hand (96 of them a choice EdrakQi
-- composed); no HUMAN turn without either. So both rules hold for every existing row.

-- A person's words always say who put them on the record: the person, or a named agent. An agent's own turn is
-- neither first-hand testimony nor relayed testimony.
ALTER TABLE agent_session_turn ADD CONSTRAINT ck_agent_session_turn_accountable CHECK (
    (role = 'HUMAN' AND (first_hand OR relayed_by IS NOT NULL))
    OR (role = 'AGENT' AND NOT first_hand AND relayed_by IS NULL));

CREATE TRIGGER trg_agent_session_turn_append_only
    BEFORE UPDATE OR DELETE ON agent_session_turn
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'a turn is what was said, by whom and through whom, when it was recorded (C-07, V189). A correction is a '
        'new turn.');
