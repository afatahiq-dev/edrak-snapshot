-- Edrak V188: a confirmed capability holds an announced change for a person (mining checklist C-05).
--
-- C-05: canonical content is not rewritten in place. A builder block's metadata (name, description, owner function,
-- classification, registry source) was refreshed in place whenever an announcer registered it again, CONFIRMED or
-- not, and the audit kept only the registry id: what the Knowledge Office had confirmed could change under its
-- confirmation, and the old text was lost. ISC capabilities were already left alone (ADR-086).
--
-- Now a re-announcement of a CONFIRMED capability that would change any of those is held in these columns; the
-- capability keeps saying what was confirmed until a person who may decide it accepts or declines the change
-- (POST /api/v1/isc-capabilities/{ref}/held-change/accept|decline). Every re-announcement that changes something,
-- held or applied, keeps the change, from and to, in its CAPABILITY_REGISTERED audit entry.
--
-- On 6 Dec 2026 production held 9 CONFIRMED capabilities, none refreshed since it was filed. No data changes here.

ALTER TABLE capability_reference
    ADD COLUMN held_name VARCHAR(256),
    ADD COLUMN held_description TEXT,
    ADD COLUMN held_owner_function VARCHAR(64),
    ADD COLUMN held_classification VARCHAR(32),
    ADD COLUMN held_registry_source VARCHAR(160),
    ADD COLUMN held_registry_version VARCHAR(64),
    ADD COLUMN held_by VARCHAR(160),
    ADD COLUMN held_at TIMESTAMPTZ;

-- A held change says who announced it and when; nothing is held without that, and only a confirmed capability holds.
ALTER TABLE capability_reference ADD CONSTRAINT ck_capability_reference_held CHECK (
    (held_at IS NULL AND held_by IS NULL AND held_name IS NULL AND held_description IS NULL
        AND held_owner_function IS NULL AND held_classification IS NULL AND held_registry_source IS NULL
        AND held_registry_version IS NULL)
    OR (held_at IS NOT NULL AND held_by IS NOT NULL AND held_name IS NOT NULL AND held_classification IS NOT NULL
        AND state = 'CONFIRMED'));

COMMENT ON COLUMN capability_reference.held_at IS
    'When a re-announcement proposed a change to this CONFIRMED capability (V188, C-05); null when none is held.';
