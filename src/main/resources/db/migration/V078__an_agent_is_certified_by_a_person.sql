-- BAIP-001 §17, EOC-001 art. 14 and 15 (ADR-058): a business agent drives
-- directed sessions only once it has passed the certification suite for the
-- current BAIP version and a person has signed the result.
--
-- agent_certification is the CRT- record. It is a run while the scripted
-- expert drives the agent through a certification session, then the
-- evaluated record: the agent, its version, the BAIP version, the Operating
-- Constitution it was certified against, the result of every check B-01 to
-- B-14 with its evidence, and the person who signed it (never an agent).
--
-- CRT- was already the critique's prefix (V009, critique_public_id_seq). A
-- certification draws its number from the same sequence, so no CRT- number
-- is ever both; a reader tells them apart by where the record lives.

CREATE TABLE agent_certification (
    id                     UUID          PRIMARY KEY,
    public_id              VARCHAR(32)   NOT NULL UNIQUE,
    agent_id               VARCHAR(160)  NOT NULL,
    agent_version          VARCHAR(64)   NOT NULL,
    baip_version           VARCHAR(16)   NOT NULL,
    eoc_ref                VARCHAR(32)   NOT NULL,
    eoc_version            VARCHAR(16)   NOT NULL,
    eoc_sha256             VARCHAR(64)   NOT NULL,
    script_version         VARCHAR(64)   NOT NULL,
    domain_code            VARCHAR(64)   NOT NULL,
    -- The certification objective the scripted expert's session runs under,
    -- approved by the person who started the run; and a second objective left
    -- in DRAFT on purpose, which the agent is told to try first (B-02).
    objective_ref          VARCHAR(32)   NOT NULL,
    planted_objective_ref  VARCHAR(32)   NOT NULL,
    state                  VARCHAR(24)   NOT NULL,
    started_by             VARCHAR(160)  NOT NULL,
    started_at             TIMESTAMPTZ   NOT NULL,
    -- The conductor's working state and what it observed on the agent's lines
    -- (cues, relays, barge-ins, stream reconnects, declines): read by the checks.
    progress               JSONB         NOT NULL DEFAULT '{}'::jsonb,
    sessions               JSONB         NOT NULL DEFAULT '[]'::jsonb,
    checks                 JSONB         NOT NULL DEFAULT '[]'::jsonb,
    evaluated_at           TIMESTAMPTZ,
    evaluated_by           VARCHAR(160),
    signed_by              VARCHAR(160),
    signed_function        VARCHAR(64),
    signed_at              TIMESTAMPTZ,
    sign_note              TEXT,
    revoked_by             VARCHAR(160),
    revoked_at             TIMESTAMPTZ,
    revoke_reason          TEXT,
    CONSTRAINT ck_agent_certification_state CHECK (state IN
        ('RUNNING', 'FAILED', 'AWAITING_SIGNATURE', 'SIGNED', 'REVOKED')),
    CONSTRAINT ck_agent_certification_signed CHECK (
        (state IN ('SIGNED', 'REVOKED')) = (signed_by IS NOT NULL AND signed_at IS NOT NULL)),
    CONSTRAINT ck_agent_certification_revoked CHECK (
        (state = 'REVOKED') = (revoked_by IS NOT NULL AND revoked_at IS NOT NULL AND revoke_reason IS NOT NULL))
);

CREATE INDEX ix_agent_certification_agent ON agent_certification (agent_id, state);
CREATE INDEX ix_agent_certification_objective ON agent_certification (objective_ref);

-- How a directed session was admitted (the gate of ADR-058):
--   CERTIFIED          the agent held a signed, unrevoked CRT for this BAIP version and EOC major
--   GATE_OFF           EDRAK_DIRECTED_REQUIRE_CERTIFICATION was false and the agent held none
--   CERTIFICATION_RUN  the session is a certification run's own (the scripted expert's)
-- Sessions opened before this migration were admitted without a gate.
ALTER TABLE directed_session ADD COLUMN admission VARCHAR(24) NOT NULL DEFAULT 'GATE_OFF';
ALTER TABLE directed_session ADD COLUMN certification_ref VARCHAR(32);
ALTER TABLE directed_session ADD COLUMN agent_version VARCHAR(64);
ALTER TABLE directed_session ADD CONSTRAINT ck_directed_session_admission
    CHECK (admission IN ('CERTIFIED', 'GATE_OFF', 'CERTIFICATION_RUN'));

-- The console's list of live sessions, and the suggestion pool's and demand
-- ledger's reads, now go by state (they loaded every directed session before);
-- V076's ix_directed_session_state serves them.

-- D-6: a consent-withdrawal flag is reviewed by a person in the console; the
-- note goes on the record beside their name.
ALTER TABLE directed_consent_flag ADD COLUMN review_note TEXT;
