-- ---------------------------------------------------------------------------
-- A persona version may be WITHDRAWN (the owner, 10 November 2026).
--
-- Helix's suggestion of a persona answered the first revision of the question
-- ("as seen around the world"), and Helix answered with a generic audience that
-- dropped the local facts ISC's agents heard. The question now asks it to keep
-- them; a pending suggestion given to the older question is asked again, and
-- when the new answer is filed the earlier suggestion — Helix's own, never a
-- person's or an agent's — is WITHDRAWN (PROPOSED -> WITHDRAWN, as for pains and
-- experiences), so one suggestion of Helix's stands for a decision.
-- ---------------------------------------------------------------------------
ALTER TABLE persona_version DROP CONSTRAINT ck_persona_state;
ALTER TABLE persona_version ADD CONSTRAINT ck_persona_state CHECK (
    state IN ('PROPOSED', 'CONFIRMED', 'SUPERSEDED', 'ARCHIVED', 'REJECTED', 'WITHDRAWN'));
