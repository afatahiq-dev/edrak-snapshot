-- A session that never held a turn cannot have touched anything.
--
-- Until 4 October 2026 InterventionTriggers.onRecall recorded the objects a
-- recall returned into *every* live session of the recalling agent. The touch
-- was made in one conversation and written into all of them. On staging that
-- left 243 sessions claiming 7,228 touches without ever having held a single
-- turn, against 221 sessions that do have turns and so may have touched
-- something genuinely.
--
-- The code no longer broadcasts, but a code fix is not a data fix: the claims
-- already written stay written, and hasTouched is the materiality predicate
-- ruling R-C relies on to keep an act out of conversations it did not happen
-- in. So the false claims have to go, and only the ones provably false can.
--
-- Provable here means exactly one thing: the session has no turn. A session
-- with no turn has held no conversation, so it has recalled, cited and
-- proposed nothing, so every object in its touched_objects arrived by
-- broadcast. That is decidable from the record and is all this touches.
--
-- NOT touched, and deliberately: sessions that do have turns. Some of their
-- claims are genuine and some arrived by the same broadcast, and after the
-- fact the two are indistinguishable — the touch carried no provenance saying
-- which recall put it there. Clearing them would discard real materiality and
-- silence notices that are owed; leaving them overstates interest in a
-- conversation that at least exists. Overstating interest in a real
-- conversation is the smaller harm, and it decays as those sessions close.
-- Stated here rather than fixed quietly.

update agent_session
   set context = jsonb_set(context, '{touched_objects}', '[]'::jsonb)
 where context ? 'touched_objects'
   and jsonb_array_length(coalesce(context -> 'touched_objects', '[]'::jsonb)) > 0
   and not exists (select 1 from agent_session_turn t where t.session_id = agent_session.id);
