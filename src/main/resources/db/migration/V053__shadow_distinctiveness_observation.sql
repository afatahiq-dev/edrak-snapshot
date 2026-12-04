-- The semantic-distinctiveness shadow measure's evidence table
-- (Architecture ruling R-A4-02, 2026-10-02).
--
-- Nothing here participates in retrieval, in ranking, or in any live decision.
-- One row per candidate per observed recall, recording what the live
-- answerability measure `semantic-contrast/1` decided and what a second,
-- corpus-relative statistic would have decided, so the two can be compared on
-- real traffic rather than on a benchmark. The shadow measure is RECORDED
-- ONLY; a read of this table is a read of evidence, never of a verdict.
--
-- What the shadow statistic is. `semantic-contrast/1` asks a question-local
-- question: does the best candidate stand out from the pool THIS query
-- returned? That pool is drawn by the query itself, so a query that pulls a
-- tight cluster of near-duplicates has a flat pool and no candidate can stand
-- out of it, however good. The shadow statistic asks instead how unusual the
-- candidate's similarity is against the background of pair similarities in the
-- corpus as a whole: the median and the 95th percentile of that background,
-- and where the candidate's own similarity falls in it. Corpus-relative, not
-- query-relative. The two numbers are kept in SEPARATE columns and are never
-- combined: the whole point of the shadow period is to learn whether they
-- carry different information, and a column holding their blend would throw
-- away the thing being measured.
--
-- WHAT THIS STATISTIC IS NOT. It is semantic distinctiveness measured against
-- a corpus background. It is NOT answerability, and it is NOT comprehension.
-- Distinctiveness says a candidate's nearness to the question is unusual for
-- this corpus; it does not say the candidate answers the question, and no
-- geometric measure can — reading is the faculty C1 introduces. The column
-- `shadow_answerability` is named for what it holds and nothing more: the
-- answerability verdict the shadow measure WOULD have produced had it been
-- live, recorded so that it can be set beside the verdict that actually was
-- live. Reading that column as a statement about comprehension, or the
-- statistic as a measure of it, is the confusion this comment exists to
-- prevent.
--
-- Two different silences, which must never be collapsed into one.
--   INSUFFICIENT_SAMPLE  (a `background_status` value) — there are not enough
--                        points, or not enough pairs among them, to
--                        characterise the plane. A statement about the
--                        MEASUREMENT: no background exists to compare against,
--                        so no distinctiveness claim is made either way.
--   INSUFFICIENT_KNOWLEDGE (a `current_answerability` / `shadow_answerability`
--                        value, from RecallResponse.Answerability) — a
--                        statement about the ENTERPRISE: the question was
--                        fully asked and ISC does not hold the answer. That is
--                        a correct result, not a gap in instrumentation.
-- An INSUFFICIENT_SAMPLE row says the shadow measure could not speak. An
-- INSUFFICIENT_KNOWLEDGE row says a measure spoke and the answer was no.
-- Counting the first as the second would read an unmeasured plane as
-- institutional ignorance.
create table shadow_distinctiveness_observation (
    id                                  uuid primary key,
    observed_at                         timestamptz  not null,
    -- the correlation ID EdrakQi propagates (section 19), so a row here can be
    -- joined to the recall, the model calls and the audit trail of the same turn
    correlation_id                      varchar(64),
    -- what was asked. Kept verbatim: a disagreement that cannot be re-read in
    -- the words that caused it is not evidence of anything.
    query                               text         not null,
    -- which perception produced the vectors. A measurement under one profile
    -- says nothing about another, and the shadow period may outlive a profile
    -- change; the compatibility identity additionally says whether the stored
    -- points this background was computed over are the same index at all.
    semantic_profile_id                 varchar(256) not null,
    projection_compatibility_id         varchar(256) not null,
    -- the candidate this row is about, as recall identified it
    candidate_id                        varchar(64)  not null,
    candidate_rank                      int          not null,
    candidate_similarity                double precision,
    -- the LIVE measure's inputs, exactly as `semantic-contrast/1` saw them: the
    -- query-local pool and the sigma it derived. Stored so the live verdict can
    -- be re-derived from the row without a second run.
    pool_size                           int          not null,
    pool_mean                           double precision,
    pool_std_dev                        double precision,
    query_contrast_sigma                double precision,
    -- the SHADOW measure's inputs: the corpus background, kept apart from the
    -- query-local statistics above. Null wherever `background_status` says the
    -- background could not be characterised — a null here is an honest absence
    -- and must not be read as a zero.
    background_corpus_size              int          not null,
    background_pair_count               int          not null,
    background_median                   double precision,
    background_p95                      double precision,
    background_percentile_of_candidate  double precision,
    -- whether the background was usable at all; INSUFFICIENT_SAMPLE here is a
    -- statement about the measurement, never about what the enterprise knows
    background_status                   varchar(32)  not null,
    -- the 2x2. `current_` is what production actually returned; `shadow_` is
    -- what the corpus-background measure would have returned; `agreement` is
    -- the pair, denormalised so the disagreement population — the entire
    -- reason this table exists — is one indexed predicate away.
    current_answerability               varchar(40)  not null,
    shadow_answerability                varchar(40)  not null,
    agreement                           varchar(16)  not null,
    -- Backfilled, deliberately nullable, and null for every row at insert: what
    -- a human later judged the truth of this case to be. Neither measure can
    -- supply it, and the shadow period cannot be adjudicated without it — a
    -- disagreement tells you the two measures differ, not which one was right.
    expected_answerability              varchar(40)
);

-- the shadow period is read as a window of time
create index ix_shadow_distinct_observed_at on shadow_distinctiveness_observation (observed_at);
-- the disagreement population: PASS_FAIL and FAIL_PASS are what gets reviewed
create index ix_shadow_distinct_agreement on shadow_distinctiveness_observation (agreement);
-- rows whose background could not be characterised must be separable from the
-- rest before any count over this table means anything
create index ix_shadow_distinct_background_status on shadow_distinctiveness_observation (background_status);
