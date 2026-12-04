-- Who put a person's words on the record.
--
-- Until now every HUMAN turn was testimony, and `role` is the agent's word.
-- `speaker`, `text`, `at` and `function` all arrive through relationship_sync
-- as the agent states them, so an agent that synced role=HUMAN with a sentence
-- of its choosing produced a statement fragment in the sealed transcript:
-- human testimony, minted by an agent (component audit 2026-10-10, §0 and §6).
-- composed_by (V064) could not help — it is unreachable from the sync DTOs,
-- which stops an agent demoting testimony and never stopped it minting any.
--
-- The one thing EdrakQi actually witnesses about a human turn is who put it
-- here: the authenticated agent credential that synced it, or the person
-- themselves, signed in to EdrakQi's own console. These two columns record
-- that, and from now on it is also inside the hashed line of the sealed
-- transcript (seal format ARP-001/1.3).
--
--   first_hand  true only when EdrakQi saw the person put the words here
--               themselves. Defaults to false, deliberately: first-hand is a
--               fact EdrakQi records when it witnesses it, never a conclusion
--               drawn from the role, and a row that nobody vouched for must
--               not read as if somebody had.
--   relayed_by  the agent that put a person's words here when the person did
--               not — the credential's agent id, never a value from the body.
--
-- Relayed testimony stays a statement. What somebody told an agent is worth
-- citing; the statement now says whose account it is, and so does every trace
-- that shows it.
--
-- The backfill, and why it is truthful:
--
--   * A person's console chat (console_chat.counterpart = 'HUMAN') synced each
--     statement in-process, on the request the person made while signed in,
--     under the console's agent credential; V063's 189 statements came from
--     that same chat's own transcript. The session acts for the person who
--     opened the chat (acting_for HUMAN, acting_for_id = opened_by). Those are
--     first-hand, and only where the session's principal is the chat's opener.
--   * Every other HUMAN turn was synced by an agent — over MCP, over REST, or
--     relayed by an agent counterpart in the console — and is relayed by the
--     session's agent: that is the credential that held the session, and
--     relationship_sync refuses any other.
--
-- What this does NOT change: whether a turn is a statement. A seal still binds
-- the same quotes to the same sentences, the 149 CLOSING sessions on staging
-- still await a seal, and no pending citation changes state. Whether a
-- confirmation should weigh relayed testimony differently from first-hand is a
-- governance question and is not answered here.

alter table agent_session_turn add column first_hand boolean not null default false;
alter table agent_session_turn add column relayed_by varchar(200);

alter table agent_session_turn add constraint ck_agent_session_turn_first_hand_is_human
    check (not first_hand or (role = 'HUMAN' and relayed_by is null));

comment on column agent_session_turn.first_hand is
  'True only when EdrakQi witnessed the person put these words on the record themselves, '
  'signed in to its own console. An agent''s role=HUMAN is never first-hand.';
comment on column agent_session_turn.relayed_by is
  'The authenticated agent that put a person''s words on the record when the person did not. '
  'Taken from the credential, never from the body.';

update agent_session_turn t
   set first_hand = true
  from agent_session s, console_chat c
 where t.session_id = s.id
   and c.relationship_session_id = s.public_id
   and c.counterpart = 'HUMAN'
   and s.acting_for_type = 'HUMAN'
   and s.acting_for_id = c.opened_by
   and t.role = 'HUMAN';

update agent_session_turn t
   set relayed_by = s.agent_id
  from agent_session s
 where t.session_id = s.id
   and t.role = 'HUMAN'
   and not t.first_hand;

-- The same two facts on a sealed statement, so a citation bound to one carries
-- them. Statements sealed from a session take them from the turn they were
-- sealed from; a statement supplied in a seal request's body has no turn and
-- says neither, which the reader is told as NOT_STATED. The transcript bytes
-- of a seal already made are untouched, and so is its sha256.
alter table source_fragment add column first_hand boolean not null default false;
alter table source_fragment add column relayed_by varchar(200);

alter table source_fragment add constraint ck_source_fragment_first_hand_not_relayed
    check (not first_hand or relayed_by is null);

update source_fragment f
   set first_hand = t.first_hand,
       relayed_by = t.relayed_by
  from source_artifact a, agent_session s, agent_session_turn t
 where f.source_artifact_id = a.id
   and f.locator_type = 'STATEMENT'
   and a.session_id = 'ses:' || s.public_id
   and t.session_id = s.id
   and t.sequence = f.sequence;
