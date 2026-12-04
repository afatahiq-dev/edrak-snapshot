-- EdrakQi remembers how far it has listened to a conversation.
--
-- On 19 October 2026 EdrakQi stayed silent through Nawaar's first live session:
-- the expert described a pain in plain numbers and the agent proposed nothing,
-- and EdrakQi reacted only to proposals. It now reads the people's turns
-- themselves for what was said and never proposed (UnrecordedWordsFinder).
-- This row is how far it has read: the last turn sequence it looked at, so a
-- restart neither reads a conversation again from its first turn nor asks the
-- agent twice about words it already weighed.
--
-- One row per session, written only by the finder; it carries no words.
-- Numbered V110: production stands at V109; V111 belongs to the prompt's track.

create table unrecorded_words_watermark (
    session_id     uuid        primary key references agent_session (id) on delete cascade,
    last_sequence  integer     not null,
    looked_at      timestamptz not null,
    constraint ck_unrecorded_words_watermark_sequence check (last_sequence >= 0)
);

comment on table unrecorded_words_watermark is
  'How far EdrakQi has read each conversation''s turns for words said and never proposed (owner, 19 Oct 2026).';
