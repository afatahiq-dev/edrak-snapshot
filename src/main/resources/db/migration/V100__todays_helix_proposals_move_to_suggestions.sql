-- Edrak V100: the proposals automatic enrichment made become suggestions (the
-- owner, 18 October 2026).
--
-- On 18 October automatic enrichment (ADR-053) answered five experience
-- confirmations, and SIMILAR_EXPERIENCES (and TRANSACTION_PATTERNS) proposed what Helix said as PAIN-,
-- EXP- (and TXP-) versions, PROPOSED, origin EXTERNAL_AGENT, made by edrakqi-enrichment:
-- statements in the first person that nobody said. Each is copied here into
-- helix_suggestion (V099), naming the version it came from; the originals are
-- withdrawn in Java at start (LegacyHelixProposalRetirement), through the
-- registers' own path, so the validation record, audit and outbox say so.
--
-- Only rows still PROPOSED, of origin EXTERNAL_AGENT, made by the system agent
-- edrakqi-enrichment are moved: a person's own enrichment request answered for
-- that person, and a decided version is a person's decision. A pain a person
-- has already spoken to (a pain_observation row) is skipped and reported: the
-- person's words were cited on it, and moving it would move their testimony.
--
-- Where Helix said it saw each one comes from the request's
-- enrichment_suggestion rows, as "organisation, country" strings. Idempotent:
-- the legacy key is unique and every insert does nothing on conflict.

-- Pains a person spoke to stay where they are; said here so the deploy log has it.
DO $$
DECLARE
    spoken TEXT;
BEGIN
    SELECT string_agg(DISTINCT p.public_id, ', ') INTO spoken
      FROM pain_version v
      JOIN pain p ON p.id = v.pain_id
     WHERE v.state = 'PROPOSED' AND v.origin = 'EXTERNAL_AGENT' AND v.proposed_by = 'edrakqi-enrichment'
       AND EXISTS (SELECT 1 FROM pain_observation o WHERE o.pain_id = p.id);
    IF spoken IS NOT NULL THEN
        RAISE NOTICE 'V100: not moved, a person spoke to them: %', spoken;
    END IF;
END $$;

INSERT INTO helix_suggestion (id, public_id, kind, area_code, experience_ref, enrichment_ref, text, language, detail,
                              seen_in, classification, requested_by, legacy_object_kind, legacy_object_ref,
                              legacy_object_version, created_at)
SELECT gen_random_uuid(),
       'SUG-' || lpad(nextval('helix_suggestion_public_id_seq')::text, 8, '0'),
       'PAIN', m.area_code, m.experience_ref, m.origin_ref, m.statement, m.statement_language, '{}'::jsonb,
       coalesce((SELECT jsonb_agg(concat_ws(', ', t.e->>'organisation', t.e->>'country')
                          ORDER BY s.position, t.ord)
                  FROM enrichment_suggestion s
                  JOIN enrichment_request q ON q.id = s.request_id
                  CROSS JOIN LATERAL jsonb_array_elements(s.seen_in) WITH ORDINALITY AS t(e, ord)
                 WHERE q.public_id = m.origin_ref AND s.object_kind = 'PAIN' AND s.object_ref = m.public_id
                   AND s.object_version = m.version
                   AND coalesce(t.e->>'organisation', t.e->>'country') IS NOT NULL), '[]'::jsonb),
       m.classification, m.proposed_by, 'PAIN', m.public_id, m.version, m.proposed_at
  FROM (SELECT p.public_id, v.version, v.area_code, v.statement, v.statement_language, v.classification,
               v.proposed_by, v.proposed_at, v.origin_ref, x.public_id AS experience_ref
          FROM pain_version v
          JOIN pain p ON p.id = v.pain_id
          LEFT JOIN enrichment_request r ON r.public_id = v.origin_ref
          LEFT JOIN experience x ON x.id = r.experience_id
         WHERE v.state = 'PROPOSED' AND v.origin = 'EXTERNAL_AGENT' AND v.proposed_by = 'edrakqi-enrichment'
           AND NOT EXISTS (SELECT 1 FROM pain_observation o WHERE o.pain_id = p.id)
           AND NOT EXISTS (SELECT 1 FROM helix_suggestion h WHERE h.legacy_object_kind = 'PAIN'
                              AND h.legacy_object_ref = p.public_id AND h.legacy_object_version = v.version)
         ORDER BY v.proposed_at, p.public_id) m
ON CONFLICT (legacy_object_kind, legacy_object_ref, legacy_object_version) DO NOTHING;

INSERT INTO helix_suggestion (id, public_id, kind, area_code, experience_ref, enrichment_ref, text, language, detail,
                              seen_in, classification, requested_by, legacy_object_kind, legacy_object_ref,
                              legacy_object_version, created_at)
