-- No experience without a pain (the owner's rule, 11 December 2026). The experiences recorded before the rule with no
-- pain on the record are held, and EdrakQi asks Nawaar and Labeeb to find each one's pain (the owner, 11 December 2026:
-- "build the follow-up to find the held experiences' pains"). The ask is ADR-106's pain revelation request, which until
-- now was opened only for a failed run: it is answered the same way (edrak.propose_pain with answersRequest), and its
-- answer places the pain in the experience, which lifts the hold.

ALTER TABLE pain_revelation_request ALTER COLUMN episode_id DROP NOT NULL;

-- FAILED_RUN: an agent reported a run that failed the customer (ADR-106). NO_PAIN: the experience has no pain on the
-- record and is held until one is found.
ALTER TABLE pain_revelation_request ADD COLUMN occasion VARCHAR(16) NOT NULL DEFAULT 'FAILED_RUN';
ALTER TABLE pain_revelation_request ADD CONSTRAINT ck_prr_occasion CHECK (occasion IN ('FAILED_RUN', 'NO_PAIN'));
ALTER TABLE pain_revelation_request ADD CONSTRAINT ck_prr_failed_run_episode CHECK (
    occasion <> 'FAILED_RUN' OR episode_id IS NOT NULL);

-- SETTLED: the experience's pain was found another way (another agent's answer, a person) before this one answered.
ALTER TABLE pain_revelation_request ADD COLUMN settled_at TIMESTAMPTZ;
ALTER TABLE pain_revelation_request DROP CONSTRAINT ck_prr_state;
ALTER TABLE pain_revelation_request ADD CONSTRAINT ck_prr_state CHECK (state IN ('OPEN', 'ANSWERED', 'LAPSED', 'SETTLED'));
ALTER TABLE pain_revelation_request ADD CONSTRAINT ck_prr_settled CHECK (state <> 'SETTLED' OR settled_at IS NOT NULL);

-- One open ask per held experience per agent.
CREATE UNIQUE INDEX ux_prr_no_pain_open ON pain_revelation_request (experience_id, agent_id)
    WHERE occasion = 'NO_PAIN' AND state = 'OPEN';
