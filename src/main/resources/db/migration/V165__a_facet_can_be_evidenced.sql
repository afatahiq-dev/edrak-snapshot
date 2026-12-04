-- Edrak V165: evidence is weighed honestly (ADR-103 part E; audit of 5 November 2026, A-3, A-4, A-6, A-12).
--
-- 1. A facet can be evidenced (A-3c). V163 said a facet is only ever MISSING: (stance = 'MISSING') = (item_kind =
--    'FACET'). Nobody could say a facet holds or does not, so the MISSING_EVIDENCE question could never be answered.
--    From here a PERSON may record SUPPORTING, CONTRADICTING or INCONCLUSIVE on a facet (the facet is evidenced or
--    refuted); MISSING is still only a facet's, and a RULE (or a model) still speaks to a facet only as MISSING.
--
-- 2. A stance is never deleted (A-6). V163's person stance was replaced by DELETE + INSERT, so a HYP- snapshot could
--    name an EVS- that no longer resolved. A re-recorded stance now supersedes the old row (superseded_by names the
--    new EVS-, superseded_at when); the old row stays readable by its ref. The unique indexes hold one CURRENT row per
--    pair, so history is kept beside it.
--
-- 3. A recall failure is not frozen into the record (A-12). When recall throws, the assessment is recorded with
--    recall_failed = true, and the sweep (StanceJudging) re-runs the check until it succeeds or recall_retries
--    reaches its bound.
--
-- 4. Similarity is not refutation (A-4). A recalled record inside an open recorded contradiction with some OTHER
--    record is no longer CONTRADICTING toward the pain: it is INCONCLUSIVE with provenance.disputedGround and the
--    REL-s. RULE CONTRADICTING stays only where the recorded contradiction involves the pain's own ground (the pain,
--    its experience, the records its revisions and reaffirmations cite). The rows already written are superseded
--    here, by the part of that test SQL can read (the pain, its experience, pain_version_cause.caused_by,
--    pain_reaffirmation.evidence_refs/caused_by); the application also counts the records the experience's readiness
--    cites, so this backfill errs toward INCONCLUSIVE, never toward CONTRADICTING.

-- ── 1. a facet can be evidenced ──
ALTER TABLE evidence_stance DROP CONSTRAINT ck_evidence_stance_missing;
ALTER TABLE evidence_stance ADD CONSTRAINT ck_evidence_stance_missing CHECK (
    (stance <> 'MISSING' OR item_kind = 'FACET')
    AND (item_kind <> 'FACET' OR stance = 'MISSING' OR basis = 'PERSON'));

-- ── 2. supersede, never delete ──
ALTER TABLE evidence_stance
    ADD COLUMN superseded_by VARCHAR(32),
    ADD COLUMN superseded_at TIMESTAMPTZ;
ALTER TABLE evidence_stance ADD CONSTRAINT ck_evidence_stance_superseded CHECK (
    (superseded_by IS NULL) = (superseded_at IS NULL)
    AND (superseded_by IS NULL OR superseded_by ~ '^EVS-[0-9]{8}$'));

DROP INDEX ux_evidence_stance_judged;
DROP INDEX ux_evidence_stance_person;
CREATE UNIQUE INDEX ux_evidence_stance_judged ON evidence_stance (assessment_id, item_kind, item_ref, toward_ref, basis)
    WHERE basis IN ('RULE', 'MODEL') AND superseded_by IS NULL;
CREATE UNIQUE INDEX ux_evidence_stance_person ON evidence_stance (assessment_id, item_kind, item_ref, toward_ref,
    recorded_by) WHERE basis = 'PERSON' AND superseded_by IS NULL;
CREATE INDEX ix_evidence_stance_superseded_by ON evidence_stance (superseded_by) WHERE superseded_by IS NOT NULL;

COMMENT ON COLUMN evidence_stance.superseded_by IS
    'ADR-103 E (A-6): the EVS- that replaced this stance. A superseded stance counts nowhere and is never deleted, '
    'so an older HYP- snapshot that names it still resolves.';

-- ── 3. a recall failure is retried ──
ALTER TABLE challenge_assessment
    ADD COLUMN recall_failed  BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN recall_retries INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN reassessed_at  TIMESTAMPTZ;
ALTER TABLE challenge_assessment ADD CONSTRAINT ck_challenge_assessment_recall_retries CHECK (recall_retries >= 0);
CREATE INDEX ix_challenge_assessment_recall_failed ON challenge_assessment (created_at) WHERE recall_failed;

COMMENT ON COLUMN challenge_assessment.recall_failed IS
    'ADR-103 E (A-12): recall did not run when the check was made; the sweep re-assesses it. Not a finding of nothing.';

-- ── 4. disputed ground elsewhere is INCONCLUSIVE, not CONTRADICTING ──
CREATE TEMP TABLE v165_disputed ON COMMIT DROP AS
SELECT s.id AS old_id,
       'EVS-' || lpad(nextval('evidence_stance_public_id_seq')::text, 8, '0') AS new_ref
  FROM evidence_stance s
  JOIN challenge_assessment a ON a.id = s.assessment_id
 WHERE s.basis = 'RULE' AND s.stance = 'CONTRADICTING' AND s.superseded_by IS NULL
   AND NOT EXISTS (
       SELECT 1 FROM (
           SELECT a.pain_ref AS ref
           UNION ALL SELECT a.experience_ref
           UNION ALL SELECT jsonb_array_elements_text(c.caused_by)
             FROM pain_version_cause c WHERE c.pain_public_id = a.pain_ref
           UNION ALL SELECT jsonb_array_elements_text(r.evidence_refs)
             FROM pain_reaffirmation r WHERE r.pain_public_id = a.pain_ref
           UNION ALL SELECT jsonb_array_elements_text(r.caused_by)
             FROM pain_reaffirmation r WHERE r.pain_public_id = a.pain_ref) own
        WHERE own.ref IS NOT NULL
          AND (own.ref = s.item_ref
               OR (jsonb_typeof(s.provenance -> 'others') = 'array'
                   AND s.provenance -> 'others' ? own.ref)));

UPDATE evidence_stance s SET superseded_by = d.new_ref, superseded_at = now()
  FROM v165_disputed d WHERE s.id = d.old_id;

INSERT INTO evidence_stance (id, public_id, assessment_id, assessment_ref, area_code, pain_ref, pain_version,
    suggestion_ref, toward_ref, toward_kind, item_kind, item_ref, item_version, stance, basis, confidence, reason_code,
    provenance, validation, validated_via, validated_by, validated_at, recorded_by, classification, created_at)
SELECT gen_random_uuid(), d.new_ref, s.assessment_id, s.assessment_ref, s.area_code, s.pain_ref, s.pain_version,
       s.suggestion_ref, s.toward_ref, s.toward_kind, s.item_kind, s.item_ref, s.item_version, 'INCONCLUSIVE', 'RULE',
       NULL, 'RECALLED_NOT_JUDGED',
       s.provenance || jsonb_build_object('disputedGround', true, 'reclassified', 'V165', 'supersedes', s.public_id),
       'VALIDATED', 'CONSTRUCTION', s.validated_by, now(), s.recorded_by, s.classification, now()
  FROM v165_disputed d JOIN evidence_stance s ON s.id = d.old_id;
