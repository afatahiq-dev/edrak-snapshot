-- ADR-029: system knowledge about EdrakQi is not institutional business
-- knowledge, and must be separable at every layer it touches. The first
-- separation is by domain: a governed domain now says what kind of knowledge it
-- holds. BUSINESS is what every domain has been until now. SYSTEM is a domain
-- whose objects describe EdrakQi (or another system) rather than the
-- enterprise's business, confirmed by technical authority, and excluded from a
-- business question's recall unless the question names the domain.
ALTER TABLE knowledge_domain_version
    ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT 'BUSINESS';
ALTER TABLE knowledge_domain_version
    ADD CONSTRAINT ck_domain_kind CHECK (kind IN ('BUSINESS', 'SYSTEM'));
