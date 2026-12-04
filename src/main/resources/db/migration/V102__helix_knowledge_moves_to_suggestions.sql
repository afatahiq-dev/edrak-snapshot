-- Edrak V102: the knowledge automatic enrichment proposed becomes suggestions too
-- (the owner, 18 October 2026: "yes" to moving it, after V100 moved the pains,
-- experiences and transaction patterns).
--
-- Same rule as V100: only versions still PROPOSED, of origin EXTERNAL_AGENT,
-- made by the system agent edrakqi-enrichment, are copied into helix_suggestion
-- (V099) naming the version they came from; LegacyHelixProposalRetirement
-- withdraws the originals at start through the knowledge lifecycle's own path.
-- The text is the title; the content, type and areas go in detail, as new
-- knowledge suggestions are filed. Idempotent: the legacy key is unique.

-- V099 named the kinds a suggestion may have moved from; knowledge (KN-) joins them.
ALTER TABLE helix_suggestion DROP CONSTRAINT ck_helix_suggestion_legacy;
ALTER TABLE helix_suggestion ADD CONSTRAINT ck_helix_suggestion_legacy CHECK (
    (legacy_object_kind IS NULL AND legacy_object_ref IS NULL AND legacy_object_version IS NULL)
    OR (legacy_object_kind = 'PAIN' AND legacy_object_ref ~ '^PAIN-[0-9]{8}$' AND legacy_object_version >= 1)
    OR (legacy_object_kind = 'EXPERIENCE' AND legacy_object_ref ~ '^EXP-[0-9]{8}$' AND legacy_object_version >= 1)
    OR (legacy_object_kind = 'TRANSACTION_PATTERN' AND legacy_object_ref ~ '^TXP-[0-9]{8}$'
        AND legacy_object_version >= 1)
    OR (legacy_object_kind = 'KNOWLEDGE' AND legacy_object_ref ~ '^KN-[0-9]{8}$' AND legacy_object_version >= 1));

INSERT INTO helix_suggestion (id, public_id, kind, area_code, experience_ref, enrichment_ref, text, language, detail,
                              seen_in, classification, requested_by, legacy_object_kind, legacy_object_ref,
                              legacy_object_version, created_at)
SELECT gen_random_uuid(),
       'SUG-' || lpad(nextval('helix_suggestion_public_id_seq')::text, 8, '0'),
       'KNOWLEDGE', m.domain_codes[1], m.experience_ref, m.origin_ref, m.title,
       CASE WHEN m.title ~ '[؀-ۿ]' THEN 'ar' ELSE 'en' END,
       jsonb_build_object('content', m.content, 'knowledgeType', m.type, 'domainCodes', to_jsonb(m.domain_codes)),
       coalesce((SELECT jsonb_agg(concat_ws(', ', t.e->>'organisation', t.e->>'country')
                          ORDER BY s.position, t.ord)
                  FROM enrichment_suggestion s
                  JOIN enrichment_request q ON q.id = s.request_id
                  CROSS JOIN LATERAL jsonb_array_elements(s.seen_in) WITH ORDINALITY AS t(e, ord)
                 WHERE q.public_id = m.origin_ref AND s.object_kind = 'KNOWLEDGE' AND s.object_ref = m.public_id
                   AND s.object_version = m.version
                   AND coalesce(t.e->>'organisation', t.e->>'country') IS NOT NULL), '[]'::jsonb),
       m.classification, m.created_by, 'KNOWLEDGE', m.public_id, m.version, m.created_at
  FROM (SELECT k.public_id, k.type, v.version, v.title, v.content, v.domain_codes, v.classification, v.created_by,
               v.created_at, v.origin_ref, x.public_id AS experience_ref
          FROM knowledge_version v
          JOIN knowledge_entry k ON k.id = v.knowledge_id
          LEFT JOIN enrichment_request r ON r.public_id = v.origin_ref
          LEFT JOIN experience x ON x.id = r.experience_id
         WHERE v.state = 'PROPOSED' AND v.origin = 'EXTERNAL_AGENT' AND v.created_by = 'edrakqi-enrichment'
           AND v.origin_ref ~ '^ENR-[0-9]{8}$' AND cardinality(v.domain_codes) > 0
           AND NOT EXISTS (SELECT 1 FROM helix_suggestion h WHERE h.legacy_object_kind = 'KNOWLEDGE'
                              AND h.legacy_object_ref = k.public_id AND h.legacy_object_version = v.version)
         ORDER BY v.created_at, k.public_id) m
ON CONFLICT (legacy_object_kind, legacy_object_ref, legacy_object_version) DO NOTHING;
