-- ADR-065: an open question goes to a conversation about its experience, and
-- an answer is accepted from the conversation it was put to.
--
-- SES-00000660 (10 October 2026): a conversation about a social takaful app,
-- opened with `merchant` among ten domains, was sent 47 open acquisition
-- requests across four unrelated experiences at open, answered four of the
-- advertising-space marketplace's requests with the takaful customer's words,
-- and lost a fifth answer to a requestId another conversation had used.
--
-- 1. acquisition_delivery: which request was put to which conversation, and on
--    what basis (TOUCHED, ORIGIN, NAMED, INTENT). Not backfilled: the deliveries
--    before this migration were the domain broadcasts ADR-065 retires.
create table acquisition_delivery (
    id                 uuid         primary key,
    request_public_id  varchar(32)  not null,
    for_cycle          varchar(32)  not null,
    session_public_id  varchar(32)  not null,
    session_subject    varchar(160) not null,
    basis              varchar(16)  not null,
    delivered_at       timestamptz  not null,
    constraint ux_acquisition_delivery unique (request_public_id, session_public_id)
);

create index ix_acquisition_delivery_session on acquisition_delivery (session_public_id);
create index ix_acquisition_delivery_subject on acquisition_delivery (request_public_id, session_subject);

-- 2. tool_invocation: a replay is the same call again — same conversation and
--    same content — not merely the same requestId. NULL on rows written before
--    this migration, which therefore can no longer be replayed (sameness cannot
--    be shown) and are refused with a sentence instead.
alter table tool_invocation
    add column session_public_id varchar(32),
    add column payload_hash      varchar(64);
