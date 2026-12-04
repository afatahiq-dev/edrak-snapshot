-- Edrak V116: a customer corroborates a pain domain experts brought (ADR-077,
-- open point 4; owner, 22 October 2026).
--
-- EdrakQi offers a customer conversation the pains Nawaar's experts brought
-- (EXPERT_PAIN_NEARBY). When the customer says "yes, we meet that too", their
-- words rarely reach the 0.5 overlap MATCHED needs: two speakers seldom use
-- the same words. edrak.propose_pain now takes corroborates = PAIN-…, the pain
-- EdrakQi offered, and records the customer's words on it directly.
--
-- A third origin for pain_observation keeps that observation apart from a
-- lexical MATCHED one, so it can be told and counted on its own:
--
--   CORROBORATED  the agent named a pain EdrakQi offered to this customer
--                 conversation, and the customer's own words were cited on it.
--
-- Customer demand (ADR-072) counts every origin alike: a corroboration is one
-- more distinct person beside the experts. Nothing is backfilled.

ALTER TABLE pain_observation DROP CONSTRAINT ck_pain_observation_origin;
ALTER TABLE pain_observation ADD CONSTRAINT ck_pain_observation_origin
    CHECK (origin IN ('MATCHED', 'NEW', 'CORROBORATED'));

COMMENT ON TABLE pain_observation IS
  'One row per time an agent brought a person''s pain (edrak.propose_pain), MATCHED, NEW or CORROBORATED (the '
  'customer''s words on an expert''s pain EdrakQi offered). Customer demand (ADR-072) counts distinct person_key on '
  'confirmed pains related to an experience.';
