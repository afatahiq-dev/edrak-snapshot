-- Edrak V015: make an episode's immutability a property of the data (CC-7).
--
-- Specification references:
--   section 6.1   episode — "observed deployment/execution against exact
--                 experience/assembly version"; outcome_measurement —
--                 "metric/result tied to episode"
--   section 22    M10: "runtime evidence creates proposed learning linked to
--                 exact experience/assembly version; no automatic truth
--                 promotion"
--   section 24    the learning loop these rows are the evidence for
--
-- ADR-013 decided that an episode is governed differently from everything else
-- in Edrak. A claim about the enterprise is proposed and confirmed; an episode
-- is an observation — it happened, at a time, to someone — and asking a
-- validator to attest to a fact they were not present for gains nothing and
-- loses something, because evidence that waits for approval is evidence nobody
-- sends. What replaces approval, in that ADR's own words, is "attribution and
-- immutability".
--
-- The attribution half is real: recorded_by and recorded_at are NOT NULL and an
-- audit row is written for every recording.
--
-- The immutability half was a claim in four places and enforced in none. It was
-- asserted in ADR-013, in the Episode Javadoc, in EpisodeService's Javadoc, and
-- in V010's own comment on this table ("Immutable, like the episode"). What
-- actually stood behind it was Hibernate's updatable = false, which only tells
-- Hibernate not to emit an UPDATE. It says nothing to a JPQL bulk update, a
-- native query, a psql session, a future repository method, or anything else
-- holding a connection. V013 demonstrated the point by deleting every
-- outcome_measurement row in the schema.
--
-- That matters here more than it would elsewhere. A learning cites episodes,
-- the citation is a foreign key, and the cited episode ids are inside the
-- learning's content hash basis precisely so the evidence cannot be swapped
-- under a confirmed claim. All of that guards the *link*. None of it guarded
-- the row at the other end: the episode a learning rests on could be edited to
-- say something else, and every integrity check in the system would still pass.
--
-- So the guarantee moves into the database, where it applies to whoever holds
-- the connection rather than to whoever remembered to use the repository.

CREATE OR REPLACE FUNCTION edrak_refuse_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION
        'Table % is append-only: an episode is an observation, and editing or '
        'deleting one would let the evidence move under a learning that cites '
        'it (ADR-013, ADR-021). Record a correcting observation instead.',
        TG_TABLE_NAME
        USING ERRCODE = 'restrict_violation';
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION edrak_refuse_mutation() IS
    'Refuses UPDATE and DELETE on append-only evidence tables (CC-7, ADR-021).';

CREATE TRIGGER trg_episode_append_only
    BEFORE UPDATE OR DELETE ON episode
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation();

CREATE TRIGGER trg_outcome_measurement_append_only
    BEFORE UPDATE OR DELETE ON outcome_measurement
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation();

-- A note for whoever needs to remove episodes one day, because someone will.
--
-- Retention is a real requirement and this trigger will block it. That is the
-- intended behaviour: purging observed evidence should be a deliberate,
-- reviewed act with a migration behind it, not something a stray DELETE can do
-- during an incident. A migration that genuinely needs to remove episodes
-- disables the trigger for the duration:
--
--     ALTER TABLE episode DISABLE TRIGGER trg_episode_append_only;
--     -- ... the deliberate change, with its reasoning written down ...
--     ALTER TABLE episode ENABLE TRIGGER trg_episode_append_only;
--
-- Note that any learning citing an episode holds a foreign key to it, so a
-- purge must decide what happens to the learnings that rest on what it removes.
-- There is no correct default for that, which is the other reason this is not
-- automatic.
