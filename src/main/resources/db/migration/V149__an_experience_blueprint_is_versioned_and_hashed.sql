-- Edrak V149: the Experience Blueprint is a versioned entity with a content hash, and a build request cites the one it
-- was handed over as (Architecture's implementation audit, 2 November 2026, backlog item 4 part A).
--
-- The audit: "no versioned Experience Blueprint entity. The role is played by the build_request.package JSON snapshot
-- that BuildHandoverService.packageOf writes ... Missing: a content hash, the gate verdict on the person's path,
-- alternatives, open risks, and explicit pain→outcome links." The package stays as it is (the builder reads it); the
-- blueprint is beside it: references and short codes only, written as canonical JSON (sorted keys, stable arrays) so
-- its SHA-256 is reproducible from the content alone.
--
--   1. experience_blueprint: one per experience, BLP-.
--   2. experience_blueprint_version: one per distinct content. Issuing the same content again reuses the latest
--      version instead of writing a duplicate, so a version number means the content changed. It names the experience
--      version and the assembly version it was drawn from, and the latest constitutional-gate verdict (CGV-) on that
--      experience version when there is one, with whether it passed. Never updated.
--   3. build_request gains the blueprint it cites. Requests issued before this migration cite none (null).

CREATE SEQUENCE experience_blueprint_public_id_seq START 1;

CREATE TABLE experience_blueprint (
    id                    UUID          PRIMARY KEY,
    public_id             VARCHAR(32)   NOT NULL,
    experience_id         UUID          NOT NULL REFERENCES experience (id),
    experience_public_id  VARCHAR(32)   NOT NULL,
    created_at            TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_experience_blueprint_public_id UNIQUE (public_id),
    CONSTRAINT ux_experience_blueprint_experience UNIQUE (experience_id),
    CONSTRAINT ck_experience_blueprint_public_id CHECK (public_id ~ '^BLP-[0-9]{8}$')
);

CREATE TABLE experience_blueprint_version (
    id                    UUID          PRIMARY KEY,
    blueprint_id          UUID          NOT NULL REFERENCES experience_blueprint (id),
    version               BIGINT        NOT NULL,
    experience_version    BIGINT        NOT NULL,
    assembly_public_id    VARCHAR(32),
    assembly_version      BIGINT,
    content               JSONB         NOT NULL,
    content_sha256        CHAR(64)      NOT NULL,
    -- The latest constitutional-gate verdict on this experience version when the blueprint was issued, or null.
    gate_verdict_ref      VARCHAR(32),
    gate_passed           BOOLEAN,
    created_by            VARCHAR(160)  NOT NULL,
    created_at            TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ux_experience_blueprint_version UNIQUE (blueprint_id, version),
    CONSTRAINT ck_experience_blueprint_version_positive CHECK (version >= 1),
    CONSTRAINT ck_experience_blueprint_version_sha CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_experience_blueprint_version_content CHECK (jsonb_typeof(content) = 'object'),
    CONSTRAINT ck_experience_blueprint_version_gate CHECK ((gate_verdict_ref IS NULL) = (gate_passed IS NULL))
);
CREATE INDEX ix_experience_blueprint_version_sha ON experience_blueprint_version (content_sha256);

ALTER TABLE build_request ADD COLUMN blueprint_public_id VARCHAR(32);
ALTER TABLE build_request ADD COLUMN blueprint_version BIGINT;
ALTER TABLE build_request ADD COLUMN blueprint_sha256 CHAR(64);
ALTER TABLE build_request ADD CONSTRAINT ck_build_request_blueprint CHECK (
    (blueprint_public_id IS NULL AND blueprint_version IS NULL AND blueprint_sha256 IS NULL)
    OR (blueprint_public_id IS NOT NULL AND blueprint_version IS NOT NULL AND blueprint_sha256 IS NOT NULL));
CREATE INDEX ix_build_request_blueprint ON build_request (blueprint_public_id, blueprint_version)
    WHERE blueprint_public_id IS NOT NULL;
