-- Edrak V097: customer demand counts beside expert demand (ADR-072; ADR-069;
-- BAIP-001 §12A.2).
--
-- When Labeeb brings a pain in a person's words (edrak.propose_pain), the
-- words were cited on the pain and an audit row said PAIN_OBSERVED, but who
-- was observed was nowhere a query could count. pain_observation is that
-- count's ground: one row per time an agent brought a person's pain, on both
-- paths of the intake —
--
--   MATCHED  the pain was on the list; the words were cited on the matched
--            pain's version (PainRegister.observe);
--   NEW      it was not; the words were proposed as a new pain.
--
-- person_key is the observed person, as faithfully as the session can say:
--
--   ACTING_FOR  the session acts for a HUMAN principal (an interview session,
--               HUMAN_MEDIATED_AGENT, ELCP §2): 'human:' || acting_for_id;
--   SPEAKER     otherwise the speaker_principal_ref the agent gave on the
--               person's turn the words were found in, when exactly one:
--               'speaker:' || ref;
--   SESSION     otherwise the session itself — one interview session is one
--               person (ELCP §3: "never mix two people in one interview
--               session"), the rule the demand ledger already applies to an
--               expert without a key: 'session:' || SES-.
--
-- The key is never returned; only counts of distinct keys leave the record.
-- Rows are written once and never updated. Nothing is backfilled: no agent
-- brought a pain in production before this.

CREATE TABLE pain_observation (
    id                UUID         PRIMARY KEY,
    pain_id           UUID         NOT NULL REFERENCES pain (id),
    pain_public_id    VARCHAR(32)  NOT NULL,
    pain_version      BIGINT       NOT NULL,
    origin            VARCHAR(16)  NOT NULL,
    agent_id          VARCHAR(160) NOT NULL,
    agent_class       VARCHAR(32)  NOT NULL,
    session_public_id VARCHAR(32)  NOT NULL,
    person_key        VARCHAR(240) NOT NULL,
    person_key_source VARCHAR(16)  NOT NULL,
    quotes            JSONB        NOT NULL,
    relation_type     VARCHAR(16),
    experience_ref    VARCHAR(64),
    observed_at       TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ck_pain_observation_origin CHECK (origin IN ('MATCHED', 'NEW')),
    CONSTRAINT ck_pain_observation_pain_ref CHECK (pain_public_id ~ '^PAIN-[0-9]{8}$'),
    CONSTRAINT ck_pain_observation_key_source CHECK (person_key_source IN ('ACTING_FOR', 'SPEAKER', 'SESSION')),
    CONSTRAINT ck_pain_observation_quotes CHECK (jsonb_typeof(quotes) = 'array' AND jsonb_array_length(quotes) > 0),
    CONSTRAINT ck_pain_observation_relation CHECK (
        (relation_type IS NULL AND experience_ref IS NULL)
        OR (relation_type IN ('FELT_IN', 'FELT_LEAVING', 'FELT_ENTERING') AND experience_ref IS NOT NULL))
);

CREATE INDEX ix_pain_observation_pain ON pain_observation (pain_id, person_key);
CREATE INDEX ix_pain_observation_session ON pain_observation (session_public_id);

COMMENT ON TABLE pain_observation IS
  'One row per time an agent brought a person''s pain (edrak.propose_pain), MATCHED or NEW. Customer demand '
  '(ADR-072) counts distinct person_key on confirmed pains related to an experience.';
COMMENT ON COLUMN pain_observation.person_key IS
  'The observed person: human:<acting_for_id>, speaker:<speaker_principal_ref> or session:<SES->. Never returned; '
  'only distinct counts are.';
