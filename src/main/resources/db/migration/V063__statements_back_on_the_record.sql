-- Words a person said, put back on the record they were dropped from.
--
-- Between 16 and 28 September 2026 every console conversation opened its
-- ARP-001 relationship under one agent id and claimed another on every turn
-- after it: relationshipIdentity composed "console-" + chatId, while the
-- identity provider's realm names the agent console-chat. relationship_sync
-- refused each turn as belonging to an agent no session holds, syncTurn
-- swallowed the refusal into a warning, and the chat carried on. a87b6df
-- fixed the identity on 28 September and backfilled the agent id, so new
-- conversations sync correctly — verified on staging, where conversations held
-- on 1, 2 and 6 October lost nothing.
--
-- But a code fix is not a data fix. 189 of the 300 statements ever made in a
-- console conversation are still only in console_chat.transcript and have
-- never been a turn, across 39 conversations. The distinction matters because
-- the two records are not interchangeable: the transcript is what was said,
-- and agent_session_turn is what may be cited. CitationService resolves a
-- quote only against HUMAN turns, so a proposal quoting one of those 189
-- statements resolves against nothing — and a seal does not leave such a quote
-- waiting, it stamps it as words nobody has been shown to have said, which
-- ObjectSourceRef can never take back. On staging 28 citations are in exactly
-- that position: verbatim quotations of real statements, condemnable only
-- because the sentence they quote was dropped on its way to the record.
--
-- What is provable here, and it is the whole basis for writing: the transcript
-- is EdrakQi's own record of the conversation, written in the same request that
-- tried and failed to sync the turn. A HUMAN statement in it with no turn
-- carrying the turn_ref that sync would have used is a statement sync refused.
-- Nothing is reconstructed, inferred or translated; each row below is the text
-- the person typed, with the function they spoke for and the moment they spoke.
--
-- spoken_at is the transcript's own timestamp — when the person spoke, not when
-- we noticed — because the seal's window is built from a conversation's first
-- and last word, and dating these today would move the window past the
-- conversation and sweep in citations from others. recorded_at is now, which is
-- the truth: said then, recorded late.
--
-- sequence continues after the session's highest, rather than interleaving by
-- time. Interleaving would renumber turns that are already recorded, and a
-- sequence is how a citation names the statement it resolved against. Order is
-- carried by spoken_at, which is the honest place for it.
--
-- NOT touched, deliberately:
--   * agent turns. ADR-036 makes only human statements evidence; the agent's
--     words are kept beside them and are never quotable, so restoring them
--     would change nothing a citation can reach.
--   * any statement already on the record. The not-exists below is on
--     (session_id, turn_ref), the same key sync treats as idempotent, so this
--     migration is safe to re-run and cannot duplicate a turn.
--   * the window fault, which is a separate thing: 20 citations are verbatim in
--     a turn that was recorded correctly and still cannot resolve, because the
--     citation is written ~20 s after the session's closed_at and falls outside
--     the span a seal considers. No backfill reaches those; the window does.
--   * every quote that is in no stored text at all. 38 citations quote words
--     that are in no transcript, no turn, no event payload. This restores only
--     words EdrakQi actually holds.
--
-- One statement is 43,875 characters and exceeds the 20,000 MAX_TURN_CHARS that
-- sync enforces, so sync would still refuse it. It is inserted anyway: that
-- limit bounds how much an agent may send in one request, and it is not a rule
-- about how much a person is allowed to have said. Dropping it here would be
-- EdrakQi deciding it did not hear the longest thing anyone told it.

insert into agent_session_turn (id, session_id, sequence, turn_ref, role,
                                speaker_function, speaker_principal_ref, text, spoken_at, recorded_at)
select gen_random_uuid(),
       s.id,
       base.max_sequence + row_number() over (partition by s.id order by (e->>'sequence')::int),
       'h-' || (e->>'sequence'),
       'HUMAN',
       e->>'speakerFunction',
       c.opened_by,
       e->>'text',
       (e->>'at')::timestamptz,
       now()
from console_chat c
         join agent_session s on s.public_id = c.relationship_session_id
         cross join lateral jsonb_array_elements(c.transcript) e
         join lateral (select coalesce(max(t.sequence), 0) as max_sequence
                       from agent_session_turn t
                       where t.session_id = s.id) base on true
where e ->> 'speaker' = 'HUMAN'
  and (e ->> 'statement')::boolean
  and e ->> 'text' is not null
  and e ->> 'speakerFunction' is not null
  and not exists (select 1
                  from agent_session_turn t
                  where t.session_id = s.id
                    and t.turn_ref = 'h-' || (e ->> 'sequence'));
