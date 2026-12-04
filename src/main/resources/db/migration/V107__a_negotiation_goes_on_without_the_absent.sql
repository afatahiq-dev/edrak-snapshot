-- Fix 4 follow-up (19 October 2026, the line rehearsal's gaps 5 and 7): a
-- negotiation no longer waits for a party that is not there, and EdrakQi asks
-- the parties for the decision the critic requires.
--
-- Production held no Nawaar session at all. The DOMAIN party fell back to the
-- configured agent, its OFFER notices stayed owed, and AGREED needed every
-- party, so every negotiation would have expired after 30 days with nothing
-- agreed. Now a party that no session can hear — none ever in the area, or
-- none heard any notice within EDRAK_NEGOTIATION_DOMAIN_WAIT (default P3D) —
-- is recorded absent on the negotiation, and the parties present agree
-- without it. The notices stay owed to the absent party and land when it
-- connects; a party that moves after all rejoins and its absence is cleared.
--
-- negotiation.absent_parties: who did not take part, as
--   [{"role": "DOMAIN", "agentId": "nawaar", "since": "<instant>", "reason": "..."}]
-- Empty when every party is present. Recorded by EdrakQi, never by an agent.
--
-- negotiation_notice.kind admits DECISION_REQUEST: once per party and
-- negotiation, EdrakQi asks for the decision explain-preserve-trust demands
-- (and the data-consent, feedback, boundaries and compliance facets the draft
-- lacks) to be recorded with edrak.record_decision, citing the person's words.
-- A request, never a decision: a person confirms what comes back (ADR-004).

ALTER TABLE negotiation ADD COLUMN absent_parties JSONB NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE negotiation ADD CONSTRAINT ck_negotiation_absent_parties CHECK (jsonb_typeof(absent_parties) = 'array');

COMMENT ON COLUMN negotiation.absent_parties IS
    'The parties no session could hear (none in the area, or none within EDRAK_NEGOTIATION_DOMAIN_WAIT): the '
    'parties present agree without them; their notices stay owed. [{role, agentId, since, reason}]';

ALTER TABLE negotiation_notice DROP CONSTRAINT ck_negotiation_notice_kind;
ALTER TABLE negotiation_notice ADD CONSTRAINT ck_negotiation_notice_kind CHECK (
    kind IN ('OFFER', 'COUNTER_OFFER', 'AGREEMENT', 'DECISION_REQUEST'));
