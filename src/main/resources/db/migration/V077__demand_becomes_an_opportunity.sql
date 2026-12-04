-- BAIP-001 PR-D (B12, B7; ADR-057): from demand to business, and Helix inside
-- a directed session.
--
-- PENDING ARCHITECTURE D-9. BAIP-001 §19 asks Architecture whether the
-- opportunity (OPP-) is a new canonical object between a confirmed demanded
-- experience and a build request (BLD-). Until it rules, an opportunity is
-- carried in this small table with its lifecycle, as the build contract
-- prefers: it is working state EdrakQi keeps about a demand, not canonical
-- truth. It has no versions, no confirmation and no projection. Promoting it
-- later is a rename and a versioning, not a redesign.
--
-- Lifecycle (§12A.2):
--   CANDIDATE -> QUALIFIED -> OFFERED -> TAKEN_UP -> BUILD_REQUESTED -> BUILT
--   or DECLINED / WITHDRAWN.
-- CANDIDATE is EdrakQi's deterministic rule (a confirmed pain, a challenge
-- tagged to an ECD-001 facet, and EDRAK_OPPORTUNITY_MIN_EXPERTS experts from
-- separate sealed directed sessions). QUALIFIED and WITHDRAWN are a person's
-- acts. OFFERED is EdrakQi's delivery of an OPPORTUNITY_OFFERED intervention
-- into Labeeb's sessions, like a build request (ELCP-001 §6A, ECD-001 §4).
-- TAKEN_UP and DECLINED are Labeeb's, recorded with the customer's words.
-- BUILD_REQUESTED follows the person's hand-off (BLD-); BUILT follows the build.

CREATE SEQUENCE opportunity_public_id_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE opportunity (
    id                     UUID          PRIMARY KEY,
    public_id              VARCHAR(32)   NOT NULL,
    state                  VARCHAR(20)   NOT NULL,
    -- The demanded experience, by identity and by the version the rule was
    -- decided on; experiences folded in from other domains (§12A.3 "across
    -- domains") are named in folded_experiences, never duplicated.
    experience_id          UUID          NOT NULL REFERENCES experience (id),
    experience_public_id   VARCHAR(32)   NOT NULL,
    experience_version     BIGINT        NOT NULL,
    folded_experiences     TEXT[]        NOT NULL DEFAULT '{}',
    domain_code            VARCHAR(64)   NOT NULL,
    areas                  TEXT[]        NOT NULL DEFAULT '{}',
    cross_domain           BOOLEAN       NOT NULL DEFAULT FALSE,
    cross_domain_scope     VARCHAR(64),
    component              TEXT,
    -- What the wire shows (§12A.2), refreshed by every evaluation until the
    -- opportunity is offered, then kept as it was offered.
    pain                   JSONB         NOT NULL DEFAULT '{}'::jsonb,
    challenges             JSONB         NOT NULL DEFAULT '[]'::jsonb,
    demand                 JSONB         NOT NULL DEFAULT '{}'::jsonb,
    completeness           JSONB         NOT NULL DEFAULT '{}'::jsonb,
    rule                   JSONB         NOT NULL DEFAULT '{}'::jsonb,
    outside_suggestions    TEXT[]        NOT NULL DEFAULT '{}',
    sessions               TEXT[]        NOT NULL DEFAULT '{}',
    objectives             TEXT[]        NOT NULL DEFAULT '{}',
    captured_by            VARCHAR(160),
    created_at             TIMESTAMPTZ   NOT NULL,
    updated_at             TIMESTAMPTZ   NOT NULL,
    qualified_by           VARCHAR(160),
    qualified_function     VARCHAR(64),
    qualified_at           TIMESTAMPTZ,
    qualify_note           TEXT,
    addressed_to           VARCHAR(160),
    delivered_sessions     TEXT[]        NOT NULL DEFAULT '{}',
    offered_at             TIMESTAMPTZ,
    acknowledged_by        VARCHAR(160),
    acknowledged_at        TIMESTAMPTZ,
    -- Labeeb's word, with the customer's words from its own sessions.
    take_up                JSONB,
    taken_up_at            TIMESTAMPTZ,
    declined_by            VARCHAR(160),
    declined_at            TIMESTAMPTZ,
    decline_reason         TEXT,
    withdrawn_by           VARCHAR(160),
    withdrawn_at           TIMESTAMPTZ,
    withdraw_reason        TEXT,
    build_request          VARCHAR(32),
    build_requested_at     TIMESTAMPTZ,
    built_by               VARCHAR(160),
    built_at               TIMESTAMPTZ,
    built_note             TEXT,
    -- "What became of it" (§12A.2 BUILT): which Nawaar session was told of
    -- which state, so each change is told once, in the next session in the area.
    told                   JSONB         NOT NULL DEFAULT '{}'::jsonb,
    record_version         BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT ux_opportunity_public_id UNIQUE (public_id),
    CONSTRAINT ck_opportunity_public_id CHECK (public_id ~ '^OPP-[0-9]{8}$'),
    CONSTRAINT ck_opportunity_state CHECK (state IN ('CANDIDATE', 'QUALIFIED', 'OFFERED', 'TAKEN_UP',
        'BUILD_REQUESTED', 'BUILT', 'DECLINED', 'WITHDRAWN')),
    CONSTRAINT ck_opportunity_qualified CHECK (state IN ('CANDIDATE', 'WITHDRAWN') OR qualified_at IS NOT NULL),
    CONSTRAINT ck_opportunity_declined CHECK (state <> 'DECLINED' OR (declined_at IS NOT NULL AND decline_reason IS NOT NULL)),
    CONSTRAINT ck_opportunity_withdrawn CHECK (state <> 'WITHDRAWN' OR (withdrawn_at IS NOT NULL AND withdraw_reason IS NOT NULL)),
    CONSTRAINT ck_opportunity_cross_domain CHECK (NOT cross_domain OR state IN ('CANDIDATE', 'WITHDRAWN')
        OR cross_domain_scope IS NOT NULL)
);

-- One opportunity per demanded experience at a time: a new one only after the
-- last ended (declined or withdrawn).
CREATE UNIQUE INDEX ux_opportunity_experience_open ON opportunity (experience_id)
    WHERE state NOT IN ('DECLINED', 'WITHDRAWN');
CREATE INDEX ix_opportunity_state ON opportunity (state, updated_at DESC);
CREATE INDEX ix_opportunity_domain ON opportunity (domain_code);

-- Demand is counted by expert, not by session (D-10: "2 experts from separate
-- sealed sessions"). A business agent may name the expert by a key of its own
-- (a pseudonym; never a name, EOC-001 art. 10) when it opens the session; a
-- session without one counts as its own expert.
ALTER TABLE directed_session ADD COLUMN expert_key VARCHAR(160);
