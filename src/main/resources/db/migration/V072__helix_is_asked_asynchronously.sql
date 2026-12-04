-- Edrak V072: Helix is asked asynchronously (the owner's direction of
-- 14 October 2026, ADR-053 amendment 1).
--
-- "Helix should be referenced as async to enrich the knowledge and the
-- manufacturing of the experience; use akka actors to do so, and don't ever add
-- any latency to EdrakQi's response to Labeeb or others."
--
-- A request is now recorded the moment it is asked (PENDING), run later by an
-- actor (RUNNING), and ends ANSWERED, FAILED or REFUSED. Three kinds are asked:
-- SIMILAR_EXPERIENCES (as V071, now around the world), KNOWLEDGE (related
-- practices, rules, definitions and regulations, proposed as knowledge items)
-- and MANUFACTURE (a person's rough idea drafted into one experience). A
-- request is started by a PERSON or, after an experience is proposed or
-- confirmed, AUTOMATICALLY.
--
-- Progress lives on the request row itself. The append-only trigger of V071 is
-- replaced by a narrower guard rather than putting progress in a child table:
-- the row may move forward only (PENDING -> RUNNING -> ANSWERED | FAILED, or
-- PENDING -> FAILED when it never ran), only its outcome columns may change,
-- a finished row never changes again, and nothing is ever deleted. What was
-- asked, about what, by whom and when stays exactly as it was written.

-- ---------------------------------------------------------------------------
-- The old guard goes first: the backfill below is an update.
-- ---------------------------------------------------------------------------
DROP TRIGGER trg_enrichment_request_append_only ON enrichment_request;

ALTER TABLE enrichment_request ADD COLUMN kind               VARCHAR(32) NOT NULL DEFAULT 'SIMILAR_EXPERIENCES';
ALTER TABLE enrichment_request ADD COLUMN trigger            VARCHAR(16) NOT NULL DEFAULT 'PERSON';
ALTER TABLE enrichment_request ADD COLUMN started_at         TIMESTAMPTZ;
ALTER TABLE enrichment_request ADD COLUMN finished_at        TIMESTAMPTZ;
-- MANUFACTURE: the person's rough idea {name, intent?, areaCode, notes?}.
-- Their words, and so sent fenced as quoted data like any experience.
ALTER TABLE enrichment_request ADD COLUMN input              JSONB;
-- MANUFACTURE has no experience yet; the area it is drafted for stands in.
ALTER TABLE enrichment_request ADD COLUMN area_code          VARCHAR(64);
-- Who the proposals are made as, when the actor runs the request later:
-- {subject, actorType, agentId, function, clearance}. Never a credential.
ALTER TABLE enrichment_request ADD COLUMN requester          JSONB;
-- An automatic request interrupted by a restart is asked again once; the
-- second request names the first.
ALTER TABLE enrichment_request ADD COLUMN retry_of           UUID REFERENCES enrichment_request (id);
ALTER TABLE enrichment_request ADD COLUMN proposed_knowledge INTEGER     NOT NULL DEFAULT 0;

-- Every V071 row was written when it was over.
UPDATE enrichment_request SET finished_at = requested_at WHERE finished_at IS NULL;

ALTER TABLE enrichment_request ALTER COLUMN experience_id      DROP NOT NULL;
ALTER TABLE enrichment_request ALTER COLUMN experience_version DROP NOT NULL;

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_status;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_status CHECK (
    status IN ('PENDING', 'RUNNING', 'ANSWERED', 'FAILED', 'REFUSED'));
ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_failure;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_failure CHECK (
    status IN ('PENDING', 'RUNNING', 'ANSWERED') OR failure IS NOT NULL);
ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_counts;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_counts CHECK (
    proposed_experiences >= 0 AND proposed_pains >= 0 AND proposed_knowledge >= 0 AND skipped >= 0);
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_kind CHECK (
    kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'MANUFACTURE'));
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_trigger CHECK (
    trigger IN ('PERSON', 'AUTOMATIC'));
-- An experience and its version together, or neither.
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_experience_version CHECK (
    (experience_id IS NULL) = (experience_version IS NULL));
-- What a request is about: an experience, or, for a draft, an area and the idea.
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_subject CHECK (
    (kind <> 'MANUFACTURE' AND experience_id IS NOT NULL)
    OR (kind = 'MANUFACTURE' AND area_code IS NOT NULL AND input IS NOT NULL));
-- Drafting an experience is a person's act, never automatic.
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_manufacture_person CHECK (
    kind <> 'MANUFACTURE' OR trigger = 'PERSON');
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_timing CHECK (
    (status <> 'RUNNING' OR started_at IS NOT NULL)
    AND (status IN ('PENDING', 'RUNNING') OR finished_at IS NOT NULL)
    AND (status <> 'PENDING' OR finished_at IS NULL));

-- At most one automatic request per experience version and kind, ever; the
-- one asked again after a restart is the only exception, and only once.
CREATE UNIQUE INDEX ux_enrichment_automatic_once ON enrichment_request (experience_id, experience_version, kind)
    WHERE trigger = 'AUTOMATIC' AND retry_of IS NULL;
CREATE UNIQUE INDEX ux_enrichment_retried_once ON enrichment_request (retry_of) WHERE retry_of IS NOT NULL;
CREATE INDEX ix_enrichment_recent ON enrichment_request (requested_at DESC);
CREATE INDEX ix_enrichment_open ON enrichment_request (status) WHERE status IN ('PENDING', 'RUNNING');

