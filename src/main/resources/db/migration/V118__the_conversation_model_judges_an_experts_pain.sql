-- The conversation model judges which experts' pains a customer would
-- recognise (ADR-079 part 2; owner, 22 October 2026).
--
-- Word overlap could not tell: 66 of the 67 FMCG-distribution pains experts
-- brought are in English, the customers speak Iraqi Arabic, and everything
-- that cleared the overlap on production shared only function words. Now
-- EdrakQi asks its conversation model, once per topic of the conversation and
-- set of candidate pains, and again when the person has said four more
-- things. One row per judgement that came back in shape, append-only: the
-- latest for a (session, topic_version) is the one in force; every row says a
-- pain was judged relevant to this conversation, which is what a
-- corroboration of it answers to. A model that was down, slow or out of shape
-- writes nothing. Written only by ExpertPains. Numbered V118: V117 is the
-- conversation's topic.

create table expert_pain_judgement (
    id               uuid         not null,
    session_id       uuid         not null references agent_session (id) on delete cascade,
    topic_version    integer      not null,
    candidates_hash  varchar(64)  not null,
    candidates       integer      not null,
    human_turns      integer      not null,
    model            varchar(200),
    relevant         jsonb        not null default '[]'::jsonb,
    judged_at        timestamptz  not null,
    constraint pk_expert_pain_judgement primary key (id),
    constraint ck_expert_pain_judgement_topic check (topic_version >= 1),
    constraint ck_expert_pain_judgement_relevant check (jsonb_typeof(relevant) = 'array')
);

create index ix_expert_pain_judgement_session on expert_pain_judgement (session_id, topic_version, judged_at desc);

comment on table expert_pain_judgement is
  'Which experts'' pains the conversation model judged a customer would recognise, per topic of the conversation (ADR-079 part 2, 22 Oct 2026).';
