-- A test session is discarded, not sealed.
--
-- On 19 October 2026 Nawaar's first live session (SES-00000886) closed and
-- waited for a seal. It was a test: "This is a test conversation", every agent
-- turn tagged "[TEST ...]". Sealing it would have made it a source, counted as
-- expert demand, citable by statements; the only other end was the seal lapsing,
-- which keeps it sealable for ever. The owner asked for the discard: a
-- validator's act that ends a conversation awaiting its seal without one.
--
-- A discarded session is CLOSED and never sealed. Its turns are kept, for the
-- audit, and nothing reads them as testimony again. These columns say who
-- discarded it, when, and why; the audit row says the same.
--
-- Numbered V111: production stands at V109 and V110 belongs to the unrecorded
-- words watermark.

alter table agent_session
    add column discarded_at   timestamptz,
    add column discarded_by   varchar(160),
    add column discard_reason text;

-- Discarded means CLOSED, unsealed, and said by someone for a reason.
alter table agent_session
    add constraint ck_agent_session_discarded check (
        discarded_at is null
        or (state = 'CLOSED' and sealed_artifact_id is null
            and discarded_by is not null and discard_reason is not null and length(btrim(discard_reason)) > 0));

comment on column agent_session.discarded_at is
  'When a validator discarded this conversation: closed without a seal, never a source (owner, 19 Oct 2026).';
