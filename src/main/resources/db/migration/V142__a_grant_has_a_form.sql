-- A grant records which of the three forms of authority it gives
-- (ADR-095 §1 and §5 Phase 1; ADR-050 amendment 1).
--
-- Knowledge (what is true in a domain), decision (whether a proposal may
-- proceed, from one perspective) and constitutional (principles, vision, the
-- authority map, delegations). Orthogonal to V056's kind: kind says whether the
-- holder confirms or owes answers, form says what the authority is over.
--
-- Phase 1 records and changes NOTHING about who decides. No authority check
-- reads the form; canValidate, authorityLevelOf, owningFunction and the root
-- test answer exactly what they answered before this migration. Written to be
-- safe to re-run.

-- 1. The column, backfilled before it becomes NOT NULL.
ALTER TABLE authority_assignment
    ADD COLUMN IF NOT EXISTS form VARCHAR(16);

-- The owner's root grant (KNOWLEDGE_OFFICE over '*', CONFIRM) is constitutional
-- authority: it is what grants, revokes and confirms the constitution. Every
-- other grant that exists today is knowledge authority — on production the
-- domain CONFIRM grants and the SUPPLY grants (BUSINESS/fmcg-distribution,
-- MERCHANT_OPERATIONS/merchant) alike. No decision grant exists yet: the
-- authority map that would issue them is still PROPOSED (ADR-068).
UPDATE authority_assignment
   SET form = CASE
                  WHEN function_code = 'KNOWLEDGE_OFFICE' AND domain_code = '*' AND kind = 'CONFIRM'
                      THEN 'CONSTITUTIONAL'
                  ELSE 'KNOWLEDGE'
              END
 WHERE form IS NULL;

-- A grant written without a form is a knowledge grant, as one written without
-- a kind is a CONFIRM grant.
ALTER TABLE authority_assignment
    ALTER COLUMN form SET DEFAULT 'KNOWLEDGE',
    ALTER COLUMN form SET NOT NULL;

ALTER TABLE authority_assignment DROP CONSTRAINT IF EXISTS ck_authority_form;
ALTER TABLE authority_assignment
    ADD CONSTRAINT ck_authority_form CHECK (form IN ('KNOWLEDGE', 'DECISION', 'CONSTITUTIONAL'));

COMMENT ON COLUMN authority_assignment.form IS
    'ADR-095 §1: KNOWLEDGE (what is true in a domain), DECISION (whether a proposal may proceed, from one perspective) or CONSTITUTIONAL (principles, vision, the map, delegations). Recorded only in Phase 1.';

-- 2. Uniqueness is per form as well as per kind.
--
-- V056's reason still holds: two live grants of the same kind AND form over
-- one function and domain would let row order decide the answer. Two forms are
-- two separate grants, each granted and revoked on its own (ADR-095 §1), and
-- without this the fallback below collides with the root grant it sits beside.
DROP INDEX IF EXISTS ux_authority_live;

CREATE UNIQUE INDEX ux_authority_live
    ON authority_assignment (function_code, domain_code, kind, form)
    WHERE revoked_at IS NULL;

-- 3. The temporary knowledge fallback.
--
-- ADR-095 §5 Phase 1: "the owner's grant becomes CONSTITUTIONAL plus a
-- temporary KNOWLEDGE fallback with an end date". Until domain experts are
-- named the owner remains the knowledge authority over every domain, and now
-- the record says so, and says until when.
--
-- Copied from the live root row rather than written down, so its level is the
-- level the owner holds wherever this runs (90 on production) and it is a no-op
-- where there is no such row. Not inserted again if a live knowledge fallback
-- already exists, and not at all once its end date has passed, when it would
-- violate ck_authority_window and mean nothing.
INSERT INTO authority_assignment (
    id, public_id, function_code, domain_code, kind, form, authority_level, reason,
    granted_by, granted_at, effective_from, effective_to, record_version
)
SELECT gen_random_uuid(),
       'AUT-' || lpad(nextval('authority_public_id_seq')::text, 8, '0'),
       root.function_code,
       root.domain_code,
       'CONFIRM',
       'KNOWLEDGE',
       root.authority_level,
       'ADR-095 Phase 1: temporary knowledge fallback until domain experts are named',
       root.granted_by,
       now(),
       (now() AT TIME ZONE 'UTC')::date,
       DATE '2027-01-31',
       0
  FROM (SELECT function_code, domain_code, authority_level, granted_by
          FROM authority_assignment
         WHERE function_code = 'KNOWLEDGE_OFFICE'
           AND domain_code = '*'
           AND kind = 'CONFIRM'
           AND form = 'CONSTITUTIONAL'
           AND revoked_at IS NULL
           AND effective_from <= (now() AT TIME ZONE 'UTC')::date
           AND (effective_to IS NULL OR effective_to >= (now() AT TIME ZONE 'UTC')::date)
         ORDER BY authority_level DESC, granted_at
         LIMIT 1) root
 WHERE (now() AT TIME ZONE 'UTC')::date <= DATE '2027-01-31'
   AND NOT EXISTS (SELECT 1
                     FROM authority_assignment fallback
                    WHERE fallback.function_code = 'KNOWLEDGE_OFFICE'
                      AND fallback.domain_code = '*'
                      AND fallback.kind = 'CONFIRM'
                      AND fallback.form = 'KNOWLEDGE'
                      AND fallback.revoked_at IS NULL);
