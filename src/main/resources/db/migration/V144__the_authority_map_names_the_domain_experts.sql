-- Edrak V144: the authority map, version 2, names the domain experts
-- (ADR-095 §4, §5 Phase 2 and §6.4).
--
-- ADR-068's map says, for each readiness facet, which capability class approves
-- it and which function approves it while no capability of that class is bound.
-- ADR-095 adds two things to it, and this migration records both as a PROPOSED
-- version 2 of AMAP-00000001. Nothing here changes who decides:
--
--   1. Knowledge perspectives. Who holds knowledge authority over each kind of
--      thing EdrakQi keeps true — knowledge, pains, broken experiences,
--      components, personas and the facts of principle:/vision: evidence — is
--      the area's domain expert (area_expert, V136); while an area has none,
--      the function holding a live KNOWLEDGE CONFIRM grant over the area, and
--      while none holds one, whoever holds it over '*' (today the owner's
--      temporary fallback, V142). Customer value, "the experience answers a
--      core pain", is a perspective held by the domain expert too; that rests
--      on ruling 7, which Architecture has not approved, and the row says so.
--
--   2. Mandatory requirements (§6.4). The facets compliance and data-consent,
--      and the kept-manual areas, are legal, regulatory or safety requirements:
--      no intervention, the owner's included, overturns a refusal on one.
--
-- The facets themselves are copied from version 1 unchanged. Under ADR-095 they
-- are perspectives a capability judges on any proposal it touches, "on by
-- default unless kept with people": an entry whose capability_class is NULL is
-- kept with people, which version 1 could already say, so nothing new is
-- needed for it.
--
-- Read only by the Phase 2 shadow (com.isc.edrak.authorityshadow), which
-- records who the map would name next to who decided, and allows or refuses
-- nothing. The ADR-068 readers (PersistentAspectAuthorityMap, its gate, aspect
-- confirmation) read the facet entries exactly as before: the new column
-- defaults to false and they do not read it, and the two new tables are not
-- theirs.
--
-- Version 1 is not touched: it stays PROPOSED. Confirming version 2 is the
-- owner's act through the ordinary map confirmation
-- (POST /api/v1/aspect-authority/AMAP-00000001/versions/2/confirm), which
-- supersedes a CONFIRMED version if there is one and leaves a PROPOSED one as
-- it is; confirming it starts the two-week shadow. Nothing is seeded where the
-- map does not exist, and nothing is seeded twice.

-- ---------------------------------------------------------------------------
-- 1. A facet may be mandatory
-- ---------------------------------------------------------------------------

ALTER TABLE aspect_authority_entry ADD COLUMN mandatory BOOLEAN NOT NULL DEFAULT false;

COMMENT ON COLUMN aspect_authority_entry.mandatory IS
    'ADR-095 §6.4: the facet is a legal, regulatory or safety requirement; no intervention overturns a refusal on it. Changing it is a constitutional amendment (a new map version). Version 1''s rows are false.';

-- ---------------------------------------------------------------------------
-- 2. Knowledge perspectives
-- ---------------------------------------------------------------------------

CREATE TABLE authority_map_knowledge_entry (
    version_id         UUID        NOT NULL REFERENCES aspect_authority_map_version (id),
    object_kind        VARCHAR(32) NOT NULL,
    holder             VARCHAR(32) NOT NULL,
    fallback_function  VARCHAR(64) NOT NULL,
    ruling_status      VARCHAR(16) NOT NULL,
    ruling_ref         VARCHAR(64),
    CONSTRAINT pk_authority_map_knowledge_entry PRIMARY KEY (version_id, object_kind),
    CONSTRAINT ck_authority_map_knowledge_entry_kind
        CHECK (object_kind IN ('KNOWLEDGE', 'PAIN', 'EXPERIENCE', 'COMPONENT', 'PERSONA', 'EVIDENCE_FACT',
                               'CUSTOMER_VALUE')),
    CONSTRAINT ck_authority_map_knowledge_entry_holder CHECK (holder IN ('AREA_EXPERT')),
    CONSTRAINT ck_authority_map_knowledge_entry_fallback
        CHECK (fallback_function ~ '^[A-Z][A-Z0-9_]{0,63}$'),
    CONSTRAINT ck_authority_map_knowledge_entry_ruling
        CHECK (ruling_status IN ('APPROVED', 'PROPOSED_RULING'))
);

COMMENT ON TABLE authority_map_knowledge_entry IS
    'ADR-095 §4: per map version, who holds knowledge authority over each kind of object. Read only by the Phase 2 shadow.';
COMMENT ON COLUMN authority_map_knowledge_entry.object_kind IS
    'KNOWLEDGE, PAIN, EXPERIENCE (a broken experience), COMPONENT, PERSONA, EVIDENCE_FACT (the facts of principle:/vision: evidence) or CUSTOMER_VALUE (the experience answers a core pain).';
COMMENT ON COLUMN authority_map_knowledge_entry.holder IS
    'Who holds it: AREA_EXPERT, the people named expert for the item''s areas (area_expert).';
COMMENT ON COLUMN authority_map_knowledge_entry.fallback_function IS
    'Who decides while the area has no expert: AREA means the function holding a live KNOWLEDGE CONFIRM grant over the area, else over *; or a function code.';