-- ---------------------------------------------------------------------------
-- The guard: forward only, outcome columns only, finished is final, no delete.
-- ---------------------------------------------------------------------------
CREATE FUNCTION edrak_enrichment_request_progress() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'An enrichment request is the record of what left the boundary; it is never deleted.'
            USING ERRCODE = 'restrict_violation';
    END IF;
    IF OLD.status IN ('ANSWERED', 'FAILED', 'REFUSED') THEN
        RAISE EXCEPTION 'Enrichment request % is finished (%); ask again instead.', OLD.public_id, OLD.status
            USING ERRCODE = 'restrict_violation';
    END IF;
    IF NOT ((OLD.status = NEW.status)
            OR (OLD.status = 'PENDING' AND NEW.status IN ('RUNNING', 'FAILED'))
            OR (OLD.status = 'RUNNING' AND NEW.status IN ('ANSWERED', 'FAILED'))) THEN
        RAISE EXCEPTION 'Enrichment request % cannot move from % to %.', OLD.public_id, OLD.status, NEW.status
            USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.id IS DISTINCT FROM OLD.id
       OR NEW.public_id IS DISTINCT FROM OLD.public_id
       OR NEW.kind IS DISTINCT FROM OLD.kind
       OR NEW.trigger IS DISTINCT FROM OLD.trigger
       OR NEW.experience_id IS DISTINCT FROM OLD.experience_id
       OR NEW.experience_version IS DISTINCT FROM OLD.experience_version
       OR NEW.area_code IS DISTINCT FROM OLD.area_code
       OR NEW.input IS DISTINCT FROM OLD.input
       OR NEW.requester IS DISTINCT FROM OLD.requester
       OR NEW.endpoint_id IS DISTINCT FROM OLD.endpoint_id
       OR NEW.endpoint_name IS DISTINCT FROM OLD.endpoint_name
       OR NEW.tool IS DISTINCT FROM OLD.tool
       OR NEW.requested_by IS DISTINCT FROM OLD.requested_by
       OR NEW.requested_at IS DISTINCT FROM OLD.requested_at
       OR NEW.retry_of IS DISTINCT FROM OLD.retry_of
       OR (OLD.started_at IS NOT NULL AND NEW.started_at IS DISTINCT FROM OLD.started_at) THEN
        RAISE EXCEPTION 'Enrichment request %: only its progress and outcome may change, never what was asked.',
            OLD.public_id
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_enrichment_request_progress
    BEFORE UPDATE OR DELETE ON enrichment_request
    FOR EACH ROW EXECUTE FUNCTION edrak_enrichment_request_progress();

COMMENT ON TABLE enrichment_request IS
    'A question put to an external agent (ENR-) and its outcome. Moves forward only; finished rows never change.';

-- ---------------------------------------------------------------------------
-- enrichment_suggestion: what one request proposed, exactly which object and
-- version, and where in the world the advisor says it exists. Append-only.
-- ---------------------------------------------------------------------------
CREATE TABLE enrichment_suggestion (
    id             UUID         PRIMARY KEY,
    request_id     UUID         NOT NULL REFERENCES enrichment_request (id),
    object_kind    VARCHAR(16)  NOT NULL,
    object_ref     VARCHAR(32)  NOT NULL,
    object_version BIGINT       NOT NULL,
    -- [{"organisation": "...", "country": "..."}]: the advisor's words, as data.
    seen_in        JSONB        NOT NULL DEFAULT '[]'::jsonb,
    position       INTEGER      NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ck_enrichment_suggestion_kind CHECK (object_kind IN ('EXPERIENCE', 'PAIN', 'KNOWLEDGE')),
    CONSTRAINT ck_enrichment_suggestion_ref CHECK (
        (object_kind = 'EXPERIENCE' AND object_ref ~ '^EXP-[0-9]{8}$')
        OR (object_kind = 'PAIN' AND object_ref ~ '^PAIN-[0-9]{8}$')
        OR (object_kind = 'KNOWLEDGE' AND object_ref ~ '^KN-[0-9]{8}$')),
    CONSTRAINT ck_enrichment_suggestion_seen_in CHECK (jsonb_typeof(seen_in) = 'array'),
    CONSTRAINT ux_enrichment_suggestion_position UNIQUE (request_id, object_kind, position)
);
CREATE INDEX ix_enrichment_suggestion_request ON enrichment_suggestion (request_id);

CREATE TRIGGER trg_enrichment_suggestion_append_only
    BEFORE UPDATE OR DELETE ON enrichment_suggestion
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'what an enrichment request proposed is its record; it is never edited.');

-- ---------------------------------------------------------------------------
-- knowledge_version: where a version came from, when it was not a person, as
-- V071 did for experience_version. An external suggestion is held at 0.5.
-- ---------------------------------------------------------------------------
ALTER TABLE knowledge_version ADD COLUMN origin     VARCHAR(32);
ALTER TABLE knowledge_version ADD COLUMN origin_ref TEXT;
ALTER TABLE knowledge_version ADD CONSTRAINT ck_knowledge_origin CHECK (
    origin IS NULL OR origin IN ('EXTERNAL_AGENT'));
ALTER TABLE knowledge_version ADD CONSTRAINT ck_knowledge_origin_ref CHECK (
    origin IS NULL OR origin_ref ~ '^ENR-[0-9]{8}$');
ALTER TABLE knowledge_version ADD CONSTRAINT ck_knowledge_external_confidence CHECK (
    origin IS NULL OR confidence = 0.5);
