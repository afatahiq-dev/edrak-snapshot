-- ADR-046 amendment 4 (the owner, 4 December 2026: "Accept amendment 4 and build it in shadow").
--
-- A pain index of its own: the newest version of each live pain, embedded into the Qdrant collection edrak_pain_v1,
-- which recall never reads. PostgreSQL stays canonical; this table only says which version of which pain is in the
-- index, under which embedding profile, and the nearest other live pain of its area found when it was indexed (for
-- the Knowledge Office's list of twins; nothing is merged).
--
-- In shadow, intake does exactly what it did before. After each intake commits, the pain index is asked what it would
-- have done, and the answer is kept here beside what was done: pain_semantic_shadow.
-- ---------------------------------------------------------------------------

CREATE TABLE pain_semantic_point (
    pain_id            UUID         PRIMARY KEY REFERENCES pain (id),
    pain_public_id     VARCHAR(32)  NOT NULL,
    version            INTEGER      NOT NULL,
    area_code          VARCHAR(64)  NOT NULL,
    profile            VARCHAR(96)  NOT NULL,
    twin_pain_public_id VARCHAR(32),
    twin_cosine        NUMERIC(5, 4),
    indexed_at         TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ck_pain_semantic_point_twin CHECK (
        (twin_pain_public_id IS NULL AND twin_cosine IS NULL)
        OR (twin_pain_public_id IS NOT NULL AND twin_cosine IS NOT NULL))
);
CREATE INDEX ix_pain_semantic_point_twin ON pain_semantic_point (area_code, twin_cosine DESC)
    WHERE twin_cosine IS NOT NULL;

CREATE TABLE pain_semantic_shadow (
    id                      UUID         PRIMARY KEY,
    heard_at                TIMESTAMPTZ  NOT NULL,
    session_ref             VARCHAR(64),
    pain_public_id          VARCHAR(32)  NOT NULL,
    pain_version            INTEGER      NOT NULL,
    area_code               VARCHAR(64)  NOT NULL,
    -- What intake did, and whether the pain was offered to Helix to weigh.
    verdict                 VARCHAR(16)  NOT NULL,
    lexical_best            NUMERIC(5, 4),
    weighed                 BOOLEAN      NOT NULL,
    -- What the pain index would have done.
    semantic_pain_public_id VARCHAR(32),
    semantic_cosine         NUMERIC(5, 4),
    would_be                VARCHAR(16)  NOT NULL,
    profile                 VARCHAR(96),
    CONSTRAINT ck_pain_semantic_shadow_verdict CHECK (verdict IN ('MATCHED', 'NOT_ON_LIST')),
    CONSTRAINT ck_pain_semantic_shadow_would_be CHECK (
        would_be IN ('MATCHED', 'RESEMBLES', 'NOT_ON_LIST', 'UNAVAILABLE'))
);
CREATE INDEX ix_pain_semantic_shadow_heard ON pain_semantic_shadow (heard_at DESC);
