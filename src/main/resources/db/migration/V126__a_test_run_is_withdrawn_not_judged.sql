-- Edrak V126: a test run is withdrawn, not judged (ADR-082; the manufacturing
-- audit of 25 October 2026, findings 1, 11 and 15).
--
-- Nineteen of Nawaar's integration-test interviews ran on production between
-- 19 and 23 October. They brought 904 of the 934 pains waiting for a person,
-- every transaction pattern and service, 58 solutions and 7 experiences. A
-- person sealed 14 of them, so they counted as expert demand, and a sealed
-- session can never be discarded.
--
--   1. agent_session.test_run_at / _by / _reason: the session is a test run.
--      Set at open for a session that says so (its purpose or objective), and
--      by a validator's act for one that did not; null by means "it said so".
--      A test run is never sealed, never counted as demand, never on What
--      needs you and never a reason to ask Helix. On a deployment with a
--      production profile one that says so is refused at open.
--   2. The sessions that already said so are marked, from what they said.
--      Nothing else changes here: the proposals they brought are withdrawn by
--      the validator's act, which writes its own records.
--   3. proposal_withdrawal.test_run_by: a withdrawal made by that act, by the
--      validator named. It quotes nobody, because nobody took it back: it was
--      never a person's to give.
--
-- Numbered V126: V125 is the highest applied on production.

ALTER TABLE agent_session
    ADD COLUMN test_run_at     TIMESTAMPTZ,
    ADD COLUMN test_run_by     VARCHAR(160),
    ADD COLUMN test_run_reason TEXT;

ALTER TABLE agent_session
    ADD CONSTRAINT ck_agent_session_test_run CHECK (
        test_run_at IS NULL OR (test_run_reason IS NOT NULL AND length(btrim(test_run_reason)) > 0));

UPDATE agent_session
SET test_run_at = opened_at,
    test_run_reason = 'It said so when it opened: ' || left(coalesce(nullif(btrim(purpose), ''),
                                                                     context ->> 'business_objective'), 200)
WHERE lower(btrim(coalesce(purpose, ''))) LIKE 'integration test%'
   OR lower(btrim(coalesce(purpose, ''))) LIKE '[integration test]%'
   OR lower(btrim(coalesce(context ->> 'business_objective', ''))) LIKE 'integration test%'
   OR position('[integration test]' IN lower(coalesce(context ->> 'business_objective', ''))) > 0;

CREATE INDEX ix_agent_session_test_run ON agent_session (public_id) WHERE test_run_at IS NOT NULL;

COMMENT ON COLUMN agent_session.test_run_at IS
    'ADR-082: this conversation is an integration test. Never a source, never demand, never on What needs you.';
COMMENT ON COLUMN agent_session.test_run_by IS
    'The validator who said it is a test run; null when the session said so itself when it opened.';

ALTER TABLE proposal_withdrawal ADD COLUMN test_run_by VARCHAR(160);
ALTER TABLE proposal_withdrawal DROP CONSTRAINT ck_proposal_withdrawal_quotes;
ALTER TABLE proposal_withdrawal ADD CONSTRAINT ck_proposal_withdrawal_quotes CHECK (
    jsonb_typeof(quotes) = 'array' AND (jsonb_array_length(quotes) >= 1 OR test_run_by IS NOT NULL));

COMMENT ON COLUMN proposal_withdrawal.test_run_by IS
    'ADR-082: withdrawn with the test run it came from, by this validator; quotes nobody.';
