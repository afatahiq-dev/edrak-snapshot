-- The manufacturing line's rehearsal (19 October 2026), gap 1: the draft
-- EdrakQi composes for a negotiation fills the experience's facets from the
-- confirmed record — the pain in the person's words (PAIN-), the solutions
-- proposed against it (SOL-), the services it runs through (SVC-) and how
-- value changes hands in it (TXP-) — and the version the agents agreed kept
-- none of it. Its readiness then read pain, money flow, trust, disputes and
-- who bears each cost as MISSING, although the draft had filled every one
-- from records a person confirmed.
--
-- experience_version.record_refs is what a version was composed from: the
-- public ids of the governed records behind it, in the order the draft named
-- them. It carries references, not their content: readiness reads each record
-- as it stands now, so only a CONFIRMED record covers a facet and a record
-- confirmed after the version still counts. Empty for every version a person
-- wrote, and for every version before this migration.

ALTER TABLE experience_version ADD COLUMN record_refs TEXT[] NOT NULL DEFAULT '{}';

ALTER TABLE experience_version ADD CONSTRAINT ck_experience_version_record_refs CHECK (
    array_to_string(record_refs, ',') = ''
    OR array_to_string(record_refs, ',') ~ '^((PAIN|SOL|SVC|TXP)-[0-9]{8})(,(PAIN|SOL|SVC|TXP)-[0-9]{8})*$');

COMMENT ON COLUMN experience_version.record_refs IS
    'The PAIN-/SOL-/SVC-/TXP- a negotiated version was composed from (ADR-074); readiness reads each as it stands.';
