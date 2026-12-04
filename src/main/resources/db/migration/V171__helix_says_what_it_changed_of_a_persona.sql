-- ---------------------------------------------------------------------------
-- Helix says what it changed of a persona (ADR-103 amendment 2, P3, H4).
--
-- The owner's memo of 10 November 2026: Helix must keep local facts. A persona
-- Helix suggests (PERSONA_DEFINITION, V169) answers a definition ISC's agents
-- wrote down. From the question's revision 3, EdrakQi compares the two and
-- keeps on the suggested version what Helix kept, corrected (with why), added
-- (observed or inferred) and left out without a word, so whoever confirms it
-- (the console, Labeeb or Nawaar) sees that before they do.
--
-- Null for every version before this and for every version not Helix's.
-- Outside the content hash, as origin and origin_ref are: where words came
-- from is not what they say.
-- ---------------------------------------------------------------------------

ALTER TABLE persona_version ADD COLUMN suggested_changes JSONB;

ALTER TABLE persona_version ADD CONSTRAINT ck_persona_suggested_changes CHECK (
    suggested_changes IS NULL
    OR (origin = 'EXTERNAL_AGENT' AND jsonb_typeof(suggested_changes) = 'object'));

COMMENT ON COLUMN persona_version.suggested_changes IS
    'What Helix kept, corrected, added and dropped of the definition it was asked about (kept, corrected[], added[], '
    'dropped, renamed, actorType, notes, askedUnder), as EdrakQi compared them; ADR-103 amendment 2, P3.';
