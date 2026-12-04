-- ADR-079 part 7 (owner, 24 October 2026, after the SES-00000995 trial): the
-- person said «عندي الم جديد» and the conversation stayed on food surplus,
-- so Helix was asked about the old subject. A topic the person opens without
-- naming it is recorded as OPENED, and renamed in their words when they say
-- what it is. Numbered V122: V121 is the highest on main and in production.

alter table conversation_topic drop constraint ck_conversation_topic_reason;
alter table conversation_topic add constraint ck_conversation_topic_reason
    check (reason in ('PERSON_SAID', 'JUDGEMENTS', 'RENAMED', 'OPENED'));
