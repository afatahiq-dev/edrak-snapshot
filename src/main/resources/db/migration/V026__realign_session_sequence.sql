-- Repairs sessions whose event counter was rewound by a stale entity flush
-- (found under load on 2026-09-15; SessionSequenceRaceIntegrationTest).
--
-- The counter is allocated by a row-locking UPDATE, but until the entity's
-- next_sequence column became read-only for Hibernate, a request that had
-- loaded the session before a concurrent allocation wrote the old value
-- back. Every later event for such a session collided with an existing
-- sequence, and the failed allocation rolled back with the failed insert,
-- so the session could neither receive a governance action nor close.
--
-- Idempotent: touches only rows whose counter is at or below their highest
-- written sequence, and moves it to one past that sequence. Nothing is
-- deleted; no event is renumbered.
UPDATE agent_session s
   SET next_sequence = m.max_sequence + 1
  FROM (SELECT session_id, MAX(sequence) AS max_sequence
          FROM agent_session_event
         GROUP BY session_id) m
 WHERE m.session_id = s.id
   AND s.next_sequence <= m.max_sequence;
