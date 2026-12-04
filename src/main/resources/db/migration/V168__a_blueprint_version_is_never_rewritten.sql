-- Edrak V168: a blueprint version is never rewritten (ADR-103 G; audit D-7, goal §7 "immutable").
--
-- V149 made experience_blueprint_version the final manufacturing artifact: its content and the SHA-256 over that
-- content's canonical form. Immutability was by convention only: BlueprintStore only INSERTs, but a native UPDATE, a
-- psql session or a bulk script could rewrite the content and leave content_sha256 describing something else, and
-- nothing re-verifies the hash against the content. A changed blueprint is a new version (changedBecause says why),
-- never an edit of an old one.
--
-- Nothing in the code updates or deletes these rows (checked 5 Nov 2026: BlueprintStore's INSERT is the only write),
-- so the whole row is guarded, as V015/V016 guard episodes and the audit log.

CREATE TRIGGER trg_experience_blueprint_version_append_only
    BEFORE UPDATE OR DELETE ON experience_blueprint_version
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'a blueprint version is the issued artifact its SHA-256 describes (V149, V168). '
        'Issue the blueprint again: a changed record gives a new version.');
