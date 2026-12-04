-- ADR-089 (owner, 26 October 2026: "make EdrakQi guarantee delivery of the
-- full experience on ISC's capabilities"). A build request stopped at
-- ACKNOWLEDGED: nothing on the record said the app was built, where it runs,
-- or that anyone at ISC accepted it. The opportunity was marked BUILT on an
-- acknowledgement alone.
--
-- The build request's states after ACKNOWLEDGED:
--
--   BUILDING  the builder says it is building (edrak.report_build);
--   BUILT     the builder delivered it, with evidence: where it runs (a URL or
--             an app id), the version, and what was built for each step of the
--             blueprint (edrak.report_build). The owner calls this
--             "delivered"; DELIVERED was already taken on this table by
--             "the request reached a session of the builder" (V035), so the
--             delivered build is BUILT;
--   LIVE      a person at ISC with authority over the experience's areas
--             accepted it and it is in service (REST, never an agent).
--
-- WITHDRAWN stays possible before LIVE. Every value is set by
-- review/BuildDeliveryService; the CHECKs below hold whoever writes.

ALTER TABLE build_request
    ADD COLUMN building_at TIMESTAMPTZ,
    ADD COLUMN built_by    VARCHAR(255),
    ADD COLUMN built_at    TIMESTAMPTZ,
    -- {"where": "...", "version": "...", "steps": [{"step": "...", "built": "..."}], "note": "..."}
    ADD COLUMN delivery    JSONB,
    ADD COLUMN live_by     VARCHAR(255),
    ADD COLUMN live_at     TIMESTAMPTZ,
    ADD COLUMN live_note   TEXT;

ALTER TABLE build_request ADD CONSTRAINT ck_build_request_state CHECK (
    state IN ('ISSUED', 'DELIVERED', 'ACKNOWLEDGED', 'BUILDING', 'BUILT', 'LIVE', 'WITHDRAWN'));
-- A delivered build carries its evidence, and stays carrying it once live.
ALTER TABLE build_request ADD CONSTRAINT ck_build_request_built CHECK (
    state NOT IN ('BUILT', 'LIVE') OR (built_at IS NOT NULL AND delivery IS NOT NULL));
ALTER TABLE build_request ADD CONSTRAINT ck_build_request_live CHECK (
    state <> 'LIVE' OR (live_at IS NOT NULL AND live_by IS NOT NULL));

-- What a person still has to accept, and what is being built.
CREATE INDEX ix_build_request_lifecycle ON build_request (state) WHERE state IN ('BUILDING', 'BUILT', 'LIVE');

-- A run of the delivered build (edrak.record_episode with buildRef). The
-- episode is immutable (V015), so the link is a row of its own, written in
-- the episode's own transaction. One build per episode.
CREATE TABLE build_episode (
    episode_public_id VARCHAR(32)  PRIMARY KEY,
    build_request     VARCHAR(32)  NOT NULL REFERENCES build_request (public_id),
    linked_by         VARCHAR(255) NOT NULL,
    linked_at         TIMESTAMPTZ  NOT NULL
);
CREATE INDEX ix_build_episode_build ON build_episode (build_request);
