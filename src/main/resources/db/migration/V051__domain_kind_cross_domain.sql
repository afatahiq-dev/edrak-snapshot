-- A third kind of governed domain (Architecture Direction v1.0, decision 1).
--
-- V019 restricted the kind to BUSINESS or SYSTEM. A cross-domain authority
-- scope is neither: it is where an experience that belongs to no business
-- area — delivery, identity, notification — is confirmed, because domain
-- codes exist to decide whose signature counts and such an experience had
-- nowhere to get one.
--
-- It is an authority scope and not a sixth business domain: nothing here
-- touches the frozen ontology, and the kind is what keeps semantic
-- applicability and governance authority separable while one registry holds
-- both.
ALTER TABLE knowledge_domain_version DROP CONSTRAINT IF EXISTS ck_domain_kind;
ALTER TABLE knowledge_domain_version
    ADD CONSTRAINT ck_domain_kind CHECK (kind IN ('BUSINESS', 'SYSTEM', 'CROSS_DOMAIN'));
