-- Whose words a turn is, when they are not the speaker's.
--
-- Rule 16 of the console instruction tells the conversation to treat a pressed
-- choice as what the person said. That is right about the act — choosing is
-- answering, and the conversation has to carry on from it — and wrong about the
-- words. chat.js implements a choice as `$("chat-text").value = b.dataset.say;
-- send()`, so EdrakQi's own button sentence arrives indistinguishable from
-- typing: synced as a HUMAN turn carrying the person's function, made a
-- statement by planFor, and therefore quotable. A quote of it then *resolves*,
-- and the evidence gate certifies a sentence nobody said instead of catching
-- it. That is the one failure mode the gate exists to prevent, arriving through
-- the one channel it cannot see.
--
-- composed_by is null for almost every turn and that is the ordinary case: the
-- person typed it, or an agent relayed what somebody said. 'AGENT' means
-- EdrakQi wrote the sentence and the speaker selected it. The turn stays in the
-- transcript, because the act happened and the record should show it; it stops
-- being a statement, because the words are not testimony.
--
-- Measured on staging before this ran: 73 HUMAN turns across 20 conversations
-- are sentences EdrakQi offered, and 15 pending citations across 9 objects
-- quote one of them. None is bound yet — no conversation has ever been sealed —
-- so this is prevention, not repair, and that is the only reason the column can
-- be added without also having to undo something.
--
-- The backfill reads the model history, which is where the offered choices
-- actually survive: console_offer_choices emits them to the browser and stores
-- nothing of its own, but the tool_use block stays in console_chat.history with
-- its input intact. Both `say` and `label` are matched, because the client
-- sends `say || label`. jsonb_typeof guards both nestings: a message's content
-- is sometimes a bare string rather than an array, and an unreadable choice
-- list must cost one mark rather than the migration.
--
-- NOT touched, deliberately:
--   * AGENT turns. Already never evidence (ADR-036), so marking them would say
--     nothing new.
--   * turns of any conversation with no console chat behind it. An agent's own
--     relationship over MCP has no button to press; `relationship_sync` cannot
--     set this column, and an agent cannot claim its own words are someone
--     else's.
--   * the question of what the 15 citations should now say. They stop being
--     bindable to a sentence their author composed, which is the truth; whether
--     each is then honest evidence resting elsewhere, or no evidence at all, is
--     a reading of nine objects and not a migration.
--
-- One thing this does NOT catch, and it is the harder half: a sentence the
-- agent composed and the person then retyped or approved in their own words is
-- indistinguishable from testimony, here and anywhere. This marks what EdrakQi
-- can prove it wrote.

alter table agent_session_turn add column composed_by varchar(16);

comment on column agent_session_turn.composed_by is
  'Who composed these words when it was not the speaker. NULL for the speaker''s '
  'own words. ''AGENT'' means EdrakQi wrote the sentence and the speaker chose '
  'it, so the turn is an act on the record and not testimony: planFor does not '
  'make it a statement and no quote of it can resolve against it.';

update agent_session_turn t
   set composed_by = 'AGENT'
  from agent_session s, console_chat c
 where t.session_id = s.id
   and c.relationship_session_id = s.public_id
   and t.role = 'HUMAN'
   and t.composed_by is null
   and exists (select 1
                 from jsonb_array_elements(c.history || c.history_archive) msg,
                      jsonb_array_elements(case when jsonb_typeof(msg -> 'content') = 'array'
                                                then msg -> 'content' else '[]'::jsonb end) blk,
                      jsonb_array_elements(case when blk ->> 'name' = 'console_offer_choices'
                                                  and jsonb_typeof(blk -> 'input' -> 'choices') = 'array'
                                                then blk -> 'input' -> 'choices' else '[]'::jsonb end) ch
                where btrim(t.text) in (btrim(ch ->> 'say'), btrim(ch ->> 'label')));

create index ix_agent_session_turn_composed
    on agent_session_turn (session_id)
    where composed_by is not null;
