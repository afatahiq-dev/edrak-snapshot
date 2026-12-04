-- Edrak V167: an outcome names who it is for, and a design comparison says what it can honestly say (ADR-103 part K).
--
-- Audit of experience manufacturing (5 November 2026), work package K. Additive only: every column is nullable or has
-- a default, nothing existing is rewritten, and every row written before this reads as it did.
--
--   1. outcome_definition_version (C-6; goal §6.1 "capture the relevant personas, context, journey, success criteria
--      and measurable outcome indicators"): an outcome was a metric only. A version may now name the personas it is
--      for (persona codes), the success criteria in words, and the context it holds in. All optional; a version that
--      names none hashes exactly as it did before.
--
--   2. design_alternative_comparison (C-1, C-4, C-6, C-7; goal §6.2/§6.3): a round now says whether the design's
--      capabilities were assessed at all (a Helix alternative is an explanation, not a design: it names none), and its
--      comparison dimensions per option — friction, complexity, uncertainty, the outcome it targets and which pain is
--      primary — each with its value where the record gives one and "not assessed" where it does not. Rounds written
--      before V167 read capabilities_assessed NULL (unknown) and dimensions '{}'. The append-only trigger of V159 is
--      untouched: ADD COLUMN writes no row.

ALTER TABLE outcome_definition_version
    ADD COLUMN persona_codes    TEXT[]  NOT NULL DEFAULT '{}',
    ADD COLUMN success_criteria TEXT[]  NOT NULL DEFAULT '{}',
    ADD COLUMN context          TEXT;

COMMENT ON COLUMN outcome_definition_version.persona_codes IS
    'V167: the personas (codes) the outcome is for; empty when the version names none.';
COMMENT ON COLUMN outcome_definition_version.success_criteria IS
    'V167: what is true for those people when the outcome is reached, in words; empty when none is named.';
COMMENT ON COLUMN outcome_definition_version.context IS
    'V167: the situation the outcome holds in; null when none is named.';

ALTER TABLE design_alternative_comparison
    ADD COLUMN capabilities_assessed BOOLEAN,
    ADD COLUMN dimensions            JSONB   NOT NULL DEFAULT '{}';

COMMENT ON COLUMN design_alternative_comparison.capabilities_assessed IS
    'V167: whether the design''s capabilities were assessed; false for a design that names none (a Helix '
    'alternative); null for a round written before V167.';
COMMENT ON COLUMN design_alternative_comparison.dimensions IS
    'V167: the comparison dimensions of this option (friction, complexity, uncertainty, outcome, primary pain); a '
    'value the record does not give is null with "not assessed".';
