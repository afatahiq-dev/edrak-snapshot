-- Edrak V105: a Helix suggestion is affirmed by a transaction pattern or a
-- knowledge claim proposed in a person's own words, as well as by a pain or an
-- experience.
--
-- V099 let AFFIRMED name only the PAIN-/EXP- proposed from the person's words.
-- Helix's suggestions come in four kinds (PAIN, EXPERIENCE, KNOWLEDGE and
-- TRANSACTION_PATTERN), and edrak.propose_transaction_pattern took inspiredBy
-- on 18 October 2026: its AFFIRMED names the TXP- it proposed, which this
-- check refused, so the whole proposal rolled back. edrak.propose_knowledge
-- takes inspiredBy from this release, and its AFFIRMED names the KN-.
--
-- Nothing else moves: AFFIRMED is still recorded only by a real proposal citing
-- the suggestion, every other outcome names nothing, and the rows stay
-- append-only (the trigger refuses UPDATE and DELETE; a constraint change is
-- DDL, not a row edit).

ALTER TABLE helix_suggestion_outcome DROP CONSTRAINT ck_helix_outcome_resulting;
ALTER TABLE helix_suggestion_outcome ADD CONSTRAINT ck_helix_outcome_resulting CHECK (
    (outcome = 'AFFIRMED' AND resulting_ref ~ '^(PAIN|EXP|TXP|KN)-[0-9]{8}$')
    OR (outcome <> 'AFFIRMED' AND resulting_ref IS NULL));

COMMENT ON COLUMN helix_suggestion_outcome.resulting_ref IS
    'AFFIRMED only: the PAIN-, EXP-, TXP- or KN- proposed from the person''s own words citing the suggestion.';
