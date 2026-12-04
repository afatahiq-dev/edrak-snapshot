-- Edrak V047: the geometry of a question, kept so it can be measured.
--
-- The Architect Team's directive of 25 September, §11, asks that for every
-- utterance and every semantic memory ISC be able to produce the exact text,
-- the exact model identity, the full 1,024-D vector, its norm, the collection,
-- the metric, the top-k, and the retrieved identifiers with their exact
-- scores — and that a real conversation be preserved turn by turn rather than
-- concatenated. None of that is recoverable after the fact: a vector is not
-- stored for a query, a score is not stored at all, and the profile that
-- produced them can change underneath. So it is written down at the moment it
-- exists, or it does not exist.
--
-- Three decisions in this table are worth the reader's time.
--
-- ONE ROW PER QUERY, NEVER PER CONVERSATION. A trajectory is the ordered set
-- of rows sharing a case_id. There is nowhere in this schema to put a
-- concatenation of turns, which is deliberate: the directive forbids it, and a
-- schema that cannot express the mistake is stronger than a rule against it.
--
-- THE VECTOR IS BYTES, NOT TEXT. 1,024 IEEE-754 binary32 values, little-endian,
-- exactly as the model produced them: 4,096 bytes. Written as JSON decimals the
-- same vector costs roughly 14 KB and stops being the same vector, because the
-- decimal round trip is not the identity. "Exact" in the directive is meant
-- literally, so the bits are stored and the export encodes them without
-- reinterpretation.
--
-- NO COPY OF THE CORPUS. What was retrieved is stored as identity plus score
-- plus rank. The neighbours' own vectors already exist in Qdrant under the
-- projection compatibility id recorded here, and the neighbours' text already
-- exists in canonical memory. Duplicating either would multiply the store by
-- the top-k and would create a second, staler copy of ISC's business content.
--
-- This table holds ISC business text. It is INTERNAL, it is subject to the
-- retention register like every other record, and the only way to read it is
-- an admin endpoint behind the validate scope.

