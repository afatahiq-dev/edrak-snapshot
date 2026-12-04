-- Edrak V161: EdrakQi calls the builder (ADR-101, PROPOSED; owner's decision of 3 Nov 2026).
--
-- "I don't want Labeeb to keep polling EdrakQi for possible experiences to build. My technique is always event
-- driven: when EdrakQi completes an experience it triggers Labeeb; Labeeb exposes a callback endpoint." The owner
-- chose notice + fetch: the callback carries the event only, and Labeeb reads the package with edrak.build_request.
--
--   * builder_callback: one row per event for the builder, written in the same transaction as the build request
--     change it announces (a hand-off that rolls back leaves no row). event_id is the idempotency key the builder
--     dedupes on. The payload is the notice as sent: ids, versions and states, never the package. A worker POSTs
--     what is PENDING and due; 2xx is DELIVERED; otherwise it backs off exponentially and is PARKED after the
--     configured attempts, until an administrator retries it. A sender claims one row at a time (claimed_by + a
--     lease on next_attempt_at) and records its outcome only while it still holds the claim. Nothing here is a secret: the signature is computed
--     at send time and never stored; last_error is truncated and never carries the URL or the secret.
--   * build_request.callback_delivered_at / callback_event_id: when the BUILD_REQUESTED notice reached the builder's
--     endpoint. Kept apart from delivered_sessions, which lists MCP session ids (the 1.1 push, and the sessions a
--     withdrawal is told in): a callback is not a session, and putting a pseudo-id there would be read as one.

CREATE TABLE builder_callback (
    event_id        UUID         PRIMARY KEY,
    event_type      VARCHAR(40)  NOT NULL,
    build_ref       VARCHAR(32)  NOT NULL,
    payload         JSONB        NOT NULL,
    state           VARCHAR(16)  NOT NULL,
    attempts        INT          NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL,
    last_status     INT,
    last_error      VARCHAR(500),
    last_attempt_at TIMESTAMPTZ,
    claimed_by      UUID,
    created_at      TIMESTAMPTZ  NOT NULL,
    delivered_at    TIMESTAMPTZ,
    CONSTRAINT ck_builder_callback_state CHECK (state IN ('PENDING', 'DELIVERED', 'PARKED'))
);

CREATE INDEX ix_builder_callback_due ON builder_callback (next_attempt_at) WHERE state = 'PENDING';
CREATE INDEX ix_builder_callback_build ON builder_callback (build_ref, created_at);

ALTER TABLE build_request
    ADD COLUMN callback_delivered_at TIMESTAMPTZ,
    ADD COLUMN callback_event_id     UUID;
