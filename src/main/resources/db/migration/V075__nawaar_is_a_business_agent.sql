-- Edrak V075: Nawaar is a business agent (BAIP-001 B11; decision D-11, the
-- owner, 14 October 2026; ADR-054).
--
-- The owner decided Nawaar's identity: its own Keycloak client `nawaar`, agent
-- class BUSINESS_AGENT, scopes edrak.read and edrak.propose, its own operator,
-- never shared with Labeeb. The realm script creates the client
-- (deploy/keycloak/realm-setup.sh). This records the class in EdrakQi's
-- register, because an agent is what the register says it is (V054): without
-- an assignment, Nawaar's first relationship_open would be refused.
--
-- Written only where no current assignment exists, so an environment where a
-- validator has already assigned Nawaar keeps what that person decided.
insert into agent_role_assignment (id, public_id, agent_id, agent_class, reason, assigned_by, assigned_at)
select gen_random_uuid(),
       'ARL-' || lpad(((select count(*) from agent_role_assignment) + 1)::text, 8, '0'),
       'nawaar',
       'BUSINESS_AGENT',
       'The owner''s decision D-11 of 14 October 2026 (BAIP-001 §19): Nawaar, the domain-aware agent that '
         || 'faces domain experts, is a BUSINESS_AGENT with its own client and operator, never shared with Labeeb.',
       'owner-decision-D-11',
       now()
where not exists (
    select 1 from agent_role_assignment where agent_id = 'nawaar' and revoked_at is null);
