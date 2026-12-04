-- EdrakQi remembers what a conversation has already settled.
--
-- On 19 October 2026 Labeeb came back to SES-00000638 (a health
-- consultation, 361 turns over 10 and 19 October) and asked the person again
-- what had been settled nine days before. The person: "why are you repeating
-- details we already talked about?", then "you keep repeating, when will you
-- finish??". Every resume had answered sessionContext: null and nothing else,
-- so the agent had nothing to check before asking.
--
-- This row is the conversation's digest: the agent's questions with the
-- person's answers in the person's own words (turn refs kept), what the person
-- left undecided, contradictions (both answers, never one overwriting the
-- other) and the last open question. Built after syncs, incrementally from
-- last_sequence; handed to the agent on every resume and, when it changed, on
-- the next sync (delivered_version is the version last handed over).
--
-- One row per session, written only by ConversationDigests. Numbered V113:
-- production stands at V109; V110 to V112 belong to other tracks.

create table conversation_digest (
    session_id         uuid         primary key references agent_session (id) on delete cascade,
    last_sequence      integer      not null,
    digest             jsonb        not null,
    digest_version     varchar(64)  not null,
    read_by            varchar(16)  not null,
    built_at           timestamptz  not null,
    delivered_version  varchar(64),
    constraint ck_conversation_digest_sequence check (last_sequence >= 0),
    constraint ck_conversation_digest_read_by check (read_by in ('MODEL', 'CUES'))
);

comment on table conversation_digest is
  'What each conversation has already settled, so an agent never re-asks it (owner, 19 Oct 2026, SES-00000638).';
