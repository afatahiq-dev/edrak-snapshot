-- ADR-068 (owner, 16 October 2026): a capability approves the readiness aspect
-- in its own field; where no capability of that class is bound, the named
-- fallback function (people) does. The knowledge version's own validation
-- record says who signed. This says which aspect of which experience the
-- signature was for, by which path, under which confirmed authority map — so
-- readiness can show who confirmed each aspect and the audit can be read back
-- without parsing detail maps.
--
-- Append-only: an aspect decision is never edited. A later decision about the
-- same aspect is a new row (a new knowledge version, confirmed or rejected).
CREATE TABLE aspect_confirmation (
    id                    UUID         PRIMARY KEY,
    knowledge_version_id  UUID         NOT NULL REFERENCES knowledge_version (id),
    knowledge_public_id   VARCHAR(32)  NOT NULL,
    knowledge_version     BIGINT       NOT NULL,
    facet_code            VARCHAR(64)  NOT NULL,
    experience_ref        VARCHAR(32)  NOT NULL,
    -- TAG: the version carries experience:<ref>; CITED: the experience cites it.
    bound_by              VARCHAR(16)  NOT NULL CHECK (bound_by IN ('TAG', 'CITED')),
    decision              VARCHAR(16)  NOT NULL CHECK (decision IN ('CONFIRMED', 'REJECTED')),
    confirmed_by_kind     VARCHAR(16)  NOT NULL CHECK (confirmed_by_kind IN ('CAPABILITY', 'FALLBACK')),
    capability_class      VARCHAR(64),
    -- The capability's registry id on the CAPABILITY path; null on FALLBACK.
    registry_id           VARCHAR(160),
    -- Who the validation record names: the registry id for a capability, the
    -- person's subject for the fallback.
    signatory_subject     VARCHAR(160) NOT NULL,
    signatory_function    VARCHAR(64),
    -- The authenticated principal that made the call.
    actor_subject         VARCHAR(160) NOT NULL,
    map_ref               VARCHAR(64),
    note                  TEXT,
    decided_at            TIMESTAMPTZ  NOT NULL,
    correlation_id        VARCHAR(64),
    CONSTRAINT ck_aspect_confirmation_registry
        CHECK ((confirmed_by_kind = 'CAPABILITY') = (registry_id IS NOT NULL))
);

CREATE INDEX ix_aspect_confirmation_experience_facet ON aspect_confirmation (experience_ref, facet_code);
CREATE INDEX ix_aspect_confirmation_knowledge ON aspect_confirmation (knowledge_public_id);
