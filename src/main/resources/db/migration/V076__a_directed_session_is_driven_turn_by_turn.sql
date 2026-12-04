-- BAIP-001 PR-B (B3, B5, B6; ADR-055): the directed session.
--
-- A directed session IS a relationship session (agent_session), of class
-- BUSINESS_AGENT, held under the profile BAIP-001. This table is the profile:
-- one row per directed session, beside the relationship row it profiles. The
-- transcript stays in agent_session_turn and everything EdrakQi says stays in
-- agent_session_event, so turns, delivery, replay, seal and the console drawer
-- apply unchanged.
--
-- What only the profile holds:
--   * the objective version the session runs under, and the Operating
--     Constitution the agent acknowledged, by ref and sha256 (EOC-001 art. 15);
--   * the directed lifecycle of BAIP-001 §10.2, which is finer than the
--     relationship's (BRIEFED, PAUSED, AWAITING_SEAL, WITHDRAWN ...);
--   * consent, asked at OPEN and withdrawable at any time (§12.4);
--   * the agenda cursor of the deterministic directives (EOC-001 art. 6);
--   * the guard's counters (§8.2, EOC-001 art. 14);
--   * the decomposition map: working memory (ADR-033), never canonical truth.
--     Components exist only here (decision D-2). At close the map is frozen
--     and its sha256 kept; at seal it is sealed inside the transcript.
CREATE TABLE directed_session (
    id                     UUID          PRIMARY KEY,
    session_id             UUID          NOT NULL REFERENCES agent_session (id),
    session_public_id      VARCHAR(32)   NOT NULL,
    profile                VARCHAR(16)   NOT NULL DEFAULT 'BAIP-001',
    agent_id               VARCHAR(160)  NOT NULL,
    objective_ref          VARCHAR(32)   NOT NULL,
    objective_version      INTEGER       NOT NULL,
    eoc_ref                VARCHAR(32)   NOT NULL,
    eoc_sha256             VARCHAR(64)   NOT NULL,
    expert_function        VARCHAR(64)   NOT NULL,
    expert_language        VARCHAR(35)   NOT NULL,
    channel                VARCHAR(16)   NOT NULL,
    state                  VARCHAR(16)   NOT NULL,
    consent                VARCHAR(16)   NOT NULL DEFAULT 'PENDING',
    consent_turn_ref       VARCHAR(160),
    consent_at             TIMESTAMPTZ,
    agenda                 JSONB         NOT NULL DEFAULT '{}'::jsonb,
    guard_state            JSONB         NOT NULL DEFAULT '{}'::jsonb,
    adherence_breaches     INTEGER       NOT NULL DEFAULT 0,
    expert_turns           INTEGER       NOT NULL DEFAULT 0,
    directives_issued      INTEGER       NOT NULL DEFAULT 0,
    outstanding_directive  JSONB,
    decomposition_map      JSONB         NOT NULL DEFAULT '{}'::jsonb,
    map_version            BIGINT        NOT NULL DEFAULT 0,
    map_sha256             VARCHAR(64),
    opened_at              TIMESTAMPTZ   NOT NULL,
    activated_at           TIMESTAMPTZ,
    last_line_at           TIMESTAMPTZ,
    paused_at              TIMESTAMPTZ,
    closing_at             TIMESTAMPTZ,
    closed_at              TIMESTAMPTZ,
    sealed_at              TIMESTAMPTZ,
    sealed_source          VARCHAR(32),
    withdrawn_at           TIMESTAMPTZ,
    end_reason             TEXT,
    CONSTRAINT ux_directed_session_session UNIQUE (session_id),
    CONSTRAINT ux_directed_session_public_id UNIQUE (session_public_id),
    CONSTRAINT ck_directed_session_profile CHECK (profile = 'BAIP-001'),
    CONSTRAINT ck_directed_session_channel CHECK (channel IN ('SSE', 'MCP')),
    CONSTRAINT ck_directed_session_state CHECK (state IN ('OPENING', 'BRIEFED', 'ACTIVE', 'PAUSED', 'CLOSING',
        'AWAITING_SEAL', 'SEALED', 'WITHDRAWN', 'CLOSED')),
    CONSTRAINT ck_directed_session_consent CHECK (consent IN ('PENDING', 'GIVEN', 'REFUSED', 'WITHDRAWN')),
    CONSTRAINT ck_directed_session_consent_on_record CHECK (consent = 'PENDING' OR consent_at IS NOT NULL),
    CONSTRAINT ck_directed_session_withdrawn CHECK (state <> 'WITHDRAWN' OR withdrawn_at IS NOT NULL),
    CONSTRAINT ck_directed_session_sealed CHECK (state <> 'SEALED' OR (sealed_at IS NOT NULL AND map_sha256 IS NOT NULL))
);

