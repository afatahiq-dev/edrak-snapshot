-- Edrak V136: the manufacturing engine (ADR-093; owner, 31 October 2026: "I want EdrakQi and its peripherals to be an
-- engine, not to have hiccups everywhere" — "go ahead with ADR-093, I'll be the expert for now").
--
-- A confirmed experience used to stop where the console left it: nothing drafted its journey, filed its gaps or said
-- what it waited on and for whom, and every missing facet landed on the owner as a blank question. Three records make
-- the line an engine, and none of them confirms anything:
--
--   * area_expert: the person (or people) named expert for an area — the one EdrakQi brings Helix's drafts to. Named
--     by whoever may validate in the area, or by root (the Knowledge Office); never by an agent, never by themselves
--     alone without that authority. One live naming per person and area; a removal closes it.
--   * manufacturing_task: one per experience and blocker (FACET:<code>, OUTCOME_METRIC, PRINCIPLES, PERSONAS,
--     ASSEMBLY, DECISIONS, TRANSACTION_PATTERN, GAP:<GAP-…>, CRITIC, GATE) the engine's sweep finds, with whom it
--     waits on, the drafts in front of them and since when. It closes itself (DONE) when the record no longer shows
--     the blocker; it is never a decision.
--   * manufacturing_ruling: what an expert did with a draft on the console — accepted, edited then accepted, wrote
--     their own, or rejected with a reason — and what it filed. The filing itself is the ordinary governed record
--     (knowledge, an outcome definition, an experience version), proposed and, where the person may validate in the
--     area, confirmed by them in the same act.
--
-- And Helix is asked, per experience, for the facets nothing on the record and no suggestion it already made fills
-- (FACET_DRAFT): once per experience version and facet set, within the automatic hourly allowance and the
-- classification ceiling, exactly as FACETS is asked in a conversation's background.

CREATE TABLE area_expert (
    id             uuid PRIMARY KEY,
    domain_code    varchar(64)  NOT NULL,
    person_sub     varchar(255) NOT NULL,
    person_name    varchar(255),
    reason         text         NOT NULL,
    named_by       varchar(255) NOT NULL,
    named_at       timestamptz  NOT NULL,
    removed_at     timestamptz,
    removed_by     varchar(255),
    removed_reason text,
    CONSTRAINT ck_area_expert_reason CHECK (btrim(reason) <> ''),
    CONSTRAINT ck_area_expert_removed CHECK ((removed_at IS NULL) = (removed_by IS NULL))
);

CREATE UNIQUE INDEX ux_area_expert_live ON area_expert (domain_code, person_sub) WHERE removed_at IS NULL;
CREATE INDEX ix_area_expert_person ON area_expert (person_sub) WHERE removed_at IS NULL;

CREATE SEQUENCE manufacturing_task_public_id_seq START 1;

CREATE TABLE manufacturing_task (
    id                  uuid PRIMARY KEY,
    public_id           varchar(32)  NOT NULL UNIQUE,
    experience_ref      varchar(32)  NOT NULL,
    experience_version  bigint       NOT NULL,
    blocker             varchar(120) NOT NULL,
    kind                varchar(32)  NOT NULL,
    subject             varchar(64),
    detail              text         NOT NULL,
    state               varchar(16)  NOT NULL,
    assignee_kind       varchar(32)  NOT NULL,
    assignees           text[]       NOT NULL DEFAULT '{}',
    domain_codes        text[]       NOT NULL DEFAULT '{}',
    classification      varchar(32)  NOT NULL,
    draft_refs          text[]       NOT NULL DEFAULT '{}',
    suggested           jsonb        NOT NULL DEFAULT '{}'::jsonb,
    since               timestamptz  NOT NULL,
    updated_at          timestamptz  NOT NULL,
    last_nudged_at      timestamptz,
    nudges              integer      NOT NULL DEFAULT 0,
    done_at             timestamptz,
    done_because        text,
    CONSTRAINT ck_manufacturing_task_public_id CHECK (public_id ~ '^MFT-[0-9]{8}$'),
    CONSTRAINT ck_manufacturing_task_experience CHECK (experience_ref ~ '^EXP-[0-9]{8}$'),
    CONSTRAINT ck_manufacturing_task_state CHECK (state IN ('OPEN', 'DRAFTED', 'WAITING', 'DONE')),
    CONSTRAINT ck_manufacturing_task_kind CHECK (kind IN ('FACET', 'OUTCOME_METRIC', 'PRINCIPLES', 'PERSONAS',
        'ASSEMBLY', 'DECISIONS', 'TRANSACTION_PATTERN', 'GAP', 'CRITIC', 'GATE')),
    CONSTRAINT ck_manufacturing_task_assignee CHECK (assignee_kind IN ('AREA_EXPERT', 'AUTHORITY', 'FUNCTION',
        'LABEEB', 'NAWAAR', 'EDRAKQI')),
    CONSTRAINT ck_manufacturing_task_classification CHECK (classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL',
        'RESTRICTED')),
    CONSTRAINT ck_manufacturing_task_suggested CHECK (jsonb_typeof(suggested) = 'object'),
    CONSTRAINT ck_manufacturing_task_done CHECK ((state = 'DONE') = (done_at IS NOT NULL))
);

