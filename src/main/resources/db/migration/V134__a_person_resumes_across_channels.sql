-- Edrak V134: a person resumes across channels (ADR-091; owner, 28 October 2026).
--
-- When Labeeb or Nawaar relays a linked person (ADR-049 amendment 2), every sync of that conversation
-- carries what the same person started elsewhere and left open: the sessions they spoke in, and the pains,
-- experiences, solutions, transaction patterns and opportunities put on the record there. Nothing new is stored:
-- the initiations are read from the record, so two indexes for the two ways a person is found.
--
--   * agent_session_turn.speaker_principal_ref: the sessions a person spoke in (OwnConversations reads it too, and
--     until now scanned every turn);
--   * pain_observation.person_key: the pains a person was observed with, 'speaker:' || sub or 'human:' || sub.

CREATE INDEX IF NOT EXISTS ix_agent_session_turn_speaker
    ON agent_session_turn (speaker_principal_ref, session_id)
    WHERE speaker_principal_ref IS NOT NULL;

CREATE INDEX IF NOT EXISTS ix_pain_observation_person
    ON pain_observation (person_key);
