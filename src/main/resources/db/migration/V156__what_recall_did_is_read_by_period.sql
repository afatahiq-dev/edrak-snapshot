-- Edrak V156: what recall did is read by period (ADR-099; "measure cognitive value", owner's approval of 3 Nov 2026).
--
-- GET /api/v1/recall/value reads a period of the record: the recalls in it, the interventions and EdrakQi turns in
-- it. Neither read had an index that fits, and both are read on every request.
--
--   * audit_event: the recalls are found by occurred_at, the only index that bounds them, and then filtered by
--     action. Four weeks of production is ~130,000 audit rows of which ~15,000 are recalls (measured 3 Nov 2026), so
--     nine rows in ten were read to be thrown away, and the share falls as the rest of the record grows. A partial
--     index over the recall actions alone holds only the rows asked for. RECALL_RATE_LIMITED is in it because the
--     same read counts refusals.
--   * agent_session_event: no index on time at all (only session + sequence), so the interventions, the turns and
--     the suggestions offered in a period were three sequential scans of a 70 MB table (115,000 rows, 3 Nov 2026).
--     Per type and time, a period's INTERVENTIONs (~3,000 in four weeks) and EDRAKQI_TURNs (~1,400) are read
--     directly.
--
-- Indexes only: nothing is written to, and nothing that already reads these tables changes its plan for the worse
-- (both are narrower than the indexes those reads use).

CREATE INDEX ix_audit_event_recall_occurred
    ON audit_event (occurred_at)
    WHERE action IN ('KNOWLEDGE_RECALLED', 'EXPERIENCE_RECALLED', 'RECALL_RATE_LIMITED');

CREATE INDEX ix_agent_session_event_type_created
    ON agent_session_event (event_type, created_at);
