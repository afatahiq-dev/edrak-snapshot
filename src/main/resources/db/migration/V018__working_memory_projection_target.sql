-- ADR-033: working memory is a lifecycle plane of the semantic index.
-- The latest proposed version of each experience is projected into the same
-- collection as institutional memory, under its own lifecycle, and tracked
-- under its own projection target so the institutional counts keep their
-- meaning and a missing working point is still visible to the consistency
-- check.
ALTER TABLE projection_state DROP CONSTRAINT ck_projection_target;
ALTER TABLE projection_state
    ADD CONSTRAINT ck_projection_target
        CHECK (projection_target IN ('QDRANT', 'QDRANT_WORKING', 'NEO4J'));
