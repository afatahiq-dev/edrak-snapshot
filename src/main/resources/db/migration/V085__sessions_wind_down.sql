-- ADR-067: idle sessions wind down.
--
-- Production, 15 October 2026: 308 labeeb sessions ACTIVE, 256 of them with no
-- turn for 14-30 days (a cohort opened 17-24 September); 203 SUSPENDED that
-- nothing ever expires. ARP-001 §13 says an expired suspension is sealed as a
-- source, and nothing expired one.
--
-- 1. suspend_reason: why the session is SUSPENDED, as the act that suspended
--    it said ("idle" when EdrakQi's wind-down did it; the agent's own reason
--    otherwise). Cleared when the session is live again. The console shows
--    "suspended: idle".
alter table agent_session add column suspend_reason varchar(64);

-- 2. wound_down_at: when the wind-down first found this conversation idle and
--    stood it down (suspended it, or paused a directed interview). Kept across
--    a resume that carries no real turn, so an agent that reconnects in a loop
--    cannot restart the expiry clock by being re-suspended on every sweep
--    (SES-00000836: 160 resumes in a day, no turn). A real turn after it makes
--    it stale, and the next wind-down overwrites it.
alter table agent_session add column wound_down_at timestamptz;

-- The sweep reads the last turn of every open session.
create index if not exists ix_agent_session_turn_session_recorded
    on agent_session_turn (session_id, recorded_at desc);
