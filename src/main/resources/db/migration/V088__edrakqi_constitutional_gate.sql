-- ADR-068 (owner, 16 October 2026): "EdrakQi should confirm the fulfilment of
-- the constitution and the vision of the higher management, and it is the most
-- critical element."
--
-- EdrakQi's constitutional gate: one row per verdict it reached on one version
-- of an experience. Deterministic rules decide (readiness, a clean critic,
-- confirmed principles, the confirmed vision addressed by confirmed evidence);
-- the model may raise concerns that hold the gate and never passes what the
-- rules refuse.
--
--   PASS  every deterministic check passed and no blocking concern was raised
--   HOLD  every deterministic check passed, and either the model raised a
--         BLOCKING concern or its advice could not be had while required
--   FAIL  a deterministic check failed (the model is not asked)
--
-- A verdict whose inputs and outcome are unchanged is reaffirmed in place
-- (reaffirmed_at) rather than written again, so an hourly sweep does not bury
-- the record in identical rows. acted records what EdrakQi did after a PASS:
-- the opportunity it qualified and the build request it issued, or, in
-- dry-run, what it would have done.

CREATE SEQUENCE constitutional_gate_verdict_public_id_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE constitutional_gate_verdict (
    id                     UUID          PRIMARY KEY,
    public_id              VARCHAR(32)   NOT NULL,
    experience_version_id  UUID          NOT NULL REFERENCES experience_version (id),
    experience_public_id   VARCHAR(32)   NOT NULL,
    experience_version     BIGINT        NOT NULL,
    verdict                VARCHAR(8)    NOT NULL,
    reasons                TEXT[]        NOT NULL DEFAULT '{}',
    checks                 JSONB         NOT NULL DEFAULT '[]'::jsonb,
    concerns               JSONB         NOT NULL DEFAULT '[]'::jsonb,
    vision_addressed       JSONB         NOT NULL DEFAULT '[]'::jsonb,
    advice_status          VARCHAR(16)   NOT NULL,
    advice_model           VARCHAR(160),
    advised_at             TIMESTAMPTZ,
    inputs_hash            VARCHAR(64)   NOT NULL,
    evaluated_at           TIMESTAMPTZ   NOT NULL,
    reaffirmed_at          TIMESTAMPTZ   NOT NULL,
    because                TEXT,
    acted                  JSONB         NOT NULL DEFAULT '{}'::jsonb,
    CONSTRAINT ux_constitutional_gate_verdict_public_id UNIQUE (public_id),
    CONSTRAINT ck_constitutional_gate_verdict_public_id CHECK (public_id ~ '^CGV-[0-9]{8}$'),
    CONSTRAINT ck_constitutional_gate_verdict CHECK (verdict IN ('PASS', 'HOLD', 'FAIL')),
    CONSTRAINT ck_constitutional_gate_advice CHECK (advice_status IN ('AVAILABLE', 'UNAVAILABLE', 'NOT_ASKED', 'REUSED'))
);

CREATE INDEX ix_constitutional_gate_verdict_experience
    ON constitutional_gate_verdict (experience_public_id, evaluated_at DESC);

COMMENT ON TABLE constitutional_gate_verdict IS
    'ADR-068: EdrakQi''s constitutional gate, one verdict per evaluation of an experience version whose inputs or outcome changed.';
