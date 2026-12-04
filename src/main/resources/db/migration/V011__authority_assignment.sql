-- Edrak V011: authority as canonical governed memory (CC-1).
--
-- Specification references:
--   section 2     "Authority beats similarity"
--   section 6.1   authority_assignment — the last canonical table of the list
--   section 6.2   who may move a governed object between states
--   section 17    audit coverage of admin acts
--
-- Until now the authority table lived in application.yml, which the Sprint 1
-- backlog explicitly framed as a first implementation. It worked, and it was
-- wrong in a way that matters for a governance system: who may confirm what was
-- deployment configuration. Nobody could ask when a function gained authority,
-- who granted it, or under what reason; changing it took a release and left no
-- record; and an authority that had lapsed looked exactly like one that never
-- existed.
--
-- Three things the configuration could not express, and this can:
--
--   1. Provenance. Every assignment names who granted it and why.
--   2. Time. Authority is often temporary — a secondment, cover for a leave,
--      a delegation for one quarter — and configuration has no way to say
--      "until March" other than someone remembering to edit it in March.
--   3. Revocation as history. A revoked assignment is not deleted; it is
--      closed, so a decision taken while it was live remains explicable.
--
-- Not proposed-and-confirmed, unlike knowledge. A grant is made *by* an
-- authority, so routing it through a second authority for confirmation would
-- be either ceremony or an infinite regress. What replaces confirmation is the
-- same thing that governs an episode: attribution, immutability of what was
-- granted, and a closing act rather than an edit.

CREATE SEQUENCE authority_public_id_seq START 1;

CREATE TABLE authority_assignment (
    id               UUID         PRIMARY KEY,
    public_id        VARCHAR(32)  NOT NULL,
    -- The business function this grants to, e.g. COMPLIANCE. Functions come
    -- from the enterprise identity provider; Edrak does not own them and does
    -- not invent them.
    function_code    VARCHAR(64)  NOT NULL,
    -- One domain per row, or '*' for the wildcard the knowledge office holds.
    -- A row per domain rather than an array so a single domain can be granted
    -- and revoked without rewriting a function's whole remit — the array form
    -- made every change a replacement, which is how the configuration lost the
    -- history in the first place.
    domain_code      VARCHAR(64)  NOT NULL,
    authority_level  INTEGER      NOT NULL,
    -- Why this function holds this. A grant without a reason cannot be
    -- reviewed later, only inherited.
    reason           TEXT         NOT NULL,
    granted_by       VARCHAR(160) NOT NULL,
    granted_at       TIMESTAMPTZ  NOT NULL,
    effective_from   DATE         NOT NULL,
    -- Null means open-ended. A date here is the authority lapsing on its own,
    -- which is what a secondment should do without anyone remembering.
    effective_to     DATE,
    revoked_by       VARCHAR(160),
    revoked_at       TIMESTAMPTZ,
    revocation_reason TEXT,
    record_version   BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT ux_authority_public_id UNIQUE (public_id),
    CONSTRAINT ck_authority_level CHECK (authority_level BETWEEN 0 AND 100),
    CONSTRAINT ck_authority_window CHECK (effective_to IS NULL OR effective_to >= effective_from),
    -- Revocation is one act: both fields or neither.
    CONSTRAINT ck_authority_revocation CHECK (
        (revoked_by IS NULL) = (revoked_at IS NULL))
);

-- One live grant per function and domain. A second would make the effective
-- authority level depend on row order, which is exactly the ambiguity a
-- governance table must not have.
CREATE UNIQUE INDEX ux_authority_live
    ON authority_assignment (function_code, domain_code)
    WHERE revoked_at IS NULL;

CREATE INDEX ix_authority_function ON authority_assignment (function_code)
    WHERE revoked_at IS NULL;

COMMENT ON TABLE authority_assignment IS
    'Section 6.1: who may validate which domains. Canonical and time-bounded; '
    'replaces the configuration-driven authority table of Sprint 1.';

-- ---------------------------------------------------------------------------
-- The bootstrap grant.
--
-- Authority has to start somewhere, and the honest place is here rather than
-- in a service that quietly trusts its own configuration. The knowledge office
-- holds the wildcard, which is what lets it grant everything else — including
-- the authority to grant.
--
-- Deployments that need a different root override it by revoking this row and
-- granting their own, which is a recorded act rather than an edit.
-- ---------------------------------------------------------------------------
INSERT INTO authority_assignment (
    id, public_id, function_code, domain_code, authority_level, reason,
    granted_by, granted_at, effective_from, record_version
) VALUES (
    'bbbbbbbb-bbbb-4bbb-8bbb-000000000001', 'AUT-00000001',
    'KNOWLEDGE_OFFICE', '*', 90,
    'Root grant. The knowledge office holds authority over every domain so that '
    'it can grant, review and revoke the authority of every other function.',
    'system@edrak', TIMESTAMPTZ '2026-01-01 00:00:00+00', DATE '2026-01-01', 0
);

SELECT setval('authority_public_id_seq', 1);
