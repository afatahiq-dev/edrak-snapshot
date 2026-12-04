-- ADR-107 stage 1 follow-up: a composition's public prefix is CPS-, not CMP-. CMP- has been the capability
-- compatibility record's since V014 (as ADR-059 found for the component, held as COMP-). V181 named CMP- by mistake;
-- no composition had been written when this was corrected (the switches were off), so only the rules change.

ALTER TABLE experience_version DROP CONSTRAINT ck_experience_origin_ref;
ALTER TABLE experience_version ADD CONSTRAINT ck_experience_origin_ref CHECK (
    origin IS NULL
    OR (origin = 'EXTERNAL_AGENT' AND origin_ref ~ '^ENR-[0-9]{8}$')
    OR (origin = 'SYSTEM' AND origin_ref ~ '^NEG-[0-9]{8}$' AND confidence IS NULL)
    OR (origin = 'COMPOSED' AND origin_ref ~ '^CPS-[0-9]{8}$' AND confidence IS NULL));

ALTER TABLE assembly_version DROP CONSTRAINT ck_assembly_origin;
ALTER TABLE assembly_version ADD CONSTRAINT ck_assembly_origin CHECK (
    (origin IS NULL AND origin_ref IS NULL)
    OR (origin = 'COMPOSED' AND origin_ref ~ '^CPS-[0-9]{8}$'));

ALTER TABLE experience_composition DROP CONSTRAINT ck_experience_composition_public_id;
ALTER TABLE experience_composition ADD CONSTRAINT ck_experience_composition_public_id CHECK (
    public_id ~ '^CPS-[0-9]{8}$');
