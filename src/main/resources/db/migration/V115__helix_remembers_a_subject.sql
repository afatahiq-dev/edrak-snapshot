-- The owner, 20 October 2026: "I want Helix to actively participate in
-- enriching the experience manufacturing, and have feedback from EdrakQi to
-- enhance the interaction to be stateful rather than stateless."
-- (ADR-053 amendment 4.)
--
-- 1. One Helix thread per SUBJECT, never per person or conversation: an
--    experience (EXP-) or a pain (PAIN-). Every ask about the subject, and
--    every piece of feedback about it, continues the same thread, so Helix
--    has in its context what it suggested before and what people did with
--    it. Only what is already sent today goes into a thread: the experience
--    as recorded, a pain's statement (which may be in a person's wording, as
--    PAIN_WEIGHT has always sent it), the facets pressed for — never quoted
--    evidence, a person key or a session. A draft from a person's idea
--    (MANUFACTURE) and a conversation with no experience stay one thread per
--    ask, as before.
--
--    A thread is retired after edrak.helix.threads.max-messages messages (or
--    when Helix no longer knows it); the next ask opens a fresh one.
--
-- 2. A fifth kind of feedback, HELIX_PROPOSALS_DECIDED: of what one ENR-
--    request proposed (experiences, pains, knowledge, transaction patterns),
--    which people confirmed and which they rejected — the object's reference,
--    kind, name and the decision, never who decided or why. One QUEUED row per
--    ENR-, refreshed while it waits.

CREATE TABLE helix_thread (
    id             UUID          PRIMARY KEY,
    -- EXP-######## or PAIN-########.
    subject_ref    VARCHAR(32)   NOT NULL,
    -- Helix's own thread id.
    thread_id      VARCHAR(200)  NOT NULL,
    opened_at      TIMESTAMPTZ   NOT NULL,
    last_used_at   TIMESTAMPTZ   NOT NULL,
    -- Messages EdrakQi sent into it: asks and feedback.
    messages       INTEGER       NOT NULL DEFAULT 0,
    retired_at     TIMESTAMPTZ,
    retired_reason VARCHAR(200),
    CONSTRAINT ck_helix_thread_subject CHECK (subject_ref ~ '^(EXP|PAIN)-[0-9]{8}$'),
    CONSTRAINT ck_helix_thread_messages CHECK (messages >= 0)
);

-- One live thread per subject.
CREATE UNIQUE INDEX ux_helix_thread_live ON helix_thread (subject_ref) WHERE retired_at IS NULL;
CREATE INDEX ix_helix_thread_thread ON helix_thread (thread_id);

ALTER TABLE helix_feedback DROP CONSTRAINT ck_helix_feedback_kind;
ALTER TABLE helix_feedback ADD CONSTRAINT ck_helix_feedback_kind CHECK (
    kind IN ('CONFIRMED_PAIN', 'CONFIRMED_EXPERIENCE', 'CONFIRMED_TRANSACTION_PATTERN', 'SUGGESTION_OUTCOME',
             'HELIX_PROPOSALS_DECIDED'));

ALTER TABLE helix_feedback DROP CONSTRAINT ck_helix_feedback_subject;
ALTER TABLE helix_feedback ADD CONSTRAINT ck_helix_feedback_subject CHECK (
    (kind = 'CONFIRMED_PAIN' AND subject_ref ~ '^PAIN-[0-9]{8}$' AND subject_version IS NOT NULL)
    OR (kind = 'CONFIRMED_EXPERIENCE' AND subject_ref ~ '^EXP-[0-9]{8}$' AND subject_version IS NOT NULL)
    OR (kind = 'CONFIRMED_TRANSACTION_PATTERN' AND subject_ref ~ '^TXP-[0-9]{8}$' AND subject_version IS NOT NULL)
    OR (kind = 'SUGGESTION_OUTCOME' AND subject_ref ~ '^SUG-[0-9]{8}$')
    OR (kind = 'HELIX_PROPOSALS_DECIDED' AND subject_ref ~ '^ENR-[0-9]{8}$'));

-- One waiting row per request: a new decision refreshes it.
CREATE UNIQUE INDEX ux_helix_feedback_decided_queued ON helix_feedback (subject_ref)
    WHERE kind = 'HELIX_PROPOSALS_DECIDED' AND state = 'QUEUED';
