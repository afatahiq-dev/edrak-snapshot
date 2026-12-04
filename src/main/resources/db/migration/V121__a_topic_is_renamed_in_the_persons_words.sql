-- ADR-079 (owner, 23 October 2026, after the SES-00000995 trial): a topic the
-- digest's model moved to and named ("current customer experience") is
-- renamed once in the person's own words («فائض الاكل والمواد») when they
-- named it. A rename is the next version with the same start, so Helix's asks,
-- the experts' pains and the moves read the new subject. Numbered V121: V120
-- is the highest on main and in production.

alter table conversation_topic drop constraint ck_conversation_topic_reason;
alter table conversation_topic add constraint ck_conversation_topic_reason
    check (reason in ('PERSON_SAID', 'JUDGEMENTS', 'RENAMED'));
