-- Who decides what an agent IS (Architecture, 2026-10-02).
--
-- An agent's class decides what it may do. HUMAN_MEDIATED_AGENT is the only
-- class that may execute a governance decision (§7.5), so the class is the
-- guard standing between a conduit and a signature.
--
-- Until now nothing in EdrakQi decided it. The class arrived in the agent's own
-- identity envelope, and was checked against the credential's claim only when
-- the credential carried one; a credential silent on the matter left the
-- envelope's self-declaration standing. On staging that meant Labeeb ran as
-- ENTERPRISE_AGENT because its realm mapper said so, and the same token also
-- asserted function KNOWLEDGE_OFFICE — the one function holding a root grant
-- over every domain. No act of EdrakQi's established either.
--
-- §14 already refuses a self-asserted confirmation. This extends the same rule
-- one step earlier, to the identity the confirmation would rest on: an agent is
-- what EdrakQi's registry says it is, not what its token or its envelope says.
create table agent_role_assignment (
    id                uuid primary key,
    public_id         varchar(32)  not null unique,
    agent_id          varchar(160) not null,
    agent_class       varchar(32)  not null,
    -- Why this agent holds this class, in a sentence a reader who was not there
    -- can follow. An assignment of authority without a reason is an accident
    -- waiting to be inherited.
    reason            text         not null,
    assigned_by       varchar(160) not null,
    assigned_at       timestamptz  not null,
    revoked_by        varchar(160),
    revoked_at        timestamptz,
    revocation_reason text
);

-- One class at a time. An agent holding two classes at once would make "what is
-- this agent allowed to do" a question with two answers.
create unique index ux_agent_role_current on agent_role_assignment (agent_id) where revoked_at is null;
create index ix_agent_role_agent on agent_role_assignment (agent_id, assigned_at desc);

-- Adopt what each agent is already running as, rather than inventing a seed.
-- Derived from observed sessions so that every environment keeps exactly the
-- behaviour it had the moment before this migration ran: the decision moves to
-- EdrakQi, the answer does not change. An agent that has never opened a session
-- gets no assignment and must be assigned before it can.
insert into agent_role_assignment (id, public_id, agent_id, agent_class, reason, assigned_by, assigned_at)
select gen_random_uuid(),
       'ARL-' || lpad((row_number() over (order by s.agent_id))::text, 8, '0'),
       s.agent_id,
       s.agent_class,
       'Adopted by V054 from the class this agent was already running under when EdrakQi took over the decision. '
         || 'Not a judgement that the class is right — a record that it was in force, so it can be reviewed and changed deliberately.',
       'system@edrak',
       now()
from (select distinct on (agent_id) agent_id, agent_class
      from agent_session
      order by agent_id, opened_at desc) s;
