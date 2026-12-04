-- Edrak V138: a withdrawn build request stops asking (owner, 1 November 2026: "go ahead with the fix").
--
-- On 31 October BLD-00000001 and BLD-00000002 were withdrawn by a person, and the 25 BUILD_REQUEST interventions
-- they had raised in Labeeb's conversations stayed unacknowledged: each was replayed on every reconnect, asking the
-- builder to build what ISC had taken back. From this release a withdrawal closes them (BuildHandoverService
-- .tellWithdrawn). This closes the ones withdrawn before it, the same way: acknowledged_by WITHDRAWN, never ACK, so
-- the record does not say the builder received them.
UPDATE agent_session_event ev
   SET acknowledged_at = now(), acknowledged_by = 'WITHDRAWN'
  FROM build_request b
 WHERE ev.event_type = 'INTERVENTION'
   AND ev.payload->>'type' = 'BUILD_REQUEST'
   AND ev.acknowledged_at IS NULL
   AND ev.payload->'institutionalContext'->'knowledgeRefs'->>0 = b.public_id
   AND b.state = 'WITHDRAWN';
