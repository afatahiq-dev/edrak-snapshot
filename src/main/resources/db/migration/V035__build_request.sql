-- The hand-off: when an experience is approved by the business and EdrakQi
-- has verified it can be assembled, a person hands it to the builder agent
-- (Labeeb) to build the app or mini-app. The request carries the blueprint
-- as it stood at that moment; it is delivered as a BUILD_REQUEST intervention
-- into the builder's open sessions and on its next relationship_open.
CREATE SEQUENCE build_request_public_id_seq START 1;

CREATE TABLE build_request (
    public_id            VARCHAR(32)  PRIMARY KEY,
    experience_public_id VARCHAR(32)  NOT NULL,
    experience_version   BIGINT       NOT NULL,
    assembly_public_id   VARCHAR(32),
    assembly_version     BIGINT,
    addressed_to         VARCHAR(160) NOT NULL,
    state                VARCHAR(24)  NOT NULL,
    package              JSONB        NOT NULL,
    issued_by            VARCHAR(255) NOT NULL,
    issued_at            TIMESTAMPTZ  NOT NULL,
    delivered_sessions   TEXT[]       NOT NULL DEFAULT '{}',
    acknowledged_by      VARCHAR(255),
    acknowledged_at      TIMESTAMPTZ,
    note                 TEXT
);
CREATE INDEX ix_build_request_experience ON build_request (experience_public_id, issued_at DESC);
CREATE INDEX ix_build_request_open ON build_request (addressed_to) WHERE state IN ('ISSUED', 'DELIVERED');
