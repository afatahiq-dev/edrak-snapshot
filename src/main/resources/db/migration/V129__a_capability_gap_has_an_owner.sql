-- ADR-086: a capability gap becomes ISC's demand, with an owner.
--
-- A journey step with no capability is declared a gap (gap.<step>), and until
-- now that was all: readiness passed it, the capabilities facet counted it as
-- covered, and the hand-over told the builder the gaps were "yours to build or
-- acquire". Nobody in ISC was asked, and nobody owned the missing part.
--
-- Now EdrakQi files each declared gap as an object of its own, once per
-- experience and step: OPEN when the journey is proposed; ACCEPTED when a
-- person names who closes it (ISC builds it, ISC acquires it, or the builder
-- builds it), with the owner function and, optionally, a date; RESOLVED when it
-- is linked to a confirmed capability; DECLINED when ISC will not provide it
-- and the experience has to change. WITHDRAWN when a later journey no longer
-- declares it while it was still open.

create sequence capability_gap_public_id_seq start 1;

create table capability_gap (
    id                     uuid          primary key,
    public_id              varchar(32)   not null,
    experience_id          uuid          not null references experience (id),
    experience_public_id   varchar(32)   not null,
    -- The step of the journey, and the reference it carried (gap.<step> or the id it named).
    step_key               varchar(128)  not null,
    capability_ref         varchar(160)  not null,
    -- The journey that last declared it.
    assembly_public_id     varchar(32),
    assembly_version       bigint,
    -- What is missing, from the step's own words (its action and what it brings about).
    missing                text          not null,
    classification         varchar(32)   not null,
    state                  varchar(16)   not null,
    route                  varchar(16),
    owner_function         varchar(64),
    due_on                 date,
    decided_by             varchar(160),
    decided_at             timestamptz,
    decision_reason        text,
    resolved_capability_id uuid          references capability_reference (id),
    resolved_by            varchar(160),
    resolved_at            timestamptz,
    raised_by              varchar(160)  not null,
    created_at             timestamptz   not null,
    updated_at             timestamptz   not null,
    record_version         bigint        not null default 0,
    constraint ux_capability_gap_public_id unique (public_id),
    -- One gap per experience and step: a journey proposed again carries it over.
    constraint ux_capability_gap_step unique (experience_id, step_key),
    constraint ck_capability_gap_state check (state in ('OPEN', 'ACCEPTED', 'RESOLVED', 'DECLINED', 'WITHDRAWN')),
    constraint ck_capability_gap_route check (route is null or route in ('ISC_BUILDS', 'ISC_ACQUIRES', 'BUILDER_BUILDS')),
    -- Accepted means someone owns it: a route and an owner function, decided by a person.
    constraint ck_capability_gap_owned check (state not in ('ACCEPTED', 'RESOLVED')
        or (route is not null and owner_function is not null and decided_by is not null)),
    constraint ck_capability_gap_resolved check (state <> 'RESOLVED'
        or (resolved_capability_id is not null and resolved_by is not null and resolved_at is not null))
);

create index ix_capability_gap_experience on capability_gap (experience_public_id);
create index ix_capability_gap_state on capability_gap (state);

comment on table capability_gap is
    'A declared capability gap as ISC demand (ADR-086): OPEN until a person names its route and owner; feasibility passes only an owned gap.';
