package com.isc.edrak.knowledge;

import com.isc.edrak.governance.LifecycleState;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface KnowledgeVersionRepository extends JpaRepository<KnowledgeVersion, UUID> {

    /*
     * open-in-view is off, so anything a caller reads after the transaction
     * closes must be fetched inside it. Responses always carry the owning
     * entry and the grounding references (section 16.2), so both are part of
     * every read path rather than a lazy surprise at serialisation time. The
     * artifact behind each fragment is included too: provenance is only useful
     * if it names the document, not just the span.
     */

    @EntityGraph(attributePaths = {"entry", "sourceRefs", "sourceRefs.artifact"})
    List<KnowledgeVersion> findByEntryIdOrderByVersionAsc(UUID entryId);

    /** Everything in one lifecycle state, used by the projection rebuild. */
    @EntityGraph(attributePaths = {"entry", "sourceRefs", "sourceRefs.artifact"})
    List<KnowledgeVersion> findByState(LifecycleState state);

    /**
     * The same set, carrying only the owning entry.
     *
     * <p>A board that lists what needs a person shows a title, a domain and a
     * public id; the provenance graph above costs a join over every fragment
     * and every artifact of every version, and none of it is shown. The board
     * is read before a conversation's turn is answered, so what it does not
     * show it does not fetch.
     */
    @Query("select v from KnowledgeVersion v join fetch v.entry where v.state = :state")
    List<KnowledgeVersion> findByStateWithEntry(@Param("state") LifecycleState state);

    @EntityGraph(attributePaths = {"entry", "sourceRefs", "sourceRefs.artifact"})
    Optional<KnowledgeVersion> findByEntryIdAndVersion(UUID entryId, long version);

    /** Every version an external suggestion's {@code ENR-} request proposed or a person built on it. */
    List<KnowledgeVersion> findByOriginRefOrderByCreatedAtAsc(String originRef);

    @EntityGraph(attributePaths = {"entry", "sourceRefs", "sourceRefs.artifact"})
    Optional<KnowledgeVersion> findByEntryIdAndState(UUID entryId, LifecycleState state);

    /** The newest version in a state that may hold several, such as PROPOSED. */
    @EntityGraph(attributePaths = {"entry", "sourceRefs", "sourceRefs.artifact"})
    Optional<KnowledgeVersion> findFirstByEntryIdAndStateOrderByVersionDesc(UUID entryId, LifecycleState state);

    /**
     * Every version of an entry in any of the given states, newest first.
     *
     * <p>Distinct from the singular lookup above, which is correct only for
     * CONFIRMED: the invariant permits one confirmed version per entry, but any
     * number of superseded ones. Recall asks for a set of states — CONFIRMED
     * alone by default, CONFIRMED and SUPERSEDED when the caller asks for
     * history — so it needs the plural query. Using the singular one there made
     * recall fail the moment an entry had been revised twice.
     */
    @EntityGraph(attributePaths = {"entry", "sourceRefs", "sourceRefs.artifact"})
    List<KnowledgeVersion> findByEntryIdAndStateInOrderByVersionDesc(
            UUID entryId, Collection<LifecycleState> states);

    @Query("select coalesce(max(v.version), 0) from KnowledgeVersion v where v.entry.id = :entryId")
    long highestVersion(@Param("entryId") UUID entryId);

    /**
     * Confirmed versions touching any of the given domains, used by ingestion
     * screening (section 8) to find what a new proposal might duplicate or
     * contradict. The overlap operator uses the GIN index on domain_codes.
     *
     * <p>Native, because array overlap has no JPQL equivalent, and therefore
     * without a fetch graph. The owning entry is loaded lazily, which is safe
     * here: screening runs inside its own transaction and never hands these
     * entities to a caller.
     */
    @Query(value = """
            select * from knowledge_version
            where state = 'CONFIRMED' and domain_codes && cast(:domains as text[])
            """, nativeQuery = true)
    List<KnowledgeVersion> findConfirmedByAnyDomain(@Param("domains") String[] domains);

    /**
     * Lexical search over the generated search vector (section 11, step 6).
     *
     * <p>Native, because {@code tsvector} has no JPQL equivalent. The query is
     * matched against both text-search configurations the column indexes, so an
     * English question reaches English-stemmed tokens and an Arabic one reaches
     * the raw tokens (section 25).
     *
     * <p>The query arrives already tokenised into an OR expression. That matters:
     * {@code plainto_tsquery} ANDs every term, so "merchant identity
     * verification" would only match text containing all three words and would
     * miss a rule that says identity must be "verified". Requiring every word
     * of a natural-language question to appear makes lexical recall useless for
     * questions, which is most of what recall receives. OR semantics with
     * {@code ts_rank} ordering lets partial matches through and lets the rank
     * decide how much they were worth.
     *
     * <p>{@code ts_rank} is normalised by document length (flag 1|32) so a long
     * policy does not outrank a short precise rule purely for containing more
     * words, and returns a value in [0,1] that the ranking model can weigh
     * against a cosine score.
     *
     * <p>Lifecycle and classification are filtered here rather than afterwards:
     * the same rule that applies to the semantic index applies to this one
     * (section 17).
     */
    @Query(value = """
            select v.id as version_id,
                   v.knowledge_id as knowledge_id,
                   v.version as version,
                   ts_rank(v.search_vector,
                           to_tsquery('english', :query)
                           || to_tsquery('simple', :query), 1|32) as rank
            from knowledge_version v
            where v.state = any(cast(:states as text[]))
              and v.classification = any(cast(:classifications as text[]))
              and (cast(:domains as text[]) is null
                   or array_length(cast(:domains as text[]), 1) is null
                   or v.domain_codes && cast(:domains as text[]))
              and v.search_vector @@ (to_tsquery('english', :query)
                                      || to_tsquery('simple', :query))
            order by rank desc
            limit :maxResults
            """, nativeQuery = true)
    List<LexicalMatch> searchLexically(@Param("query") String orQuery,
                                       @Param("states") String[] states,
                                       @Param("classifications") String[] classifications,
                                       @Param("domains") String[] domains,
                                       @Param("maxResults") int maxResults);

    /** Projection for {@link #searchLexically}. */
    interface LexicalMatch {
        UUID getVersionId();

        UUID getKnowledgeId();

        long getVersion();

        double getRank();
    }

    /**
     * The everything-browse (owner's ask, 10 Oct 2026): which versions, in any
     * of the given states and classifications, match the optional filters,
     * newest first, one page at a time.
     *
     * <p>Returns identifiers only; the page is then loaded with its fetch graph
     * by {@link #findWithGroundingByIdIn}. Every filter is always bound: an
     * empty string means "no filter", so the statement keeps one prepared
     * shape and Postgres never has to guess the type of an untyped null.
     * {@code :patterns} is one LIKE pattern per word, folded as a reader reads
     * it and LIKE-escaped with {@code !} (ADR-062); every word must be found in
     * the title, the content or the public id, each folded by
     * {@code edrak_fold} (V081). An empty array means no text filter.
     */
    @Query(value = """
            select v.id
            from knowledge_version v
            join knowledge_entry e on e.id = v.knowledge_id
            where v.state = any(cast(:states as text[]))
              and v.classification = any(cast(:classifications as text[]))
              and not exists (select 1 from unnest(cast(:patterns as text[])) as w(p)
                              where not (edrak_fold(v.title) like w.p escape '!'
                                         or edrak_fold(v.content) like w.p escape '!'
                                         or edrak_fold(e.public_id) like w.p escape '!'))
              and (:domain = '' or :domain = any(v.domain_codes))
              and (:proposedBy = '' or lower(v.created_by) = lower(:proposedBy))
            order by v.created_at desc, v.id desc
            limit :limit offset :offset
            """, nativeQuery = true)
    List<UUID> browse(@Param("states") String[] states,
                      @Param("classifications") String[] classifications,
                      @Param("patterns") String[] patterns,
                      @Param("domain") String domain,
                      @Param("proposedBy") String proposedBy,
                      @Param("limit") int limit,
                      @Param("offset") long offset);

    /** How many versions per state {@link #browse} would page through, under the same filters. */
    @Query(value = """
            select v.state as state, count(*) as total
            from knowledge_version v
            join knowledge_entry e on e.id = v.knowledge_id
            where v.state = any(cast(:states as text[]))
              and v.classification = any(cast(:classifications as text[]))
              and not exists (select 1 from unnest(cast(:patterns as text[])) as w(p)
                              where not (edrak_fold(v.title) like w.p escape '!'
                                         or edrak_fold(v.content) like w.p escape '!'
                                         or edrak_fold(e.public_id) like w.p escape '!'))
              and (:domain = '' or :domain = any(v.domain_codes))
              and (:proposedBy = '' or lower(v.created_by) = lower(:proposedBy))
            group by v.state
            """, nativeQuery = true)
    List<StateCount> countByState(@Param("states") String[] states,
                                  @Param("classifications") String[] classifications,
                                  @Param("patterns") String[] patterns,
                                  @Param("domain") String domain,
                                  @Param("proposedBy") String proposedBy);

    /** Who proposed the versions in the given states and classifications, most prolific first. */
    @Query(value = """
            select p.created_by as createdBy, p.total as total,
                   coalesce(
                       (select ae.agent_id from audit_event ae
                        where ae.actor = p.created_by and ae.action = 'KNOWLEDGE_PROPOSED'
                          and ae.agent_id is not null
                        limit 1),
                       (select ak.agent_id from agent_key ak
                        where ak.subject = p.created_by
                        order by ak.issued_at desc
                        limit 1)) as agentId
            from (select v.created_by, count(*) as total
                  from knowledge_version v
                  where v.state = any(cast(:states as text[]))
                    and v.classification = any(cast(:classifications as text[]))
                  group by v.created_by) p
            order by p.total desc, p.created_by
            limit 100
            """, nativeQuery = true)
    List<ProposerCount> proposers(@Param("states") String[] states,
                                  @Param("classifications") String[] classifications);

    /** A page of versions by id, with the entry and the grounding every response carries. */
    @EntityGraph(attributePaths = {"entry", "sourceRefs", "sourceRefs.artifact"})
    List<KnowledgeVersion> findWithGroundingByIdIn(Collection<UUID> ids);

    /**
     * Whether whoever proposed each version was a person, an agent or the
     * system, and which agent. {@code created_by} holds the subject only, so
     * this reads the actor from the proposal's own audit event and, failing
     * that (seeded rows, rows older than the audit), from an agent key issued
     * to the same subject.
     */
    @Query(value = """
            select v.id as versionId,
                   coalesce(a.actor_type, case when k.agent_id is not null then 'AGENT' end) as actorType,
                   coalesce(a.agent_id, k.agent_id) as agentId
            from knowledge_version v
            left join lateral (
                select ae.actor_type, ae.agent_id from audit_event ae
                where ae.object_type = 'KNOWLEDGE_VERSION' and ae.object_id = v.id
                  and ae.action = 'KNOWLEDGE_PROPOSED'
                order by ae.occurred_at
                limit 1) a on true
            left join lateral (
                select ak.agent_id from agent_key ak
                where ak.subject = v.created_by
                order by ak.issued_at desc
                limit 1) k on true
            where v.id in (:ids)
            """, nativeQuery = true)
    List<ProposerOrigin> proposerOrigins(@Param("ids") Collection<UUID> ids);

    /** Projection for {@link #countByState}. */
    interface StateCount {
        String getState();

        long getTotal();
    }

    /** Projection for {@link #proposers}. */
    interface ProposerCount {
        String getCreatedBy();

        long getTotal();

        String getAgentId();
    }

    /** Projection for {@link #proposerOrigins}. */
    interface ProposerOrigin {
        UUID getVersionId();

        String getActorType();

        String getAgentId();
    }

    /**
     * The review screen's whole filtered set, one light row per version, newest
     * first (owner, 18 Oct 2026: "decide many at once").
     *
     * <p>No area filter and no paging here: the screen counts every area and
     * every conversation of the set, so the narrowing happens over these rows.
     * Where each proposal came from is read only from what EdrakQi already
     * recorded when it was made, in this order: the origin session the
     * {@code KNOWLEDGE_PROPOSED} event carried (ruling R-C); the session the
     * propose tool's idempotency ledger kept for the same call, joined by the
     * proposal's own audit correlation; and the sealed conversation (or the
     * document) its resolved evidence belongs to. Absent all three, the
     * columns are null and nothing is guessed. Timestamps come back as epoch
     * microseconds, Postgres's own precision, so a cursor built from one is
     * exact.
     */
    @Query(value = """
            select v.id as versionId,
                   array_to_string(v.domain_codes, ',') as domains,
                   v.created_by as createdBy,
                   cast(extract(epoch from v.created_at) * 1000000 as bigint) as createdAtMicros,
                   coalesce(o.session, t.session) as sessionPublicId,
                   ev.sealed_session as sealedSessionPublicId,
                   ev.artifact as artifactPublicId,
                   coalesce(a.actor_type, case when k.agent_id is not null then 'AGENT' end) as actorType,
                   coalesce(a.agent_id, k.agent_id) as agentId
            from knowledge_version v
            join knowledge_entry e on e.id = v.knowledge_id
            left join lateral (
                select ae.actor_type, ae.agent_id, ae.correlation_id from audit_event ae
                where ae.object_type = 'KNOWLEDGE_VERSION' and ae.object_id = v.id
                  and ae.action = 'KNOWLEDGE_PROPOSED'
                order by ae.occurred_at
                limit 1) a on true
            left join lateral (
                select ak.agent_id from agent_key ak
                where ak.subject = v.created_by
                order by ak.issued_at desc
                limit 1) k on true
            left join lateral (
                select ob.payload ->> 'originSession' as session from outbox_event ob
                where ob.aggregate_type = 'KNOWLEDGE' and ob.aggregate_id = e.id
                  and ob.event_type = 'KNOWLEDGE_PROPOSED' and ob.aggregate_version = v.version
                  and ob.payload ->> 'originSession' is not null
                order by ob.occurred_at
                limit 1) o on true
            left join lateral (
                select ti.session_public_id as session from tool_invocation ti
                where ti.correlation_id = a.correlation_id and ti.result_public_id = e.public_id
                  and ti.result_version = v.version and ti.session_public_id is not null
                limit 1) t on true
            left join lateral (
                select sa.public_id as artifact, s.public_id as sealed_session
                from source_fragment sf
                join source_artifact sa on sa.id = sf.source_artifact_id
                left join agent_session s on s.sealed_artifact_id = sa.id
                where sf.id in (select r.source_fragment_id from knowledge_version_source_ref r
                                where r.knowledge_version_id = v.id
                                union
                                select c.source_fragment_id from object_source_ref c
                                where c.object_type = 'KNOWLEDGE_VERSION' and c.object_id = v.id
                                  and c.source_fragment_id is not null)
                order by s.public_id nulls last, sa.public_id
                limit 1) ev on true
            where v.state = any(cast(:states as text[]))
              and v.classification = any(cast(:classifications as text[]))
              and not exists (select 1 from unnest(cast(:patterns as text[])) as w(p)
                              where not (edrak_fold(v.title) like w.p escape '!'
                                         or edrak_fold(v.content) like w.p escape '!'
                                         or edrak_fold(e.public_id) like w.p escape '!'))
            order by v.created_at desc, v.id desc
            """, nativeQuery = true)
    List<ReviewRow> reviewRows(@Param("states") String[] states,
                               @Param("classifications") String[] classifications,
                               @Param("patterns") String[] patterns);

    /** Projection for {@link #reviewRows}. */
    interface ReviewRow {
        UUID getVersionId();

        String getDomains();

        String getCreatedBy();

        long getCreatedAtMicros();

        String getSessionPublicId();

        String getSealedSessionPublicId();

        String getArtifactPublicId();

        String getActorType();

        String getAgentId();
    }

    /**
     * Who each conversation was with and when it opened. Whether a console
     * chat carried it is the console's to say, through
     * {@link com.isc.edrak.session.winddown.ConsoleCarriedSessions}.
     */
    @Query(value = """
            select s.public_id as publicId, s.agent_id as agentId,
                   cast(extract(epoch from s.opened_at) * 1000000 as bigint) as openedAtMicros
            from agent_session s
            where s.public_id in (:publicIds)
            """, nativeQuery = true)
    List<ReviewSession> reviewSessions(@Param("publicIds") Collection<String> publicIds);

    /** Projection for {@link #reviewSessions}. */
    interface ReviewSession {
        String getPublicId();

        String getAgentId();

        long getOpenedAtMicros();
    }

    /**
     * Every citation of the given versions, in the order they were made: the
     * quoted words, and the statement or span each was bound to, if any. The
     * same rows the citation gate reads — unresolved means no fragment.
     */
    @Query(value = """
            select c.object_id as versionId, c.quote as quote, f.excerpt as excerpt,
                   sa.public_id as artifactPublicId, f.locator as locator,
                   c.unresolved_reason as unresolvedReason
            from object_source_ref c
            left join source_fragment f on f.id = c.source_fragment_id
            left join source_artifact sa on sa.id = f.source_artifact_id
            where c.object_type = 'KNOWLEDGE_VERSION' and c.object_id in (:ids)
            order by c.created_at, c.id
            """, nativeQuery = true)
    List<ReviewCitation> reviewCitations(@Param("ids") Collection<UUID> ids);

    /** Projection for {@link #reviewCitations}. */
    interface ReviewCitation {
        UUID getVersionId();

        String getQuote();

        String getExcerpt();

        String getArtifactPublicId();

        String getLocator();

        String getUnresolvedReason();
    }

    /**
     * Confirming a version supersedes the incumbent. Both rows change in one
     * transaction, so the incumbent is locked to keep two concurrent
     * confirmations from each believing they superseded it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from KnowledgeVersion v where v.entry.id = :entryId and v.state = :state")
    Optional<KnowledgeVersion> findAndLockByEntryIdAndState(@Param("entryId") UUID entryId,
                                                            @Param("state") LifecycleState state);
}