CREATE TABLE semantic_geometry_capture (
    id                          UUID PRIMARY KEY,
    captured_at                 TIMESTAMPTZ      NOT NULL,

    -- CONVERSATION (a real turn), PROBE (a controlled one-factor sentence),
    -- UNATTRIBUTED (retrieval that reached no request, e.g. a rebuild).
    run_kind                    VARCHAR(16)      NOT NULL,

    -- The conversation, session or probe run this query belongs to, and how
    -- that attribution was arrived at — a declared header, the request path,
    -- the calling agent's identity, or the correlation id as a last resort.
    -- Recorded because the four are not equally precise and an analysis that
    -- cannot tell them apart will read noise as structure.
    case_id                     VARCHAR(160)     NOT NULL,
    case_source                 VARCHAR(24)      NOT NULL,

    -- Order within the case. turn_ordinal is the caller's own turn number when
    -- the caller declared one, and otherwise the n-th captured turn of this
    -- case — monotonic, never concatenated, and enough for direction and
    -- trajectory. turn_declared says which of the two it is.
    turn_ordinal                INTEGER          NOT NULL,
    turn_declared               BOOLEAN          NOT NULL,
    query_ordinal               INTEGER          NOT NULL,
    correlation_id              VARCHAR(64),
    caller_subject              VARCHAR(256),

    -- QUERY or DOCUMENT: which side of an asymmetric model produced this
    -- vector. The two are not comparable without knowing.
    purpose                     VARCHAR(16)      NOT NULL,

    -- The text exactly as it was handed to the encoder. NULL when text
    -- recording is switched off; the digest is always present, so two runs can
    -- still be shown to have asked the same thing.
    embedded_text               TEXT,
    text_sha256                 CHAR(64)         NOT NULL,
    language_tag                VARCHAR(16),

    -- Set only for controlled probes. The factor is a free label: the directive
    -- names ten of them and ISC writes the sentences, so this schema does not
    -- enumerate what a factor may be.
    probe_set                   VARCHAR(128),
    probe_id                    VARCHAR(128),
    probe_factor                VARCHAR(64),
    probe_baseline              VARCHAR(128),

    -- The perception, read from the frozen embedding profile and never set
    -- here. ADR-043 and A1 freeze BGE-M3 and its bilingual composition; this is
    -- a transcript of what answered, not a configuration of it.
    provider                    VARCHAR(32)      NOT NULL,
    model                       VARCHAR(160)     NOT NULL,
    model_version               VARCHAR(64)      NOT NULL,
    dimension                   INTEGER          NOT NULL,
    normalized                  BOOLEAN          NOT NULL,
    distance_strategy           VARCHAR(16)      NOT NULL,
    deployment_mode             VARCHAR(24)      NOT NULL,
    query_semantics             TEXT,
    document_semantics          TEXT,
    deployment_identity         VARCHAR(96),
    semantic_profile_id         VARCHAR(160)     NOT NULL,
    projection_compatibility_id VARCHAR(96)      NOT NULL,

    vector                      BYTEA            NOT NULL,
    vector_norm                 DOUBLE PRECISION NOT NULL,

    -- The retrieval this vector was used for. NULL where a vector was produced
    -- and no search followed — an open circuit breaker, a projection write, a
    -- probe asked for its point alone. That is evidence too, and losing it
    -- would make an outage look like a corpus with nothing in it.
    collection_name             VARCHAR(128),
    metric                      VARCHAR(16),
    top_k                       INTEGER,
    object_type                 VARCHAR(32),
    lifecycle_states            VARCHAR(256),
    domains                     VARCHAR(512),
    max_classification          VARCHAR(32),
    effective_on                DATE,
    retrieved_count             INTEGER          NOT NULL DEFAULT 0,
    search_failed               BOOLEAN          NOT NULL DEFAULT FALSE,

    CONSTRAINT ck_geometry_capture_run_kind
        CHECK (run_kind IN ('CONVERSATION', 'PROBE', 'UNATTRIBUTED')),
    CONSTRAINT ck_geometry_capture_purpose
        CHECK (purpose IN ('QUERY', 'DOCUMENT')),
    -- A vector of n binary32 values is exactly 4n bytes. A row that fails this
    -- was written by something that did not understand the encoding, and a
    -- silently truncated vector is worse than no vector.
    CONSTRAINT ck_geometry_capture_vector_width
        CHECK (octet_length(vector) = dimension * 4)
);

-- The trajectory read: one case, in order. Also the ordering the export uses,
-- so a researcher's file arrives sorted without a sort.
CREATE INDEX ix_geometry_capture_trajectory
    ON semantic_geometry_capture (case_id, turn_ordinal, query_ordinal, captured_at);

CREATE INDEX ix_geometry_capture_at ON semantic_geometry_capture (captured_at);

CREATE INDEX ix_geometry_capture_probe
    ON semantic_geometry_capture (probe_set, probe_factor)
    WHERE probe_set IS NOT NULL;

-- What came back, best first. Identity and the exact score, nothing else: the
-- payload and the text belong to Qdrant and to canonical memory, and the
-- export resolves them from there at the moment it is asked, marked as such.
CREATE TABLE semantic_geometry_retrieval (
    capture_id          UUID             NOT NULL
        REFERENCES semantic_geometry_capture (id) ON DELETE CASCADE,
    rank                INTEGER          NOT NULL,
    canonical_object_id UUID             NOT NULL,
    canonical_public_id VARCHAR(64),
    object_version      BIGINT,
    -- Qdrant reports a binary32 score. Widening it to double precision is
    -- exact; rounding it to a decimal would not be, and the directive asks for
    -- the exact score.
    score               DOUBLE PRECISION NOT NULL,
    PRIMARY KEY (capture_id, rank)
);

CREATE INDEX ix_geometry_retrieval_object
    ON semantic_geometry_retrieval (canonical_object_id);
