-- ADR-066: a session's events do not loop.
--
-- SES-00000660 (10-15 October 2026): an ACTION-priority notice that needed no
-- answer (CONFIRMATION_REQUIRED, "do not wait on it") was marked requires_ack
-- because its priority was not INFO; Labeeb never acknowledged it, the resume
-- hold rule refused the lastAckSequence ELCP-001 §5.4 allows, and 240 resumes
-- replayed events 4..20 (~4 MB of replay on top of the package). Every resume
-- also refreshed last_activity_at, so the dead session looked like the most
-- recently active conversation and attracted new broadcasts.
--
-- 1. last_reconnected_at: when the agent last resumed or reconnected. A
--    reconnect is not activity; last_activity_at now moves only on a real act
--    in the conversation (open, sync, context update, suspend, close), so the
--    broadcast choice and the retention review read conversation, not
--    connection churn.
alter table agent_session add column last_reconnected_at timestamptz;

-- 2. How many times a resume has carried an event's body. The loop breaker
--    reads it: after ADR-066's limit a deliverable-once event is treated as
--    delivered, and an event that still asks for an acknowledgement stops
--    being replayed in full and is named instead (cursor.outstanding).
alter table agent_session_event add column replay_count integer not null default 0;

-- 3. How an event came to stand acknowledged: ACK (the agent's own
--    acknowledgement), RESUME (lastAckSequence presented on resume, ELCP-001
--    §5.4), DELIVERED (a deliverable-once event carried by the replay the
--    loop-breaker limit of times), POLICY (the owner-approved remediation of
--    rows written under the old priority rule). NULL on rows acknowledged
--    before this column existed, and on every unacknowledged row.
alter table agent_session_event add column acknowledged_by varchar(16);

-- The gauge edrak_session_events_pending counts exactly these rows on every
-- scrape; on production that was 7,197 rows that no in-memory gauge saw.
create index ix_agent_session_event_unacknowledged
    on agent_session_event (session_id, sequence)
    where requires_ack and acknowledged_at is null;
