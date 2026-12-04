-- Edrak V014: declared capability compatibility (CC-8).
--
-- Specification references:
--   section 6.1   capability_reference — "external registry identity cache,
--                 not a competing capability registry"
--   section 13    Assemble Before Build
--   section 14.1  what a confirmed EAL document must satisfy
--   section 15    the line between Edrak and the Capability Registry
--
-- Section 15 is the constraint this table has to respect: "Edrak does not
-- replace the Capability Registry. It stores context and accumulated experience
-- around capabilities." So this is not a contract table. It holds no schemas, no
-- interfaces and no version ranges — if two capabilities disagree about a data
-- format, that is the Registry's business and it can say so itself.
--
-- What Edrak holds is the thing only Edrak knows: that these two were composed,
-- and it did not work, and here is why. Section 15 gives Edrak exactly this
-- remit — "remembers where/why/how the capability was used, constraints,
-- policies, decisions, outcomes and patterns" — and an incompatibility learned
-- from a live composition is accumulated experience by any reading.
--
-- Without it, section 13's "Assemble Before Build" asks an author to prefer
-- proven compositions while giving them no way to find out which compositions
-- were tried and failed. The knowledge existed; it lived in the memory of
-- whoever was on the incident.
--
-- Governed, because it is a claim about the enterprise's own capabilities, and
-- a wrong incompatibility is expensive in the quiet direction: it does not break
-- anything, it just stops good designs being proposed, and nobody notices.

CREATE SEQUENCE compatibility_public_id_seq START 1;

CREATE TABLE capability_compatibility (
    id             UUID         PRIMARY KEY,
    public_id      VARCHAR(32)  NOT NULL,
    -- The pair, stored in a canonical order (lower registry id first) so that
    -- A-with-B and B-with-A are the same row. Compatibility is symmetric: two
    -- capabilities that cannot be composed cannot be composed in either
    -- direction, and allowing both orderings would let the enterprise hold two
    -- contradictory declarations about one fact.
    --
    -- Ordering is by the *registry id*, not the internal UUID, because the
    -- registry id is stable and readable: an operator reading a row can tell
    -- which way round it was normalised without joining.
    left_capability_id  UUID    NOT NULL REFERENCES capability_reference (id),
    right_capability_id UUID    NOT NULL REFERENCES capability_reference (id),
    kind           VARCHAR(32)  NOT NULL,
    -- Required, and the reason is the whole value of the row. "These are
    -- incompatible" is an instruction; "these are incompatible because the
    -- second re-verifies an identity the first has already consumed, and the
    -- token is single-use" is knowledge somebody can act on, argue with, or
    -- notice has stopped being true.
    reason         TEXT         NOT NULL,
    -- When the compatibility holds, for CONDITIONAL. Empty otherwise.
    conditions     TEXT[]       NOT NULL DEFAULT '{}',
    -- Episode public ids this was learned from, when it was learned rather than
    -- reasoned. Free text rather than a foreign key: an incompatibility is
    -- frequently discovered in an incident that produced no episode at all, and
    -- a constraint demanding evidence would push authors to fabricate it.
    evidence_refs  TEXT[]       NOT NULL DEFAULT '{}',
    domain_codes   TEXT[]       NOT NULL DEFAULT '{}',
    state          VARCHAR(32)  NOT NULL,
    classification VARCHAR(32)  NOT NULL,
    authority_level INTEGER     NOT NULL DEFAULT 0,
    owner_function VARCHAR(64),
    content_hash   VARCHAR(64)  NOT NULL,
    created_by     VARCHAR(160) NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL,
    validated_by   VARCHAR(160),
    validated_at   TIMESTAMPTZ,
    record_version BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_compatibility_public_id UNIQUE (public_id),
    CONSTRAINT ck_compatibility_kind CHECK (
        kind IN ('COMPATIBLE', 'INCOMPATIBLE', 'CONDITIONAL')),
    CONSTRAINT ck_compatibility_state CHECK (
        state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED')),
    -- A capability is compatible with itself, and saying so is not a fact.
    CONSTRAINT ck_compatibility_distinct CHECK (left_capability_id <> right_capability_id),
    -- A conditional declaration with no conditions is an incompatibility that
    -- has not been thought through, and it would pass a validator silently.
    CONSTRAINT ck_compatibility_conditions CHECK (
        kind <> 'CONDITIONAL' OR cardinality(conditions) > 0)
);

-- One confirmed declaration per pair. Two would let the enterprise hold that
-- these capabilities both can and cannot be composed, and a validator reading
-- them would answer whichever it happened to see first.
CREATE UNIQUE INDEX ux_compatibility_confirmed
    ON capability_compatibility (left_capability_id, right_capability_id)
    WHERE state = 'CONFIRMED';

CREATE INDEX ix_compatibility_left  ON capability_compatibility (left_capability_id);
CREATE INDEX ix_compatibility_right ON capability_compatibility (right_capability_id);

COMMENT ON TABLE capability_compatibility IS
    'CC-8: what the enterprise has learned about composing two capabilities. '
    'Accumulated experience (section 15), not registry contract metadata.';

ALTER TABLE validation_record DROP CONSTRAINT ck_validation_object_type;
ALTER TABLE validation_record ADD CONSTRAINT ck_validation_object_type CHECK (
    object_type IN ('KNOWLEDGE_VERSION', 'EXPERIENCE_VERSION', 'PATTERN_VERSION',
                    'PRINCIPLE_VERSION', 'DECISION_RECORD', 'ASSEMBLY_VERSION',
                    'LEARNING_VERSION', 'PERSONA_VERSION', 'OUTCOME_VERSION',
                    'CAPABILITY_COMPATIBILITY'));
