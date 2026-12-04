-- ADR-049 amendment 2 (owner, 24 October 2026): one person across channels.
-- A person's WhatsApp number is linked to their identity-provider account and
-- kept only as a keyed hash; a person reached through Labeeb or Nawaar without
-- an account may be granted one by a person, and activates it by a single-use
-- link. Numbered V123: V122 is the highest on main and in production.

-- A channel handle (a WhatsApp number) linked to a person (the IdP's sub).
create table person_channel_link (
    id              uuid primary key,
    person_sub      varchar(160) not null,
    person_name     varchar(200),
    function_code   varchar(64),
    clearance       varchar(32),
    channel         varchar(32)  not null,
    handle_hmac     varchar(64)  not null,
    handle_hint     varchar(8)   not null,
    linked_via      varchar(32)  not null,
    agent_id        varchar(200),
    linked_at       timestamptz  not null,
    refreshed_at    timestamptz,
    revoked_at      timestamptz,
    revoked_by      varchar(160),
    constraint ck_person_channel_link_channel check (channel in ('WHATSAPP')),
    constraint ck_person_channel_link_via check (linked_via in ('CODE', 'ACCESS_GRANTED'))
);
-- One live link per handle; a person may link several handles.
create unique index ux_person_channel_link_live on person_channel_link (channel, handle_hmac) where revoked_at is null;
create index ix_person_channel_link_person on person_channel_link (person_sub) where revoked_at is null;

-- A 6-digit code the signed-in person asked for, to be sent through the channel.
create table person_link_code (
    id              uuid primary key,
    person_sub      varchar(160) not null,
    person_name     varchar(200),
    function_code   varchar(64),
    clearance       varchar(32),
    code_hash       varchar(64)  not null,
    created_at      timestamptz  not null,
    expires_at      timestamptz  not null,
    used_at         timestamptz,
    attempts        integer      not null default 0
);
create index ix_person_link_code_live on person_link_code (code_hash) where used_at is null;

-- Access to EdrakQi asked for by an agent on behalf of the person it talks to.
create table access_request (
    id                     uuid primary key,
    public_id              varchar(32)  not null unique,
    state                  varchar(16)  not null,
    channel                varchar(32)  not null,
    handle_hmac            varchar(64)  not null,
    handle_hint            varchar(8)   not null,
    display_name           varchar(200) not null,
    reason                 text,
    requested_by_agent     varchar(200) not null,
    agent_class            varchar(64),
    session_public_id      varchar(32),
    created_at             timestamptz  not null,
    decided_by             varchar(160),
    decided_at             timestamptz,
    decision_reason        text,
    username               varchar(160),
    function_code          varchar(64),
    clearance              varchar(32),
    idp_user_id            varchar(160),
    activation_hash        varchar(64),
    activation_expires_at  timestamptz,
    activated_at           timestamptz,
    constraint ck_access_request_state check (state in ('PROPOSED', 'APPROVED', 'DECLINED', 'ACTIVATED')),
    constraint ck_access_request_channel check (channel in ('WHATSAPP'))
);
create index ix_access_request_state on access_request (state);
create index ix_access_request_activation on access_request (activation_hash) where activation_hash is not null;
create sequence access_request_seq;
