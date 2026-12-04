-- ---------------------------------------------------------------------------
-- The evidence chain is on the record (ADR-103 amendment 2, P5).
--
-- The owner's memo of 10 November 2026 asks to see, for a real experience,
-- expressed pain → core-pain assessment → related pains → comparable broken
-- experiences → experiences that removed them → proposed experience →
-- required capabilities. The audit of that day found the chain held only in
-- Helix's answer JSON past the core assessment, and no design step citing a
-- pain. Comparable broken experiences and the cases that removed them are
-- REPAIR and ADAPTATION suggestions since V172. This adds the other two:
--
-- 1. pain_relation: a pain related to another, as Helix said when it weighed
--    it — SIMILAR (a pain like it met elsewhere, in Helix's words) and
--    MAY_BE_SYMPTOM_OF (another explanation: the core pain it may be a symptom
--    of, with the ALTERNATIVE suggestion's SUG-). related_pain_ref names a pain
--    on the record in the same area whose newest statement says the same
--    (folded); null when none does. Helix's words at 0.5, never a person's;
--    nothing here changes a pain. Backfilled from every weighing so far.
-- 2. assembly_node.removes_pains: the pains a design step says it removes
--    (EAL: removes: [PAIN-…]). Empty for every step before this.
-- ---------------------------------------------------------------------------

CREATE TABLE pain_relation (
    id                UUID          PRIMARY KEY,
    pain_ref          VARCHAR(32)   NOT NULL,
    pain_version      BIGINT        NOT NULL,
    kind              VARCHAR(32)   NOT NULL,
    related_text      TEXT          NOT NULL,
    related_pain_ref  VARCHAR(32),
    suggestion_ref    VARCHAR(32),
    source_ref        VARCHAR(32)   NOT NULL,
    created_at        TIMESTAMPTZ   NOT NULL,
    CONSTRAINT ck_pain_relation_kind CHECK (kind IN ('SIMILAR', 'MAY_BE_SYMPTOM_OF')),
    CONSTRAINT ck_pain_relation_pain CHECK (pain_ref ~ '^PAIN-[0-9]{8}$'),
    CONSTRAINT ck_pain_relation_related CHECK (related_pain_ref IS NULL OR related_pain_ref ~ '^PAIN-[0-9]{8}$'),
    CONSTRAINT ck_pain_relation_suggestion CHECK (suggestion_ref IS NULL OR suggestion_ref ~ '^SUG-[0-9]{8}$'),
    CONSTRAINT ck_pain_relation_source CHECK (source_ref ~ '^ENR-[0-9]{8}$'),
    CONSTRAINT ck_pain_relation_text CHECK (btrim(related_text) <> ''),
    CONSTRAINT ux_pain_relation UNIQUE (pain_ref, pain_version, kind, related_text, source_ref)
);

CREATE INDEX ix_pain_relation_pain ON pain_relation (pain_ref, pain_version);
CREATE INDEX ix_pain_relation_related ON pain_relation (related_pain_ref) WHERE related_pain_ref IS NOT NULL;

COMMENT ON TABLE pain_relation IS
    'A pain related to another as Helix said when it weighed it (SIMILAR, MAY_BE_SYMPTOM_OF), with the pain on the '
    'record that says the same when one does; ADR-103 amendment 2, P5 (V173). Helix''s words at 0.5.';

-- What a weighing's pains match on the record: the same area, the newest version's statement folded the same.
CREATE FUNCTION edrak_pain_saying(area TEXT, words TEXT, other_than TEXT) RETURNS TEXT
    LANGUAGE sql STABLE AS $$
    SELECT p.public_id FROM pain p
    JOIN pain_version v ON v.pain_id = p.id
     AND v.version = (SELECT max(x.version) FROM pain_version x WHERE x.pain_id = p.id)
    WHERE p.archived_at IS NULL AND p.merged_into IS NULL AND p.public_id <> other_than
      AND v.area_code = area AND edrak_fold(btrim(v.statement)) = edrak_fold(btrim(words))
    ORDER BY p.public_id LIMIT 1
$$;

-- Every weighing so far: its similar pains, and its alternatives with their SUG-. The pains on the record are folded
-- once and joined (calling edrak_pain_saying per row took minutes on production's 7,700 rows; this takes under a
-- second).
INSERT INTO pain_relation (id, pain_ref, pain_version, kind, related_text, related_pain_ref, suggestion_ref, source_ref,
                           created_at)
WITH said AS MATERIALIZED (
    SELECT DISTINCT ON (v.area_code, edrak_fold(btrim(v.statement)))
           v.area_code, edrak_fold(btrim(v.statement)) AS folded, p.public_id
    FROM pain p
    JOIN pain_version v ON v.pain_id = p.id
     AND v.version = (SELECT max(x.version) FROM pain_version x WHERE x.pain_id = p.id)
    WHERE p.archived_at IS NULL AND p.merged_into IS NULL
    ORDER BY v.area_code, edrak_fold(btrim(v.statement)), p.public_id)
SELECT gen_random_uuid(), s.object_ref, s.object_version, 'SIMILAR', btrim(sim.words), ps.public_id, NULL,
       r.public_id, s.created_at
FROM enrichment_suggestion s
JOIN enrichment_request r ON r.id = s.request_id
CROSS JOIN LATERAL jsonb_array_elements_text(
    CASE WHEN jsonb_typeof(s.weight->'similarPains') = 'array' THEN s.weight->'similarPains' ELSE '[]'::jsonb END)
    AS sim(words)
LEFT JOIN said ps ON ps.area_code = r.area_code AND ps.folded = edrak_fold(btrim(sim.words))
                 AND ps.public_id <> s.object_ref
WHERE s.object_kind = 'PAIN_WEIGHT' AND btrim(sim.words) <> '' AND r.public_id ~ '^ENR-[0-9]{8}$'
ON CONFLICT ON CONSTRAINT ux_pain_relation DO NOTHING;

INSERT INTO pain_relation (id, pain_ref, pain_version, kind, related_text, related_pain_ref, suggestion_ref, source_ref,
                           created_at)
WITH said AS MATERIALIZED (
    SELECT DISTINCT ON (v.area_code, edrak_fold(btrim(v.statement)))
           v.area_code, edrak_fold(btrim(v.statement)) AS folded, p.public_id
    FROM pain p
    JOIN pain_version v ON v.pain_id = p.id
     AND v.version = (SELECT max(x.version) FROM pain_version x WHERE x.pain_id = p.id)
    WHERE p.archived_at IS NULL AND p.merged_into IS NULL
    ORDER BY v.area_code, edrak_fold(btrim(v.statement)), p.public_id)
SELECT gen_random_uuid(), s.object_ref, s.object_version, 'MAY_BE_SYMPTOM_OF', btrim(a.alt->>'hypothesis'),
       ps.public_id, CASE WHEN a.alt->>'ref' ~ '^SUG-[0-9]{8}$' THEN a.alt->>'ref' END, r.public_id, s.created_at
FROM enrichment_suggestion s
JOIN enrichment_request r ON r.id = s.request_id
CROSS JOIN LATERAL jsonb_array_elements(
    CASE WHEN jsonb_typeof(s.weight->'alternatives') = 'array' THEN s.weight->'alternatives' ELSE '[]'::jsonb END)
    AS a(alt)
LEFT JOIN said ps ON ps.area_code = r.area_code AND ps.folded = edrak_fold(btrim(a.alt->>'hypothesis'))
                 AND ps.public_id <> s.object_ref
WHERE s.object_kind = 'PAIN_WEIGHT' AND btrim(coalesce(a.alt->>'hypothesis', '')) <> ''
  AND r.public_id ~ '^ENR-[0-9]{8}$'
ON CONFLICT ON CONSTRAINT ux_pain_relation DO NOTHING;

ALTER TABLE assembly_node ADD COLUMN removes_pains TEXT[] NOT NULL DEFAULT '{}';
COMMENT ON COLUMN assembly_node.removes_pains IS
    'The pains this step says it removes (EAL step removes: [PAIN-…]); ADR-103 amendment 2, P5 (V173).';

-- The chain reads suggestions by the pain they speak to (REPAIR, ADAPTATION, ALTERNATIVE …) and built examples by
-- the pain they were built to solve.
CREATE INDEX ix_helix_suggestion_about_pain ON helix_suggestion ((detail->>'aboutPain'))
    WHERE detail ? 'aboutPain';
CREATE INDEX ix_helix_suggestion_built_to_solve ON helix_suggestion ((detail->>'builtToSolve'))
    WHERE detail ? 'builtToSolve';
