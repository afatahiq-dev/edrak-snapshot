-- Edrak V155: whose testimony a business agent's session is (ADR-097; Architecture's implementation audit of
-- 2 November 2026, workstream A, backlog item 12).
--
-- The audit: "It is UNVERIFIED whether the 10 Nawaar sessions after 25 Oct (SES-00001210..1244) are real experts or
-- owner tests. None is test-flagged. 237 pains proposed from them, 0 confirmed." Every Nawaar session acts for the
-- SYSTEM principal isc-domain-discovery, a BUSINESS_AGENT may not act for a human (ARP-001 §3.2), and not one of its
-- turns names a speaker, so nothing on the record says who said any of it.
--
-- A business agent's session is attributed TEST (the ADR-082 mark), EXPERT (a person: the one a person named, the
-- one the agent named at open through a linked channel handle, the human it acts for, or the linked speaker of its
-- turns) or UNATTRIBUTED. Computed on read; these columns hold only what is not already elsewhere on the record:
--
--   * attribution_kind / attributed_person_sub / _name / attributed_by / _at / attribution_reason: a person's act
--     (POST /api/v1/sessions/{id}/attribution). TEST also sets the ADR-082 mark; EXPERT names a known person.
--   * declared_expert_sub: the person the agent named at open as its expert (sessionContext.expert_speaker, a
--     channel handle that person linked to their account, ADR-049 amendment 2). The handle itself is never stored.
--   * unattributed_recorded_at: when the session was first recorded UNATTRIBUTED (audit SESSION_UNATTRIBUTED, once
--     per session), at open or at its first proposal.
--
-- Nothing is backfilled: what production's sessions are is read from the record by the same rule, and a person
-- settles the ones that are not attributed. Numbered V155: V153 and V154 belong to parallel branches.

ALTER TABLE agent_session
    ADD COLUMN attribution_kind         VARCHAR(16),
    ADD COLUMN attributed_person_sub    VARCHAR(255),
    ADD COLUMN attributed_person_name   VARCHAR(255),
    ADD COLUMN attributed_by            VARCHAR(160),
    ADD COLUMN attributed_at            TIMESTAMPTZ,
    ADD COLUMN attribution_reason       TEXT,
    ADD COLUMN declared_expert_sub      VARCHAR(255),
    ADD COLUMN unattributed_recorded_at TIMESTAMPTZ;

ALTER TABLE agent_session
    ADD CONSTRAINT ck_agent_session_attribution CHECK (
        attribution_kind IS NULL
        OR (attribution_kind IN ('TEST', 'EXPERT')
            AND attributed_by IS NOT NULL AND attributed_at IS NOT NULL
            AND attribution_reason IS NOT NULL AND length(btrim(attribution_reason)) > 0
            AND (attribution_kind = 'TEST' OR attributed_person_sub IS NOT NULL)));

COMMENT ON COLUMN agent_session.attribution_kind IS
    'ADR-097: a person said whose testimony this business-agent session is: TEST (an integration test, ADR-082) or '
    'EXPERT (attributed_person_sub). Null: read from the record.';
COMMENT ON COLUMN agent_session.declared_expert_sub IS
    'ADR-097: the person the agent named at open through a channel handle they linked (ADR-049 am. 2); never the handle.';
COMMENT ON COLUMN agent_session.unattributed_recorded_at IS
    'ADR-097: when this session was recorded as nobody''s attributed testimony (audit SESSION_UNATTRIBUTED, once).';
