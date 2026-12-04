-- ---------------------------------------------------------------------------
-- V177: a pain association of a symmetric kind is on the record once per pair.
--
-- SEMANTICALLY_RELATED, STRUCTURALLY_SIMILAR and POSSIBLE_SAME_CORE_PAIN say the
-- same thing whichever pain is the source. The EXP-97 pilot (production, 12 Nov
-- 2026, first round) associated both pains of a pair when both were in scope,
-- and V176's unique constraint is directional, so 29 of its 81 pairs were
-- written twice, once each way (58 of 110 rows): a reviewer would see each twice.
--
-- 1. Of each mirrored pair, the PROPOSED row is removed: the later one when both
--    are PROPOSED (nothing was decided on it, and its mirror carries the same
--    kind, method and versions), the PROPOSED one when its mirror was decided.
-- 2. A unique index on the unordered pair (with versions), kind and method keeps
--    it so. MAY_BE_SYMPTOM_OF and CAUSALLY_RELATED are directional and stay
--    under V176's directional constraint only.
-- ---------------------------------------------------------------------------

DELETE FROM pain_association a
USING pain_association b
WHERE a.state = 'PROPOSED'
  AND a.kind IN ('SEMANTICALLY_RELATED', 'STRUCTURALLY_SIMILAR', 'POSSIBLE_SAME_CORE_PAIN')
  AND b.id <> a.id
  AND b.kind = a.kind AND b.method = a.method
  AND b.source_pain_ref = a.target_pain_ref AND b.source_pain_version = a.target_pain_version
  AND b.target_pain_ref = a.source_pain_ref AND b.target_pain_version = a.source_pain_version
  AND (b.state <> 'PROPOSED' OR (b.created_at, b.id::text) < (a.created_at, a.id::text));

CREATE UNIQUE INDEX ux_pain_association_pair ON pain_association (
    LEAST(source_pain_ref || ':' || source_pain_version, target_pain_ref || ':' || target_pain_version),
    GREATEST(source_pain_ref || ':' || source_pain_version, target_pain_ref || ':' || target_pain_version),
    kind, method)
    WHERE kind IN ('SEMANTICALLY_RELATED', 'STRUCTURALLY_SIMILAR', 'POSSIBLE_SAME_CORE_PAIN');

COMMENT ON INDEX ux_pain_association_pair IS
    'A symmetric association once per unordered pair of pain versions, kind and method (V177).';
