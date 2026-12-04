-- Vision statements go live (the owner, 19 October 2026: "file them"): a
-- vision statement names the facets its addressing evidence must carry
-- (vision statements spec §5, condition 3; ADR-068 §4.2, check C-3).
--
-- constitution_version.expects_facets: the ECD-001 facet codes (review/
-- ExperienceFacets) that evidence tagged vision:<code> must also carry, as
-- facet:<code> concept codes or the same token in a decision's text, before
-- it addresses the statement. Proposed as {"expects": {"facets": [...]}}.
-- Only meaningful for scope vision; every other principle carries '{}', and
-- the service refuses expects on them. The codes are validated by the service
-- against the facet list, not here: the list is code, and a facet added there
-- must not need a migration to be expected.
--
-- On the version, like applies_to (V086): a revision of a statement may expect
-- more or less, and that is confirmed with its wording. A version that expects
-- nothing hashes as it did before this column existed, so no stored
-- content_hash stops matching.

ALTER TABLE constitution_version ADD COLUMN expects_facets TEXT[] NOT NULL DEFAULT '{}';

COMMENT ON COLUMN constitution_version.expects_facets IS
    'The ECD-001 facet codes the evidence addressing a vision statement must carry besides vision:<code> (vision statements §5, condition 3). Empty for every other principle, and for a statement that expects none.';
