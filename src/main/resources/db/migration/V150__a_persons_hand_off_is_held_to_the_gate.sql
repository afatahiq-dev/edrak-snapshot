-- Edrak V150: a person's hand-off is held to the constitutional gate, by mode (ADR-068 amendment 1).
--
-- The implementation audit of 2 November 2026 found that a person could hand an experience to the builder while
-- EdrakQi's gate verdict on that version was FAIL (BLD-00000003, EXP-00000059 v3, CGV-00000029), and against an
-- assembly bound to another version of the experience (ASM-00000003 v2 bound to v1). The hand-off now asks the gate
-- (HandoverGuard) under edrak.handover.gate-mode: WATCH (records what it would refuse), REQUIRE_REASON (refuses unless a
-- person writes a reason, which is the override) or REFUSE. What the gate said is kept on the build request itself, so
-- the monthly report of overrides (ADR-095 §3) reads one table.
--
-- Every column is nullable: a build request issued before V150 was not asked, and says so by carrying nothing.
ALTER TABLE build_request
    ADD COLUMN gate_mode          TEXT,
    ADD COLUMN gate_outcome       TEXT,
    ADD COLUMN gate_verdict_ref   TEXT,
    ADD COLUMN gate_passed        BOOLEAN,
    ADD COLUMN gate_code          TEXT,
    ADD COLUMN gate_failed_checks TEXT[],
    ADD COLUMN gate_mandatory     BOOLEAN,
    ADD COLUMN override_reason    TEXT;

ALTER TABLE build_request ADD CONSTRAINT ck_build_request_gate_outcome CHECK (
    gate_outcome IS NULL OR gate_outcome IN ('PASSED', 'OVERRIDDEN', 'WOULD_REFUSE'));
ALTER TABLE build_request ADD CONSTRAINT ck_build_request_override_reason CHECK (
    gate_outcome IS DISTINCT FROM 'OVERRIDDEN' OR (override_reason IS NOT NULL AND btrim(override_reason) <> ''));

CREATE INDEX IF NOT EXISTS ix_build_request_gate_outcome
    ON build_request (issued_at)
    WHERE gate_outcome IN ('OVERRIDDEN', 'WOULD_REFUSE');

COMMENT ON COLUMN build_request.gate_mode IS
    'edrak.handover.gate-mode when the hand-off was asked: WATCH, REQUIRE_REASON or REFUSE; NULL before V150.';
COMMENT ON COLUMN build_request.gate_outcome IS
    'PASSED (a PASS on this version, assembly bound to it), OVERRIDDEN (a person wrote a reason past a gate that had '
    'not passed) or WOULD_REFUSE (WATCH: it went through, and REFUSE would have refused it).';
COMMENT ON COLUMN build_request.gate_verdict_ref IS 'The CGV- verdict on this version the hand-off read; NULL when none.';
COMMENT ON COLUMN build_request.gate_code IS
    'The refusal code that applied: GATE_NOT_PASSED, GATE_NOT_RUN, MANDATORY_REQUIREMENT_FAILED or '
    'ASSEMBLY_ON_ANOTHER_VERSION; NULL on a pass.';
COMMENT ON COLUMN build_request.gate_failed_checks IS 'The keys of the verdict''s failed checks, or its reasons on a HOLD.';
COMMENT ON COLUMN build_request.gate_mandatory IS 'The failure touched a mandatory requirement (ADR-095 §6.4).';
COMMENT ON COLUMN build_request.override_reason IS 'The person''s written reason for handing over past the gate.';