-- One live task per experience and blocker: the sweep updates it in place and a blocker gone closes it.
CREATE UNIQUE INDEX ux_manufacturing_task_live ON manufacturing_task (experience_ref, blocker) WHERE state <> 'DONE';
CREATE INDEX ix_manufacturing_task_open ON manufacturing_task (state, since) WHERE state <> 'DONE';
CREATE INDEX ix_manufacturing_task_experience ON manufacturing_task (experience_ref, since DESC);

CREATE TABLE manufacturing_ruling (
    id               uuid PRIMARY KEY,
    task_id          uuid         NOT NULL REFERENCES manufacturing_task (id),
    task_public_id   varchar(32)  NOT NULL,
    experience_ref   varchar(32)  NOT NULL,
    blocker          varchar(120) NOT NULL,
    suggestion_ref   varchar(32),
    decision         varchar(16)  NOT NULL,
    reason           text,
    filed_ref        varchar(64),
    filed_version    bigint,
    confirmed        boolean      NOT NULL DEFAULT false,
    ruled_by         varchar(255) NOT NULL,
    ruled_at         timestamptz  NOT NULL,
    CONSTRAINT ck_manufacturing_ruling_decision CHECK (decision IN ('ACCEPTED', 'EDITED', 'OWN_WORDS', 'REJECTED')),
    CONSTRAINT ck_manufacturing_ruling_suggestion CHECK (suggestion_ref IS NULL OR suggestion_ref ~ '^SUG-[0-9]{8}$'),
    CONSTRAINT ck_manufacturing_ruling_rejected CHECK (decision <> 'REJECTED'
        OR (suggestion_ref IS NOT NULL AND reason IS NOT NULL AND btrim(reason) <> '' AND filed_ref IS NULL)),
    CONSTRAINT ck_manufacturing_ruling_filed CHECK (decision = 'REJECTED' OR filed_ref IS NOT NULL),
    CONSTRAINT ck_manufacturing_ruling_own_words CHECK ((decision = 'OWN_WORDS') = (suggestion_ref IS NULL))
);

CREATE INDEX ix_manufacturing_ruling_task ON manufacturing_ruling (task_id, ruled_at);
CREATE INDEX ix_manufacturing_ruling_suggestion ON manufacturing_ruling (suggestion_ref)
    WHERE suggestion_ref IS NOT NULL;

-- ---------------------------------------------------------------------------
-- FACET_DRAFT: the facets of a confirmed experience the engine asks Helix to draft, and, when they are missing, its
-- outcome metric and the principles it answers to. Asked by EdrakQi alone (AUTOMATIC), about an experience, once per
-- version and facet set — as FACETS, which a conversation's background asks.

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_kind;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_kind CHECK (
    kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'MANUFACTURE', 'TRANSACTION_PATTERNS', 'PAIN_WEIGHT', 'FACETS',
             'PAIN_RANK', 'FACET_DRAFT'));

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_subject;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_subject CHECK (
    (kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'TRANSACTION_PATTERNS') AND experience_id IS NOT NULL)
    OR (kind IN ('FACETS', 'FACET_DRAFT') AND experience_id IS NOT NULL
        AND input->>'facets' ~ '^[a-z-]+(,[a-z-]+)*$')
    OR (kind IN ('SIMILAR_EXPERIENCES', 'KNOWLEDGE', 'TRANSACTION_PATTERNS') AND experience_id IS NULL
        AND trigger = 'AUTOMATIC' AND area_code IS NOT NULL AND input->>'sessionRef' ~ '^SES-[0-9]{8}$')
    OR (kind = 'MANUFACTURE' AND area_code IS NOT NULL AND input IS NOT NULL)
    OR (kind = 'PAIN_WEIGHT' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'painRef' ~ '^PAIN-[0-9]{8}$' AND input->>'painVersion' ~ '^[0-9]+$'
        AND (input->>'basis' IS NULL OR input->>'basis' ~ '^(NEW|CONFIRMED|CATCHUP|DEMAND:[0-9]+)$'))
    OR (kind = 'PAIN_RANK' AND experience_id IS NULL AND area_code IS NOT NULL
        AND input->>'cohortHash' ~ '^[0-9a-f]{64}$' AND jsonb_typeof(input->'pains') = 'array'
        AND jsonb_array_length(input->'pains') BETWEEN 2 AND 10));

ALTER TABLE enrichment_request DROP CONSTRAINT ck_enrichment_facets_automatic;
ALTER TABLE enrichment_request ADD CONSTRAINT ck_enrichment_facets_automatic CHECK (
    kind NOT IN ('FACETS', 'FACET_DRAFT') OR trigger = 'AUTOMATIC');

DROP INDEX ux_enrichment_automatic_once;
CREATE UNIQUE INDEX ux_enrichment_automatic_once ON enrichment_request (experience_id, experience_version, kind)
    WHERE trigger = 'AUTOMATIC' AND retry_of IS NULL AND kind NOT IN ('FACETS', 'FACET_DRAFT')
        AND experience_id IS NOT NULL;
CREATE UNIQUE INDEX ux_enrichment_facet_draft_once ON enrichment_request (
    experience_id, experience_version, (input->>'facets'))
    WHERE kind = 'FACET_DRAFT' AND trigger = 'AUTOMATIC' AND retry_of IS NULL;
