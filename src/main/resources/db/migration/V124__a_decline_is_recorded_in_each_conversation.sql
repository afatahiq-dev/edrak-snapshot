-- Edrak V124: a person's DECLINED on a Helix suggestion is recorded in each
-- conversation it is said in (24 October 2026).
--
-- V099 let one person decline a suggestion once, anywhere: the second
-- DECLINED, from another conversation, wrote nothing. In Nawaar's sessions of
-- 21-22 October (SES-00001000, SES-00001001) a person who had declined in the
-- other session declined there too: Nawaar recorded it, was told "Recorded",
-- and nothing was written.
-- The next move, which reads the outcomes of its own session, never cleared.
--
-- Now one person declines once per conversation. The counts are unchanged:
-- declined_by counts distinct person_keys, and Helix still hears a person's
-- decline once (PersistentHelixSuggestionRegister.record).
--
-- Numbered V124: V123 is the highest on main.

DROP INDEX IF EXISTS ux_helix_outcome_declined;

CREATE UNIQUE INDEX ux_helix_outcome_declined ON helix_suggestion_outcome
    (suggestion_id, person_key, coalesce(session_public_id, ''))
    WHERE outcome = 'DECLINED' AND person_key IS NOT NULL;