SELECT gen_random_uuid(),
       'SUG-' || lpad(nextval('helix_suggestion_public_id_seq')::text, 8, '0'),
       'EXPERIENCE', m.domain_codes[1], m.experience_ref, m.origin_ref, m.name,
       CASE WHEN m.name ~ '[؀-ۿ]' THEN 'ar' ELSE 'en' END,
       jsonb_build_object('intent', m.intent, 'desiredHumanOutcome', m.desired_human_outcome,
                          'desiredBusinessOutcome', m.desired_business_outcome,
                          'domainCodes', to_jsonb(m.domain_codes)),
       coalesce((SELECT jsonb_agg(concat_ws(', ', t.e->>'organisation', t.e->>'country')
                          ORDER BY s.position, t.ord)
                  FROM enrichment_suggestion s
                  JOIN enrichment_request q ON q.id = s.request_id
                  CROSS JOIN LATERAL jsonb_array_elements(s.seen_in) WITH ORDINALITY AS t(e, ord)
                 WHERE q.public_id = m.origin_ref AND s.object_kind = 'EXPERIENCE' AND s.object_ref = m.public_id
                   AND s.object_version = m.version
                   AND coalesce(t.e->>'organisation', t.e->>'country') IS NOT NULL), '[]'::jsonb),
       m.classification, m.created_by, 'EXPERIENCE', m.public_id, m.version, m.created_at
  FROM (SELECT e.public_id, v.version, v.name, v.intent, v.desired_human_outcome, v.desired_business_outcome,
               v.domain_codes, v.classification, v.created_by, v.created_at, v.origin_ref,
               x.public_id AS experience_ref
          FROM experience_version v
          JOIN experience e ON e.id = v.experience_id
          LEFT JOIN enrichment_request r ON r.public_id = v.origin_ref
          LEFT JOIN experience x ON x.id = r.experience_id
         WHERE v.state = 'PROPOSED' AND v.origin = 'EXTERNAL_AGENT' AND v.created_by = 'edrakqi-enrichment'
           AND NOT EXISTS (SELECT 1 FROM helix_suggestion h WHERE h.legacy_object_kind = 'EXPERIENCE'
                              AND h.legacy_object_ref = e.public_id AND h.legacy_object_version = v.version)
         ORDER BY v.created_at, e.public_id) m
ON CONFLICT (legacy_object_kind, legacy_object_ref, legacy_object_version) DO NOTHING;

-- Transaction patterns (the owner, 18 October 2026: TRANSACTION_PATTERNS answers
-- are suggestions too). Their ENR- is external_ref and where Helix saw them is
-- already on the version, as strings; the pattern's fields go into detail.
INSERT INTO helix_suggestion (id, public_id, kind, area_code, experience_ref, enrichment_ref, text, language, detail,
                              seen_in, classification, requested_by, legacy_object_kind, legacy_object_ref,
                              legacy_object_version, created_at)
SELECT gen_random_uuid(),
       'SUG-' || lpad(nextval('helix_suggestion_public_id_seq')::text, 8, '0'),
       'TRANSACTION_PATTERN', m.domain_codes[1], m.experience_ref, m.external_ref, m.name,
       CASE WHEN m.name ~ '[؀-ۿ]' THEN 'ar' ELSE 'en' END,
       jsonb_build_object('summary', m.summary, 'parties', m.parties, 'exchanges', m.exchanges, 'steps', m.steps,
                          'moneyFlow', m.money_flow, 'settlement', m.settlement,
                          'trustRules', to_jsonb(m.trust_rules), 'disputeRules', to_jsonb(m.dispute_rules),
                          'riskCarriers', m.risk_carriers, 'domainCodes', to_jsonb(m.domain_codes)),
       to_jsonb(m.seen_in), m.classification, m.proposed_by, 'TRANSACTION_PATTERN', m.public_id, m.version,
       m.proposed_at
  FROM (SELECT t.public_id, v.version, v.name, v.summary, v.parties, v.exchanges, v.steps, v.money_flow,
               v.settlement, v.trust_rules, v.dispute_rules, v.risk_carriers, v.domain_codes, v.seen_in,
               v.classification, v.proposed_by, v.proposed_at, v.external_ref, x.public_id AS experience_ref
          FROM transaction_pattern_version v
          JOIN transaction_pattern t ON t.id = v.pattern_id
          LEFT JOIN enrichment_request r ON r.public_id = v.external_ref
          LEFT JOIN experience x ON x.id = r.experience_id
         WHERE v.state = 'PROPOSED' AND v.origin = 'EXTERNAL_AGENT' AND v.proposed_by = 'edrakqi-enrichment'
           AND NOT EXISTS (SELECT 1 FROM helix_suggestion h WHERE h.legacy_object_kind = 'TRANSACTION_PATTERN'
                              AND h.legacy_object_ref = t.public_id AND h.legacy_object_version = v.version)
         ORDER BY v.proposed_at, t.public_id) m
ON CONFLICT (legacy_object_kind, legacy_object_ref, legacy_object_version) DO NOTHING;
