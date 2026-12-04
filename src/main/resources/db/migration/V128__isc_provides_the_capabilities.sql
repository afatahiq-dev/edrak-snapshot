-- ADR-086 (owner, 17 October 2026): "everything is built on the capabilities
-- the enterprise (ISC) provides". The register had no way to say which
-- capabilities ISC provides: every row was filed by an announcer (Labeeb's
-- search_tools answers, 108 in production on 26 October), none was confirmed
-- by a person, and owner_function was null on all of them.
--
-- Two kinds now:
--   ISC     an enterprise capability ISC provides. A person proposes it with
--           its owner function; a person of that function (or the Knowledge
--           Office) confirms or retires it. PROPOSED -> CONFIRMED -> RETIRED.
--   BUILDER a building block a builder agent announced (Labeeb's tools).
--           ANNOUNCED by the announcer; a person may confirm it as a block an
--           experience step may rest on, or retire it.
--           ANNOUNCED -> CONFIRMED -> RETIRED.
--
-- Every row already filed is a builder's announcement, so it becomes BUILDER
-- and ANNOUNCED: still resolvable by the validator, never yet a guarantee.
-- Numbered V128: V127 is the highest on main and in production; V129 is the
-- capability gap (this track), V130 onward are other tracks'.

alter table capability_reference add column kind varchar(16) not null default 'BUILDER';
alter table capability_reference add column state varchar(16) not null default 'ANNOUNCED';
-- What it provides, in the proposer's words (ISC rows).
alter table capability_reference add column provides text;
alter table capability_reference add column confirmed_by varchar(160);
alter table capability_reference add column confirmed_at timestamptz;
alter table capability_reference add column retired_by varchar(160);
alter table capability_reference add column retired_at timestamptz;
-- The reason the last person gave, confirming or retiring it.
alter table capability_reference add column state_reason text;

alter table capability_reference add constraint ck_capability_kind check (kind in ('ISC', 'BUILDER'));
alter table capability_reference add constraint ck_capability_state
    check (state in ('PROPOSED', 'ANNOUNCED', 'CONFIRMED', 'RETIRED'));
-- An ISC capability is proposed by a person, never announced; a builder block is announced, never proposed.
alter table capability_reference add constraint ck_capability_kind_state
    check ((kind = 'ISC' and state <> 'ANNOUNCED') or (kind = 'BUILDER' and state <> 'PROPOSED'));
-- ISC provides it, so a function of ISC answers for it.
alter table capability_reference add constraint ck_capability_isc_owner
    check (kind <> 'ISC' or owner_function is not null);
alter table capability_reference add constraint ck_capability_confirmed
    check (state <> 'CONFIRMED' or (confirmed_by is not null and confirmed_at is not null));

create index ix_capability_kind_state on capability_reference (kind, state);

comment on column capability_reference.kind is
    'ISC: an enterprise capability ISC provides (a person proposes, a person confirms). BUILDER: a building block a builder agent announced.';
comment on column capability_reference.state is
    'ISC: PROPOSED, CONFIRMED, RETIRED. BUILDER: ANNOUNCED, CONFIRMED, RETIRED. Only a person moves a row to CONFIRMED or RETIRED (ADR-086).';