COMMENT ON COLUMN authority_map_knowledge_entry.ruling_status IS
    'APPROVED, or PROPOSED_RULING when the entry rests on a ruling Architecture has not approved (ruling_ref names it).';

-- ---------------------------------------------------------------------------
-- 3. Mandatory areas
-- ---------------------------------------------------------------------------

CREATE TABLE authority_map_mandatory_area (
    version_id   UUID        NOT NULL REFERENCES aspect_authority_map_version (id),
    domain_code  VARCHAR(64) NOT NULL,
    reason       TEXT        NOT NULL,
    CONSTRAINT pk_authority_map_mandatory_area PRIMARY KEY (version_id, domain_code),
    CONSTRAINT ck_authority_map_mandatory_area_reason CHECK (btrim(reason) <> '')
);

COMMENT ON TABLE authority_map_mandatory_area IS
    'ADR-095 §6.4: per map version, the areas whose every decision is a mandatory requirement (the kept-manual areas).';

-- ---------------------------------------------------------------------------
-- 4. Version 2, PROPOSED
-- ---------------------------------------------------------------------------

-- Proposed by this migration, never in the owner's name: the owner confirms it.
-- Numbered after the map's highest version, which is 2 wherever only the seeded
-- draft exists (production, EdrakDev, a fresh database).
INSERT INTO aspect_authority_map_version (id, map_id, version, state, note, proposed_by, proposed_at)
SELECT '0d3e8a52-8f1c-4c55-9a8e-095000000102',
       map.id,
       (SELECT coalesce(max(v.version), 0) + 1 FROM aspect_authority_map_version v WHERE v.map_id = map.id),
       'PROPOSED',
       'ADR-095''s authority map, version 2: the domain experts hold knowledge authority over knowledge, pains, '
           || 'broken experiences, components, personas and the facts of principle:/vision: evidence, and customer '
           || 'value (proposed ruling 7); compliance, data-consent and the kept-manual areas are mandatory '
           || 'requirements. The facets are version 1''s, unchanged. Awaiting the owner''s confirmation; confirming '
           || 'it starts the two-week Phase 2 shadow, which records who the map would name next to who decided and '
           || 'changes nothing about who decides.',
       'migration:V144',
       now()
  FROM aspect_authority_map map
 WHERE map.id = '0d3e8a52-8f1c-4c55-9a8e-068000000001'
   AND NOT EXISTS (SELECT 1 FROM aspect_authority_map_version WHERE id = '0d3e8a52-8f1c-4c55-9a8e-095000000102');

-- The facets: version 1's, with compliance and data-consent mandatory.
INSERT INTO aspect_authority_entry (version_id, facet_code, capability_class, fallback_function, mandatory)
SELECT '0d3e8a52-8f1c-4c55-9a8e-095000000102', e.facet_code, e.capability_class, e.fallback_function,
       e.facet_code IN ('compliance', 'data-consent')
  FROM aspect_authority_entry e
  JOIN aspect_authority_map_version v1 ON v1.id = e.version_id
 WHERE v1.map_id = '0d3e8a52-8f1c-4c55-9a8e-068000000001'
   AND v1.version = 1
   AND EXISTS (SELECT 1 FROM aspect_authority_map_version WHERE id = '0d3e8a52-8f1c-4c55-9a8e-095000000102')
   AND NOT EXISTS (SELECT 1 FROM aspect_authority_entry
                    WHERE version_id = '0d3e8a52-8f1c-4c55-9a8e-095000000102');

INSERT INTO authority_map_knowledge_entry (version_id, object_kind, holder, fallback_function, ruling_status,
                                           ruling_ref)
SELECT '0d3e8a52-8f1c-4c55-9a8e-095000000102', k.object_kind, 'AREA_EXPERT', 'AREA', k.ruling_status, k.ruling_ref
  FROM (VALUES ('KNOWLEDGE',      'APPROVED',        NULL),
               ('PAIN',           'APPROVED',        NULL),
               ('EXPERIENCE',     'APPROVED',        NULL),
               ('COMPONENT',      'APPROVED',        NULL),
               ('PERSONA',        'APPROVED',        NULL),
               ('EVIDENCE_FACT',  'APPROVED',        NULL),
               ('CUSTOMER_VALUE', 'PROPOSED_RULING', 'ADR-095 ruling 7')) AS k (object_kind, ruling_status, ruling_ref)
 WHERE EXISTS (SELECT 1 FROM aspect_authority_map_version WHERE id = '0d3e8a52-8f1c-4c55-9a8e-095000000102')
ON CONFLICT DO NOTHING;

INSERT INTO authority_map_mandatory_area (version_id, domain_code, reason)
SELECT '0d3e8a52-8f1c-4c55-9a8e-095000000102', a.domain_code,
       'Kept manual: a legal and regulatory area (ADR-095 §6.4). No intervention overturns a refusal here.'
  FROM (VALUES ('kyc'), ('aml'), ('health-consultation'), ('telemedicine'), ('utility-bills'), ('pension'),
               ('merchant')) AS a (domain_code)
 WHERE EXISTS (SELECT 1 FROM aspect_authority_map_version WHERE id = '0d3e8a52-8f1c-4c55-9a8e-095000000102')
ON CONFLICT DO NOTHING;
