-- Architecture ruling of 25 September 2026 (ADR-048 Stage 2, release condition
-- R3): "do not make Labeeb's 16-character prefix the canonical identity.
-- Preserve the existing 65 filed prefixes for compatibility, but treat them as
-- aliases/external identifiers. ISC should own a stable, opaque canonical
-- capabilityId; human-readable name, version, provider, aliases/prefixes, and
-- endpoint identity are attributes around it."
--
-- ISC already issues that canonical identity: capability_reference.public_id,
-- CAP-00000001 onward, opaque and never reused. What was wrong is that
-- registry_id was treated as the identity, so when Labeeb changed its naming
-- convention the same capability was filed twice — gini.gini_create_checkout_quote
-- and gini_commerce_an.gini_create_checkout_quote are one GINI tool, and ISC's
-- register grew to 65 while holding 63 distinct capabilities.
--
-- So an external id becomes one of possibly several aliases of a capability,
-- each remembering who announced it and from which endpoint. Nothing that
-- already points at a registry id breaks: every filed id survives here.

CREATE TABLE capability_alias (
    id             UUID         PRIMARY KEY,
    capability_id  UUID         NOT NULL REFERENCES capability_reference (id) ON DELETE CASCADE,
    -- The external identifier exactly as its announcer gave it.
    alias          VARCHAR(160) NOT NULL,
    -- Who said so: the authority or the capability itself (labeeb:labeebllm, self, ...).
    announced_by   VARCHAR(160) NOT NULL,
    -- Which endpoint it came from, when an endpoint announced it. An alias
    -- outlives the endpoint that announced it, so this is a record, not a link.
    endpoint_name  VARCHAR(160),
    -- The provider system the alias's prefix names, as the announcer described
    -- it: "GINI commerce and sandbox operations". A prefix is the announcer's
    -- convention; this is what the convention meant.
    provider       VARCHAR(256),
    first_seen_at  TIMESTAMPTZ  NOT NULL,
    last_seen_at   TIMESTAMPTZ  NOT NULL,
    -- One alias names one capability. Two announcers using the same string mean
    -- the same capability, or one of them is wrong — and a person settles that.
    CONSTRAINT ux_capability_alias UNIQUE (alias)
);

CREATE INDEX ix_capability_alias_capability ON capability_alias (capability_id);

-- Every id already filed becomes an alias of the capability it named, keeping
-- who announced it. Nothing is merged here: two aliases that turn out to name
-- one capability are a proposal for a person, not a deletion by a migration.
INSERT INTO capability_alias (id, capability_id, alias, announced_by, endpoint_name, provider, first_seen_at, last_seen_at)
SELECT gen_random_uuid(), c.id, c.registry_id,
       COALESCE(c.registry_source, 'unknown'),
       CASE WHEN c.registry_source LIKE 'labeeb:%' THEN split_part(c.registry_source, ':', 2) END,
       NULL,
       c.created_at, c.updated_at
FROM capability_reference c;

COMMENT ON TABLE capability_alias IS
    'External identifiers of a capability. The identity is capability_reference.public_id; these are what other systems call it.';
