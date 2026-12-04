-- A conversation follows its topic (ADR-079).
--
-- On 22 October 2026 a customer conversation with Labeeb (230 turns over two
-- days) had opened on an app that reveals game and app secret codes. At about
-- turn 194 the person said, in their own words, "no, no… I don't want this,
-- I want surplus management", and spoke of a food and clothing surplus
-- platform from then on. Every sync answer still carried the opening purpose
-- as settled.subject, and Labeeb was pulled back to the old topic twice: the
-- purpose and context.business_objective are immutable, and nothing else said
-- what the conversation was about now.
--
-- One row per topic the conversation moved to, append-only: version 2 is the
-- first shift, version 3 the next. No row means the opening topic (version 1,
-- since_sequence 0), which is the session's purpose. The highest version is
-- the current topic; earlier rows stay, so the console can show the changes.
-- Written only by ConversationTopics. Numbered V117: V116 is the highest on
-- main and in production.

create table conversation_topic (
    session_id         uuid         not null references agent_session (id) on delete cascade,
    version            integer      not null,
    subject            text         not null,
    since_sequence     integer      not null,
    shifted_at         timestamptz  not null,
    reason             varchar(32)  not null,
    evidence_turn_ref  varchar(160),
    cue                text,
    constraint pk_conversation_topic primary key (session_id, version),
    constraint ck_conversation_topic_version check (version >= 2),
    constraint ck_conversation_topic_since check (since_sequence >= 0),
    constraint ck_conversation_topic_reason check (reason in ('PERSON_SAID', 'JUDGEMENTS'))
);

comment on table conversation_topic is
  'What each conversation is about now, after the person moved it: append-only history of its topic shifts (ADR-079, 22 Oct 2026).';
