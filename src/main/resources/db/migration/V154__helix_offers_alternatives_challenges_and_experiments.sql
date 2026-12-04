-- Edrak V154: Helix offers alternatives, challenges and experiments, each a suggestion (ADR-053 amendment 7).
--
-- Architecture's implementation audit of 2 November 2026, workstream D: a PAIN_WEIGHT answer returned importance,
-- severity, frequency, real, core, similar pains, the world's evidence and the experiences built to solve the pain,
-- but no alternative explanations, challenges or experiments as outputs of their own. From here a weighing asks for
-- them, and each one Helix gives is filed in the suggestion register (helix_suggestion, SUG-) under a kind of its own:
--
--   * ALTERNATIVE: another explanation of the pain — another core pain it may be a symptom of — with why, and sources;
--   * CHALLENGE:   an evidence-backed challenge to the pain as stated, with its evidence and sources;
--   * EXPERIMENT:  a way to test which explanation holds, and what it would show.
--
-- Each is linked to the pain it speaks to in its detail ({"aboutPain": "PAIN-…", "painVersion": n}) and to the ENR-
-- it came from (enrichment_ref), with its sources as Helix gave them (detail.sources: [{title, url}]). Like every
-- suggestion it is Helix's words at 0.5: never testimony, never confirmable, never a change to the pain's state.
--
-- Only the kind's CHECK changes. The pain's area is always known (pain_version.area_code is NOT NULL), so the area
-- check stands as it is. Nothing is backfilled: weighings answered before this carry none of the three.

ALTER TABLE helix_suggestion DROP CONSTRAINT ck_helix_suggestion_kind;
ALTER TABLE helix_suggestion ADD CONSTRAINT ck_helix_suggestion_kind CHECK (
    kind IN ('PAIN', 'EXPERIENCE', 'KNOWLEDGE', 'TRANSACTION_PATTERN', 'ALTERNATIVE', 'CHALLENGE', 'EXPERIMENT'));

COMMENT ON CONSTRAINT ck_helix_suggestion_kind ON helix_suggestion IS
    'ALTERNATIVE, CHALLENGE and EXPERIMENT speak to one weighed pain (detail.aboutPain), ADR-053 amendment 7.';
