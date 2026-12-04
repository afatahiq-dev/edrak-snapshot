-- Edrak V073: the Operating Constitution is governed (BAIP-001 B1; decision D-1,
-- the owner's "do all required", 14 October 2026; ADR-054).
--
-- EOC-001 says how every agent behaves in a session with EdrakQi. It is held
-- the way the ISC Experience Constitution is held: as governed principles
-- (PRN-), proposed by anyone who may propose and confirmed by the Knowledge
-- Office. What is new is that one table now holds two constitutions, so each
-- principle names the one it belongs to.
--
--   experience  the ISC Experience Constitution: what a good experience is.
--               Every principle before this migration. The critic, recall and
--               get_constitution read only this scope.
--   operating   EOC-001: how agents behave in sessions. Confirming one takes
--               authority over the `operating` domain, as confirming an
--               experience principle takes authority over `constitution`.
--
-- An article also carries the edition of EOC-001 it was written for ("1.0").
-- GET /api/v1/constitution/operating serves the confirmed articles as one
-- text, with the highest edition among them and the sha256 of that text.

ALTER TABLE constitution_principle
    ADD COLUMN scope VARCHAR(32) NOT NULL DEFAULT 'experience';
ALTER TABLE constitution_principle
    ADD CONSTRAINT ck_constitution_principle_scope CHECK (scope IN ('experience', 'operating'));

COMMENT ON COLUMN constitution_principle.scope IS
    'Which constitution the principle belongs to: experience (ISC Experience Constitution) or operating (EOC-001). Fixed for the life of the principle.';

ALTER TABLE constitution_version ADD COLUMN edition VARCHAR(16);
ALTER TABLE constitution_version
    ADD CONSTRAINT ck_constitution_edition CHECK (edition IS NULL OR edition ~ '^[0-9]{1,4}\.[0-9]{1,4}$');

COMMENT ON COLUMN constitution_version.edition IS
    'The edition of the constitution document this version was written for, e.g. 1.0. Required for operating principles; null for experience principles.';
