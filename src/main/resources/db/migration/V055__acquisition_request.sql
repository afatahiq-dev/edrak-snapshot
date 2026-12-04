-- What EdrakQi has asked the enterprise to go and find (ruling B, 2026-09-16;
-- built 2026-10-02 on its stated default, P1 staging having been up since
-- 16 September).
--
-- EdrakQi manufactures and governs experiences; Labeeb is the enterprise, where
-- knowledge is ingested and operational data is collected. An experience is
-- whole when sixteen facets are covered (ECD-001), and EdrakQi can tell which
-- are not by reading its own records — no meaning is involved. What it could
-- not do until now is ADDRESS that gap: a gap reached whichever session
-- happened to touch the object, and was nobody's to close.
--
-- This table is the difference between a memory that notices gaps and one that
-- commissions their closing. Each row is a standing request, owned until
-- answered, addressed to the enterprise agent for its domain.
--
-- WHAT CLOSES A REQUEST IS A HUMAN CONFIRMATION, NEVER AN ANSWER. Labeeb's
-- proposal cites the request and moves it to PROPOSED; only the authority
-- confirming that proposal moves it to CLOSED. The asymmetry is the point:
-- EdrakQi commissions, the enterprise supplies, a person decides. An answer
-- that closed its own request would make the request a formality.
create table acquisition_request (
    id                   uuid primary key,
    public_id            varchar(32)  not null unique,
    state                varchar(16)  not null,     -- OPEN | PROPOSED | CLOSED | WITHDRAWN | EXPIRED
    -- what is missing, and for which experience cycle
    for_cycle            varchar(32)  not null,     -- EXP-… the experience this completes
    for_cycle_version    bigint,
    check_rule           varchar(64)  not null,     -- experience-cycle:<check> — which checklist row fired
    facet_code           varchar(64),               -- the ECD-001 facet, when that is the check
    domain_code          varchar(64)  not null,
    needed               text         not null,     -- in words a person can act on
    -- the terms on which an answer is acceptable
    acceptable_evidence  text[]       not null,     -- CONVERSATION | RECORD; DOCUMENT only after C1
    confirmed_by         varchar(64),               -- the function that will confirm, from the authority table
    due_by               date,
    -- the answer, when one comes
    proposed_public_id   varchar(32),               -- the proposal citing this request
    proposed_at          timestamptz,
    closed_at            timestamptz,
    closed_by            varchar(160),
    closure_reason       text,
    opened_at            timestamptz  not null,
    opened_by            varchar(160) not null
);

create sequence acquisition_request_public_id_seq start 1;

-- §6.2 materiality: one open request per cycle, object and check. Re-raised
-- only when the cycle or the object changes state, so a conversation is not
-- asked the same thing twice.
create unique index ux_acquisition_open on acquisition_request (for_cycle, check_rule, coalesce(facet_code, ''))
    where state in ('OPEN', 'PROPOSED');
create index ix_acquisition_state on acquisition_request (state, opened_at desc);
create index ix_acquisition_domain on acquisition_request (domain_code) where state in ('OPEN', 'PROPOSED');
create index ix_acquisition_proposal on acquisition_request (proposed_public_id) where proposed_public_id is not null;
