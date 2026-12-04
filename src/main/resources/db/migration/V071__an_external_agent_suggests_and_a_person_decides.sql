-- Edrak V071: an external agent suggests, and a person decides (the owner's
-- decision of 13 October 2026, "External enrichment (Helix)").
--
-- EdrakQi's people abstract a domain into experiences and the pains met in
-- them. EdrakQi may now ask an external agent (Helix, a founder-studio advisor
-- reached over REST and SSE) which experiences elsewhere resemble one on the
-- record, and what people meet in them. What comes back is a PROPOSAL from an
-- outside agent, never ISC's knowledge, at confidence 0.5. A person with the
-- area's authority may adopt it; it then becomes CONFIRMED and keeps both its
-- EXTERNAL_AGENT origin and its 0.5, visibly, for ever. Raising the confidence
-- from people's evidence is not built here.
--
-- What this migration deliberately does NOT do:
--   * no pain relationship is ever written from an external agent's answer: an
--     edge needs a person's quote, and V070's ck_pain_relationship_origin is
--     left exactly as it is;
--   * no outbox event type is added: the proposals an enrichment makes already
--     emit EXPERIENCE_PROPOSED and PAIN_PROPOSED, and the request itself
--     changes no projection. The audit row (ENRICHMENT_REQUESTED) records it.

CREATE SEQUENCE enrichment_public_id_seq START 1;

-- ---------------------------------------------------------------------------
-- enrichment_request: one question put to an external agent about one
-- experience version, and how it ended. Written once, when the request is
-- over, and never changed: it is the record of what EdrakQi sent outside the
-- boundary and what came back, so it is append-only like the audit log.
-- ---------------------------------------------------------------------------
CREATE TABLE enrichment_request (
    id                   UUID         PRIMARY KEY,
    public_id            VARCHAR(32)  NOT NULL,
    experience_id        UUID         NOT NULL REFERENCES experience (id),
    experience_version   INTEGER      NOT NULL,
    -- Who was asked. Not a foreign key: Helix is not in the MCP directory, and
    -- the name is what a reader needs to see.
    endpoint_id          UUID,
    endpoint_name        TEXT         NOT NULL,
    tool                 TEXT         NOT NULL,
    -- The external agent's own conversation thread, new for every request so
    -- one person's question never carries another's context.
    external_thread_id   TEXT,
    requested_by         TEXT         NOT NULL,
    requested_at         TIMESTAMPTZ  NOT NULL,
    status               VARCHAR(16)  NOT NULL,
    failure              TEXT,
    -- The answer as written, capped at 64 KB. Untrusted text: never read by a
    -- model except fenced and neutralised.
    answer_text          TEXT,
    proposed_experiences INTEGER      NOT NULL DEFAULT 0,
    proposed_pains       INTEGER      NOT NULL DEFAULT 0,
    skipped              INTEGER      NOT NULL DEFAULT 0,
    record_version       BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_enrichment_public_id UNIQUE (public_id),
    CONSTRAINT ck_enrichment_public_id CHECK (public_id ~ '^ENR-[0-9]{8}$'),
    CONSTRAINT ck_enrichment_status CHECK (status IN ('ANSWERED', 'FAILED', 'REFUSED')),
    CONSTRAINT ck_enrichment_failure CHECK (status = 'ANSWERED' OR failure IS NOT NULL),
    CONSTRAINT ck_enrichment_answer_cap CHECK (answer_text IS NULL OR octet_length(answer_text) <= 65536),
    CONSTRAINT ck_enrichment_counts CHECK (
        proposed_experiences >= 0 AND proposed_pains >= 0 AND skipped >= 0)
);
CREATE INDEX ix_enrichment_experience ON enrichment_request (experience_id, requested_at DESC);

CREATE TRIGGER trg_enrichment_request_append_only
    BEFORE UPDATE OR DELETE ON enrichment_request
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'an enrichment request is the record of what left the boundary; ask again instead.');

COMMENT ON TABLE enrichment_request IS
    'A question put to an external agent about one experience (ENR-), and its outcome. Append-only.';

-- ---------------------------------------------------------------------------
-- experience_version: where a version came from, when it was not a person.
-- Null origin is a person, as every version before this was.
-- ---------------------------------------------------------------------------
ALTER TABLE experience_version ADD COLUMN origin     VARCHAR(32);
ALTER TABLE experience_version ADD COLUMN origin_ref TEXT;
ALTER TABLE experience_version ADD COLUMN confidence NUMERIC(5, 4);
ALTER TABLE experience_version ADD CONSTRAINT ck_experience_origin CHECK (
    origin IS NULL OR origin IN ('EXTERNAL_AGENT'));
ALTER TABLE experience_version ADD CONSTRAINT ck_experience_origin_ref CHECK (
    origin IS NULL OR origin_ref ~ '^ENR-[0-9]{8}$');
ALTER TABLE experience_version ADD CONSTRAINT ck_experience_confidence CHECK (
    confidence IS NULL OR (confidence >= 0 AND confidence <= 1));

-- ---------------------------------------------------------------------------
-- pain_version: an external agent may be where a pain was proposed from. Its
-- statement is then that agent's words, labelled as such, never a person's
-- testimony; the reference is the ENR- request that produced it.
-- ---------------------------------------------------------------------------
ALTER TABLE pain_version ADD COLUMN confidence NUMERIC(5, 4);
ALTER TABLE pain_version ADD CONSTRAINT ck_pain_confidence CHECK (
    confidence IS NULL OR (confidence >= 0 AND confidence <= 1));
ALTER TABLE pain_version DROP CONSTRAINT ck_pain_origin;
ALTER TABLE pain_version ADD CONSTRAINT ck_pain_origin CHECK (
    origin IN ('CONVERSATION', 'AGENT_CONVERSATION', 'REVIEW', 'SEED', 'EXTERNAL_AGENT'));
ALTER TABLE pain_version ADD CONSTRAINT ck_pain_external_origin_ref CHECK (
    origin <> 'EXTERNAL_AGENT' OR origin_ref ~ '^ENR-[0-9]{8}$');
