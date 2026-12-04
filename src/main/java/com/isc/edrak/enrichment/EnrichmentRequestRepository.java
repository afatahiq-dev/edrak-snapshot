package com.isc.edrak.enrichment;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EnrichmentRequestRepository extends JpaRepository<EnrichmentRequest, UUID> {

    List<EnrichmentRequest> findByExperienceIdOrderByRequestedAtDesc(UUID experienceId);

    Optional<EnrichmentRequest> findByPublicId(String publicId);

    /** Open requests, oldest first: what a restart finds. */
    List<EnrichmentRequest> findByStatusInOrderByRequestedAtAsc(Collection<EnrichmentStatus> statuses);

    /** Whether an automatic request was ever made for this version and kind (the first, not a retry). */
    boolean existsByExperienceIdAndExperienceVersionAndKindAndTriggerAndRetryOfIsNull(
            UUID experienceId, Integer experienceVersion, EnrichmentKind kind, EnrichmentTrigger trigger);

    /** The automatic request made for this version and kind (the first, not a retry), if any: at most one (V072). */
    Optional<EnrichmentRequest> findFirstByExperienceIdAndExperienceVersionAndKindAndTriggerAndRetryOfIsNull(
            UUID experienceId, Integer experienceVersion, EnrichmentKind kind, EnrichmentTrigger trigger);

    boolean existsByRetryOf(UUID retryOf);

    /** The retry of a request, if it was asked again (at most one: V072). */
    Optional<EnrichmentRequest> findByRetryOf(UUID retryOf);

    /** The engine's draft of these facets of this experience version, as first asked (ADR-093, V136). */
    @Query(value = "select * from enrichment_request where kind = 'FACET_DRAFT' and trigger = 'AUTOMATIC' "
            + "and retry_of is null and experience_id = :experience and experience_version = :version "
            + "and input->>'facets' = :facets limit 1", nativeQuery = true)
    Optional<EnrichmentRequest> automaticFacetDraft(@Param("experience") UUID experienceId,
                                                    @Param("version") Integer version, @Param("facets") String facets);

    /**
     * Whether a pain version was ever weighed automatically on this basis (the first request, not a retry); V091,
     * V133. A request recorded before V133 has no basis: NEW.
     */
    @Query(value = "select exists(select 1 from enrichment_request where kind = 'PAIN_WEIGHT' "
            + "and trigger = 'AUTOMATIC' and retry_of is null and input->>'painRef' = :ref "
            + "and input->>'painVersion' = :version and coalesce(input->>'basis', 'NEW') = :basis)",
            nativeQuery = true)
    boolean automaticPainWeightAsked(@Param("ref") String painRef, @Param("version") String version,
                                     @Param("basis") String basis);

    /**
     * The newest automatic weighing of a pain version on this basis, the first ask or a retry of it: what the catch-up
     * looks at before asking a failed one again (ADR-090).
     */
    @Query(value = "select * from enrichment_request where kind = 'PAIN_WEIGHT' and trigger = 'AUTOMATIC' "
            + "and input->>'painRef' = :ref and input->>'painVersion' = :version "
            + "and coalesce(input->>'basis', 'NEW') = :basis order by requested_at desc, public_id desc limit 1",
            nativeQuery = true)
    List<EnrichmentRequest> latestAutomaticPainWeight(@Param("ref") String painRef, @Param("version") String version,
                                                      @Param("basis") String basis);

    /** How many automatic weighings of a pain version on this basis were made, the first ask and its retries. */
    @Query(value = "select count(*) from enrichment_request where kind = 'PAIN_WEIGHT' and trigger = 'AUTOMATIC' "
            + "and input->>'painRef' = :ref and input->>'painVersion' = :version "
            + "and coalesce(input->>'basis', 'NEW') = :basis", nativeQuery = true)
    long automaticPainWeightAttempts(@Param("ref") String painRef, @Param("version") String version,
                                     @Param("basis") String basis);

    /**
     * Whether a pain, in any version, was weighed with the world view (ADR-090: {@code input->>'world'}) or is being
     * weighed now on any basis — and, with {@code waiting}, one waits for the allowance. {@code except} is the request
     * being decided.
     */
    @Query(value = "select exists(select 1 from enrichment_request r where r.kind = 'PAIN_WEIGHT' "
            + "and r.input->>'painRef' = :ref and r.id <> :except and (r.status in ('PENDING', 'RUNNING') "
            + "or (r.status = 'ANSWERED' and r.input->>'world' = 'true') "
            + "or (:waiting and r.status = 'FAILED' and r.failure = :limitReached and r.retry_of is null "
            + "and r.requested_at >= :since "
            + "and not exists (select 1 from enrichment_request x where x.retry_of = r.id))))", nativeQuery = true)
    boolean painWeightWithWorld(@Param("ref") String painRef, @Param("except") UUID except,
                                @Param("since") Instant since, @Param("waiting") boolean waiting,
                                @Param("limitReached") String limitReached);

    /** Whether a pain is being weighed now, on any basis — or, with {@code waiting}, waits for the allowance. */
    @Query(value = "select exists(select 1 from enrichment_request r where r.kind = 'PAIN_WEIGHT' "
            + "and r.input->>'painRef' = :ref and r.id <> :except and (r.status in ('PENDING', 'RUNNING') "
            + "or (:waiting and r.status = 'FAILED' and r.failure = :limitReached and r.retry_of is null "
            + "and r.requested_at >= :since "
            + "and not exists (select 1 from enrichment_request x where x.retry_of = r.id))))", nativeQuery = true)
    boolean painWeightUnderWay(@Param("ref") String painRef, @Param("except") UUID except,
                               @Param("since") Instant since, @Param("waiting") boolean waiting,
                               @Param("limitReached") String limitReached);

    /**
     * How many people had met the pain when it was last weighed, or is being (ADR-090; {@code input->>'people'}):
     * empty when it never was; "" for a weighing that did not count them (before V133).
     */
    @Query(value = "select coalesce(r.input->>'people', '') from enrichment_request r where r.kind = 'PAIN_WEIGHT' "
            + "and r.input->>'painRef' = :ref and r.status in ('PENDING', 'RUNNING', 'ANSWERED') "
            + "order by r.requested_at desc limit 1", nativeQuery = true)
    List<String> peopleWhenLastWeighed(@Param("ref") String painRef);

    /** Whether this cohort of competing pains was ever ranked automatically (the first request); V133. */
    @Query(value = "select exists(select 1 from enrichment_request where kind = 'PAIN_RANK' and trigger = 'AUTOMATIC' "
            + "and retry_of is null and input->>'cohortHash' = :hash)", nativeQuery = true)
    boolean automaticPainRankAsked(@Param("hash") String cohortHash);

    /** The newest automatic ranking of this cohort, the first ask or a retry of it (ADR-090). */
    @Query(value = "select * from enrichment_request where kind = 'PAIN_RANK' and trigger = 'AUTOMATIC' "
            + "and input->>'cohortHash' = :hash order by requested_at desc, public_id desc limit 1", nativeQuery = true)
    List<EnrichmentRequest> latestAutomaticPainRank(@Param("hash") String cohortHash);

    /**
     * Whether a pain, in any version, is being weighed or was weighed: a weighing PENDING, RUNNING or ANSWERED — and,
     * with {@code waiting}, one waiting for the allowance (FAILED {@code limitReached} since {@code since}, not asked
     * again yet). A pain is weighed once; a new wording of it is the same pain. {@code except} is the request being
     * decided.
     */
    @Query(value = "select exists(select 1 from enrichment_request r where r.kind = 'PAIN_WEIGHT' "
            + "and r.input->>'painRef' = :ref and r.id <> :except and (r.status in ('PENDING', 'RUNNING', 'ANSWERED') "
            + "or (:waiting and r.status = 'FAILED' and r.failure = :limitReached and r.retry_of is null "
            + "and r.requested_at >= :since "
            + "and not exists (select 1 from enrichment_request x where x.retry_of = r.id))))", nativeQuery = true)
    boolean painWeightStanding(@Param("ref") String painRef, @Param("except") UUID except,
                               @Param("since") Instant since, @Param("waiting") boolean waiting,
                               @Param("limitReached") String limitReached);

    /**
     * The statements of the other pains of an area weighed lately, for a near-identical pain not to be weighed again:
     * those ANSWERED since {@code since}, those PENDING or RUNNING now, and — with {@code waiting} — those that wait
     * for the allowance (FAILED {@code limitReached} since {@code since}, not asked again yet). {@code except} is the
     * request being decided, never its own likeness.
     */
    @Query(value = "select r.input->>'painRef' as ref, v.statement as statement from enrichment_request r "
            + "join pain p on p.public_id = r.input->>'painRef' "
            + "join pain_version v on v.pain_id = p.id and v.version = cast(r.input->>'painVersion' as bigint) "
            + "where r.kind = 'PAIN_WEIGHT' and r.area_code = :area and r.input->>'painRef' <> :ref "
            + "and r.id <> :except and ((r.status = 'ANSWERED' and r.finished_at >= :since) "
            + "or r.status in ('PENDING', 'RUNNING') "
            + "or (:waiting and r.status = 'FAILED' and r.failure = :limitReached and r.retry_of is null "
            + "and r.requested_at >= :since "
            + "and not exists (select 1 from enrichment_request x where x.retry_of = r.id))) "
            + "order by r.requested_at desc limit 500", nativeQuery = true)
    List<WeighedPain> painsWeighedLately(@Param("area") String areaCode, @Param("ref") String painRef,
                                         @Param("except") UUID except, @Param("since") Instant since,
                                         @Param("waiting") boolean waiting, @Param("limitReached") String limitReached);

    /** A pain weighed lately, by its words. */
    interface WeighedPain {
        String getRef();

        String getStatement();
    }

    /**
     * The weighings that wait for the allowance, oldest first: automatic, FAILED {@code limitReached} since
     * {@code since}, the first ask (not a retry) and not asked again yet.
     */
    @Query(value = "select * from enrichment_request r where r.kind = 'PAIN_WEIGHT' and r.trigger = 'AUTOMATIC' "
            + "and r.status = 'FAILED' and r.failure = :limitReached and r.retry_of is null and r.requested_at >= :since "
            + "and not exists (select 1 from enrichment_request x where x.retry_of = r.id) "
            + "order by r.requested_at, r.public_id", nativeQuery = true)
    List<EnrichmentRequest> painWeightsWaiting(@Param("since") Instant since,
                                               @Param("limitReached") String limitReached);

    /** Whether these facets of this experience version were ever asked about (the first request, not a retry); V114. */
    @Query(value = "select exists(select 1 from enrichment_request where kind = 'FACETS' and trigger = 'AUTOMATIC' "
            + "and retry_of is null and experience_id = :experience and experience_version = :version "
            + "and input->>'facets' = :facets)", nativeQuery = true)
    boolean automaticFacetsAsked(@Param("experience") UUID experienceId, @Param("version") Integer version,
                                 @Param("facets") String facets);

    /**
     * Whether the conversation itself (no experience) was ever asked this kind under this topic version: once per
     * conversation, kind and topic (V119, ADR-079). A request from before V119 names no topic: the opening one's.
     */
    @Query(value = "select exists(select 1 from enrichment_request where kind = :kind "
            + "and experience_id is null and trigger = 'AUTOMATIC' and retry_of is null "
            + "and input->>'sessionRef' = :session and coalesce(input->>'topicVersion', '1') = :version)",
            nativeQuery = true)
    boolean automaticTopicAsked(@Param("session") String sessionRef, @Param("kind") String kind,
                                @Param("version") String topicVersion);

    /**
     * Every automatic ask for Helix's definition of a persona version (PERSONA_DEFINITION, V169), the first and its
     * retries, newest first.
     */
    @Query(value = "select * from enrichment_request where kind = 'PERSONA_DEFINITION' and trigger = 'AUTOMATIC' "
            + "and input->>'personaCode' = :code and input->>'personaVersion' = :version "
            + "order by requested_at desc, public_id desc", nativeQuery = true)
    List<EnrichmentRequest> automaticPersonaDefinitions(@Param("code") String personaCode,
                                                        @Param("version") String personaVersion);

    /** Every weighing of a pain, newest first. */
    @Query(value = "select * from enrichment_request where kind = 'PAIN_WEIGHT' and input->>'painRef' = :ref "
            + "order by requested_at desc", nativeQuery = true)
    List<EnrichmentRequest> findPainWeights(@Param("ref") String painRef);

    /**
     * When the automatic requests of the last window were asked: what the hourly limit counts after a restart. Pains
     * weighed are not among them: they have an allowance of their own ({@link #painWeightsSince}).
     */
    @Query("select r.requestedAt from EnrichmentRequest r where r.trigger = :trigger and r.requestedAt >= :since "
            + "and r.status <> com.isc.edrak.enrichment.EnrichmentStatus.REFUSED "
            + "and r.kind <> com.isc.edrak.enrichment.EnrichmentKind.PAIN_WEIGHT "
            + "and r.kind <> com.isc.edrak.enrichment.EnrichmentKind.PAIN_RANK "
            + "and r.kind <> com.isc.edrak.enrichment.EnrichmentKind.PERSONA_DEFINITION "
            + "and r.kind <> com.isc.edrak.enrichment.EnrichmentKind.DOMAIN_DEFINITION "
            + "and r.kind <> com.isc.edrak.enrichment.EnrichmentKind.PAIN_LINK "
            + "and (r.failure is null or r.failure <> :limitReached)")
    List<Instant> automaticSince(@Param("trigger") EnrichmentTrigger trigger, @Param("since") Instant since,
                                 @Param("limitReached") String limitReached);

    /** When the pains of the last window were weighed automatically: what the pains' allowance counts after a restart. */
    @Query("select r.requestedAt from EnrichmentRequest r where r.trigger = com.isc.edrak.enrichment.EnrichmentTrigger.AUTOMATIC "
            + "and r.kind in (com.isc.edrak.enrichment.EnrichmentKind.PAIN_WEIGHT, "
            + "com.isc.edrak.enrichment.EnrichmentKind.PAIN_RANK) and r.requestedAt >= :since "
            + "and r.status <> com.isc.edrak.enrichment.EnrichmentStatus.REFUSED "
            + "and (r.failure is null or r.failure <> :limitReached)")
    List<Instant> painWeightsSince(@Param("since") Instant since, @Param("limitReached") String limitReached);

    /** Most recent first, optionally narrowed by status and trigger (an admin's view). */
    @Query("select r from EnrichmentRequest r where (:status is null or r.status = :status) "
            + "and (:trigger is null or r.trigger = :trigger) order by r.requestedAt desc")
    List<EnrichmentRequest> recent(@Param("status") EnrichmentStatus status,
                                   @Param("trigger") EnrichmentTrigger trigger, Pageable page);
}
