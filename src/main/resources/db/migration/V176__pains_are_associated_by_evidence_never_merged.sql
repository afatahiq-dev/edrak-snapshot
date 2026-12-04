-- ---------------------------------------------------------------------------
-- Pains are associated by evidence, never merged.
--
-- Different people describe the same core pain in different words. Since V173
-- pain_relation keeps Helix's words about one pain (SIMILAR, MAY_BE_SYMPTOM_OF)
-- and names a pain on the record only when the words fold EXACTLY equal to its
-- statement; of 7,696 such rows on production, none names a pain.
--
-- pain_association is pain ↔ pain on the record, with the signals it stands on
-- (lexical, structural, Helix's words, and — only once the owner lifts ruling
-- M(c) — an in-memory semantic cosine) and the refs of its evidence. A new table
-- rather than widening pain_relation because the two say different things:
-- pain_relation is Helix's words about ONE pain, kept as Helix said them (0.5);
-- pain_association joins TWO pains on the record, scored by EdrakQi, with a
-- method, a basis and a state a person decides. Mixing them would make Helix's
-- words look like EdrakQi's finding, or the reverse.
--
-- Kinds: SEMANTICALLY_RELATED, STRUCTURALLY_SIMILAR, POSSIBLE_SAME_CORE_PAIN,
-- MAY_BE_SYMPTOM_OF, CAUSALLY_RELATED (never assigned by the scorer: similarity
-- and embedding distance do not establish causality). Every row is written
-- PROPOSED; nothing confirms one automatically. An association never merges a
-- pain, never changes a pain or a version, and nothing here is projected to
-- Qdrant or Neo4j (ruling M(c), ADR-046 amendment 1): Postgres is authoritative.
-- Written only when edrak.pain.association.enabled is true (default false).
-- ---------------------------------------------------------------------------

CREATE TABLE pain_association (
    id                   UUID          PRIMARY KEY,
    source_pain_ref      VARCHAR(32)   NOT NULL,
    source_pain_version  BIGINT        NOT NULL,
    target_pain_ref      VARCHAR(32)   NOT NULL,
    target_pain_version  BIGINT        NOT NULL,
    kind                 VARCHAR(32)   NOT NULL,
    score                NUMERIC(6, 4) NOT NULL,
    -- Each signal's value, and "unavailable": the signals there was nothing to compare on.
    signals              JSONB         NOT NULL DEFAULT '{}',
    -- {"refs": ["ENR-…", "SUG-…", "EXP-…", "TXP-…"]}: what the association stands on.
    evidence             JSONB         NOT NULL DEFAULT '{}',
    method               VARCHAR(48)   NOT NULL,
    basis                VARCHAR(32)   NOT NULL,
    state                VARCHAR(16)   NOT NULL DEFAULT 'PROPOSED',
    created_at           TIMESTAMPTZ   NOT NULL,
    decided_by           VARCHAR(160),
    decided_at           TIMESTAMPTZ,
    decision_reason      TEXT,
    CONSTRAINT ck_pain_association_kind CHECK (kind IN ('SEMANTICALLY_RELATED', 'STRUCTURALLY_SIMILAR',
        'POSSIBLE_SAME_CORE_PAIN', 'MAY_BE_SYMPTOM_OF', 'CAUSALLY_RELATED')),
    CONSTRAINT ck_pain_association_state CHECK (state IN ('PROPOSED', 'CONFIRMED', 'REJECTED')),
    CONSTRAINT ck_pain_association_source CHECK (source_pain_ref ~ '^PAIN-[0-9]{8}$'),
    CONSTRAINT ck_pain_association_target CHECK (target_pain_ref ~ '^PAIN-[0-9]{8}$'),
    CONSTRAINT ck_pain_association_not_itself CHECK (source_pain_ref <> target_pain_ref),
    CONSTRAINT ck_pain_association_score CHECK (score >= 0 AND score <= 1),
    CONSTRAINT ck_pain_association_basis CHECK (basis IN ('EDRAKQI_SIGNALS', 'HELIX_SAID', 'PERSON')),
    CONSTRAINT ck_pain_association_decided CHECK (
        (state = 'PROPOSED' AND decided_by IS NULL AND decided_at IS NULL)
        OR (state <> 'PROPOSED' AND decided_by IS NOT NULL AND decided_at IS NOT NULL)),
    CONSTRAINT ux_pain_association UNIQUE (source_pain_ref, source_pain_version, target_pain_ref,
        target_pain_version, kind, method)
);

CREATE INDEX ix_pain_association_source ON pain_association (source_pain_ref, source_pain_version);
CREATE INDEX ix_pain_association_target ON pain_association (target_pain_ref);

COMMENT ON TABLE pain_association IS
    'Pain to pain on the record, proposed on evidence (signals, evidence refs, method, basis); V176. Postgres is '
    'authoritative and nothing is projected (ruling M(c)). An association never merges a pain and never changes a '
    'pain or a version; POSSIBLE_SAME_CORE_PAIN is a question for a person. Written PROPOSED; nothing auto-confirms. '
    'CAUSALLY_RELATED is never assigned from similarity or embedding distance.';
