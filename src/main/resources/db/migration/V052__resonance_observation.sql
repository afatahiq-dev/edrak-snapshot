-- The WNN-inspired shadow scorer's evidence table (Architect Team, 2026-10-01).
--
-- Nothing here participates in retrieval. One row per candidate per observed
-- turn, recording what production decided and what the geometric field
-- measured, so the two can be compared on real incidents rather than on a
-- benchmark. The measures are stored SEPARATELY and are never combined into a
-- score: the WNN result that motivates this is that direction and radius carry
-- different information, and a column holding their blend would throw away the
-- thing being tested.
create table resonance_observation (
    id                      uuid primary key,
    observed_at             timestamptz not null,
    -- what was being asked, and in which conversation
    session_public_id       varchar(32)  not null,
    turn_ref                varchar(160) not null,
    candidate_public_id     varchar(32)  not null,
    candidate_version       bigint,
    candidate_rank          int          not null,
    -- what production did with it, so the comparison needs no second run
    production_cosine       double precision,
    production_blended      double precision,
    production_raised       boolean      not null,
    -- the field, kept apart
    purpose_direction       double precision,
    trajectory_direction    double precision,
    trajectory_median       double precision,
    trajectory_collapsed    double precision,
    stimulus_displacement   double precision,
    -- Measured redundant on 1 October and kept anyway, because the evidence
    -- that a measure says nothing is worth as much as the evidence that one
    -- does. In a normalised space ||E-P||^2 = 2 - 2cos(P,E) exactly (checked to
    -- 3.6e-9 against the live plane), so these two restate purpose_direction.
    experience_radius       double precision,
    session_radius          double precision,
    radius_ratio            double precision,
    -- Structure that is NOT the query angle: how crowded the candidate's own
    -- region of the plane is. Measured correlation with cos(Q,E) on the Gainz
    -- turn: r = -0.027. A match to an object in a dense neighbourhood is weak
    -- evidence; the Gainz false positive sat in the second-densest region of
    -- the whole plane.
    neighbourhood_density   double precision,
    turns_considered        int          not null,
    -- which perception produced the vectors; a measurement under one profile
    -- says nothing about another
    projection_identity     varchar(256) not null,
    field_version           varchar(64)  not null
);

create index ix_resonance_session on resonance_observation (session_public_id, observed_at);
create index ix_resonance_candidate on resonance_observation (candidate_public_id);
create index ix_resonance_turn on resonance_observation (turn_ref);