CREATE INDEX ix_directed_session_objective ON directed_session (objective_ref, opened_at DESC);
CREATE INDEX ix_directed_session_agent ON directed_session (agent_id, opened_at DESC);
CREATE INDEX ix_directed_session_state ON directed_session (state);

-- A turn the expert spoke that is kept but never used (BAIP-001 §14, §10.3,
-- EOC-001 art. 10 and 11): above the objective's classification ceiling, or
-- spoken by a second expert in a one-expert session. Kept here and not in the
-- transcript, so no seal can make it a statement and no quote can bind to it.
CREATE TABLE directed_withheld_turn (
    id                   UUID          PRIMARY KEY,
    directed_session_id  UUID          NOT NULL REFERENCES directed_session (id),
    turn_ref             VARCHAR(160)  NOT NULL,
    reason               VARCHAR(32)   NOT NULL,
    speaker_function     VARCHAR(64),
    text                 TEXT          NOT NULL,
    spoken_at            TIMESTAMPTZ   NOT NULL,
    recorded_at          TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_directed_withheld_turn UNIQUE (directed_session_id, turn_ref),
    CONSTRAINT ck_directed_withheld_reason CHECK (reason IN ('ABOVE_CEILING', 'MULTIPLE_SPEAKERS'))
);

-- What consent withdrawal did to objects that quote the session (§12.4,
-- decision D-6). A lifecycle note, never a deletion: WITHDRAWN_CONSENT for a
-- proposal whose quotes only this session could have bound, REVIEW for an
-- object whose quotes a seal already bound (a person may have confirmed it;
-- it stays as it is and a validator reviews it).
CREATE TABLE directed_consent_flag (
    id                   UUID          PRIMARY KEY,
    directed_session_id  UUID          NOT NULL REFERENCES directed_session (id),
    object_type          VARCHAR(32)   NOT NULL,
    object_public_id     VARCHAR(32)   NOT NULL,
    object_version       BIGINT,
    disposition          VARCHAR(24)   NOT NULL,
    reason               TEXT          NOT NULL,
    flagged_at           TIMESTAMPTZ   NOT NULL,
    reviewed_by          VARCHAR(160),
    reviewed_at          TIMESTAMPTZ,
    CONSTRAINT ck_directed_consent_flag_disposition CHECK (disposition IN ('WITHDRAWN_CONSENT', 'REVIEW'))
);

CREATE UNIQUE INDEX ux_directed_consent_flag_object
    ON directed_consent_flag (directed_session_id, object_type, object_public_id, coalesce(object_version, -1));

-- EOC-001 art. 14 (4): five adherence breaches in one session suspend the
-- agent's right to drive directed sessions until a person reviews them. One
-- open suspension per agent; a person restores it with a reason.
CREATE TABLE agent_drive_suspension (
    id                 UUID          PRIMARY KEY,
    agent_id           VARCHAR(160)  NOT NULL,
    session_public_id  VARCHAR(32)   NOT NULL,
    breaches           INTEGER       NOT NULL,
    reason             TEXT          NOT NULL,
    suspended_at       TIMESTAMPTZ   NOT NULL,
    restored_by        VARCHAR(160),
    restored_at        TIMESTAMPTZ,
    restore_reason     TEXT,
    CONSTRAINT ck_agent_drive_suspension_restored CHECK (
        (restored_at IS NULL AND restored_by IS NULL) OR (restored_at IS NOT NULL AND restored_by IS NOT NULL
            AND restore_reason IS NOT NULL))
);

CREATE UNIQUE INDEX ux_agent_drive_suspension_open ON agent_drive_suspension (agent_id) WHERE restored_at IS NULL;
