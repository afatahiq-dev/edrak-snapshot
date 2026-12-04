-- ADR-085 (owner, 26 October 2026): "Add a person" in the console. A holder of
-- edrak.admin, or a Knowledge Office validator, gives someone access directly,
-- with no agent asking first. The grant is kept in access_request beside the
-- ones Labeeb and Nawaar asked for, on the channel CONSOLE: no agent, no
-- WhatsApp identifier, the same single-use activation link. Numbered V127:
-- V126 is the highest on main and in production.

alter table access_request drop constraint ck_access_request_channel;
alter table access_request add constraint ck_access_request_channel check (channel in ('WHATSAPP', 'CONSOLE'));

-- A person added in the console has no agent's identifier and no agent that asked.
alter table access_request alter column handle_hmac drop not null;
alter table access_request alter column handle_hint drop not null;
alter table access_request alter column requested_by_agent drop not null;
alter table access_request add constraint ck_access_request_whatsapp_has_handle
    check (channel <> 'WHATSAPP' or (handle_hmac is not null and handle_hint is not null and requested_by_agent is not null));

-- Who they are to whoever reads the list, and whether they were given the validator role.
alter table access_request add column email varchar(254);
alter table access_request add column may_confirm boolean not null default false;
