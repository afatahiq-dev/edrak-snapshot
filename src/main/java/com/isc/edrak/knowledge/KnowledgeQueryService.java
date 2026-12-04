package com.isc.edrak.knowledge;

import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Read side of canonical memory (Sprint 1 item 10).
 *
 * <p>This is not yet the Recall Engine of section 11 - there is no semantic or
 * graph candidate generation in Sprint 1. What it does establish is the gate
 * order those later stages must reuse: authorization first, lifecycle and
 * effective date second, content last.
 */
@Service
public class KnowledgeQueryService {

    private final KnowledgeEntryRepository entryRepository;
    private final KnowledgeVersionRepository versionRepository;
    private final com.isc.edrak.observability.LatencyMetrics latencyMetrics;
    private final Clock clock;

    public KnowledgeQueryService(KnowledgeEntryRepository entryRepository,
                                 KnowledgeVersionRepository versionRepository,
                                 com.isc.edrak.observability.LatencyMetrics latencyMetrics,
                                 Clock clock) {
        this.entryRepository = entryRepository;
        this.versionRepository = versionRepository;
        this.latencyMetrics = latencyMetrics;
        this.clock = clock;
    }

    /**
     * Everything confirmed that this caller may read, newest first.
     *
     * <p>A browse rather than a search: it answers "what does the enterprise
     * now hold", which during an ingestion pilot is the question being asked of
     * the whole exercise. It deliberately does not rank, score or interpret —
     * that is recall's job, and recall is not the capability being piloted.
     *
     * <p>Filtered by clearance like every other read (section 17), and bounded,
     * because a browse over a growing corpus is a page that gets slower until
     * somebody notices.
     */
    @Transactional(readOnly = true)
    public List<KnowledgeVersion> confirmed(CallerIdentity caller, int limit) {
        return browse(caller, new BrowseFilter(LifecycleState.CONFIRMED.name(), null, null, null), limit, 0)
                .stream().map(BrowsedVersion::version).toList();
    }

    /** The largest page the browse returns; a caller asking for more gets this many. */
    public static final int MAX_BROWSE_PAGE = 500;

    /** The state filter that means every state the caller may see. */
    public static final String ALL_STATES = "ALL";

    /**
     * What a browse asks for. {@code state} is a {@link LifecycleState} name or
     * {@link #ALL_STATES}, case-insensitive, and CONFIRMED when absent;
     * {@code text} matches title, content or public id, case-insensitive;
     * {@code domain} is one domain code; {@code proposedBy} is the subject that
     * created the version. Blank means "no filter".
     */
    public record BrowseFilter(String state, String text, String domain, String proposedBy) {
    }

    /** Who proposed a version: the subject, whether a person, an agent or the system, and which agent. */
    public record Proposer(String subject, String actorType, String agentId) {
        public boolean isAgent() {
            return "AGENT".equals(actorType);
        }
    }

    /** One row of the browse: the version and who proposed it. */
    public record BrowsedVersion(KnowledgeVersion version, Proposer proposer) {
    }

    /** One subject that proposed versions the caller may see, and how many. */
    public record ProposerCount(String subject, boolean agent, String agentId, long count) {
    }

    /**
     * How many versions per state the caller may see under a filter, which
     * states those are, and who proposed them. A state the caller may not see
     * is absent from {@code byState}, not zero.
     */
    public record StateCounts(java.util.Map<LifecycleState, Long> byState, long all,
                              boolean proposalsVisible, List<ProposerCount> proposers) {
    }

    /**
     * Every version in every state this caller may see (owner's ask, 10 Oct
     * 2026: "see all knowledge, every state, for all people"), newest first.
     *
     * <p>The gates are the ones every knowledge read applies. Clearance first:
     * a version classified above the caller is omitted, never counted, never
     * hinted at. Then lifecycle: CONFIRMED and SUPERSEDED are the record and
     * any reader may browse them, as {@link #history} already shows them;
     * PROPOSED, REJECTED and ARCHIVED are work in progress or withdrawn, and
     * only a caller who {@link CallerIdentity#mayReadProposals() may read
     * proposals} sees them. A state asked for and not permitted yields no rows
     * rather than a refusal, exactly as a classification above the caller does.
     *
     * <p>This is a browse, not recall: no ranking, no effective-date window
     * (the confirmed list never had one), nothing that recall reads.
     */
    @Transactional(readOnly = true)
    public List<BrowsedVersion> browse(CallerIdentity caller, BrowseFilter filter, int limit, long offset) {
        var states = requestedStates(caller, filter.state());
        if (states.isEmpty()) {
            return List.of();
        }
        var ids = versionRepository.browse(names(states), readableClassifications(caller),
                patterns(filter.text()), blankToEmpty(filter.domain()), blankToEmpty(filter.proposedBy()),
                Math.clamp(limit, 1, MAX_BROWSE_PAGE), Math.max(0, offset));
        if (ids.isEmpty()) {
            return List.of();
        }
        var byId = new java.util.HashMap<java.util.UUID, KnowledgeVersion>();
        versionRepository.findWithGroundingByIdIn(ids).forEach(version -> byId.put(version.getId(), version));
        var origins = new java.util.HashMap<java.util.UUID, KnowledgeVersionRepository.ProposerOrigin>();
        versionRepository.proposerOrigins(ids).forEach(origin -> origins.put(origin.getVersionId(), origin));
        var out = new java.util.ArrayList<BrowsedVersion>(ids.size());
        for (var id : ids) {
            var version = byId.get(id);
            // Belt and braces: the statement filtered by classification already.
            if (version == null || !caller.mayRead(version.getClassification())) {
                continue;
            }
            var origin = origins.get(id);
            out.add(new BrowsedVersion(version, new Proposer(version.getCreatedBy(),
                    origin == null ? null : origin.getActorType(),
                    origin == null ? null : origin.getAgentId())));
        }
        return out;
    }

    /** Counts per state for {@link #browse}, under the same gates and the same text, domain and proposer filters. */
    @Transactional(readOnly = true)
    public StateCounts counts(CallerIdentity caller, BrowseFilter filter) {
        var visible = visibleStates(caller);
        var classifications = readableClassifications(caller);
        var byState = new java.util.LinkedHashMap<LifecycleState, Long>();
        for (var state : LifecycleState.values()) {
            if (visible.contains(state)) {
                byState.put(state, 0L);
            }
        }
        versionRepository.countByState(names(visible), classifications, patterns(filter.text()),
                        blankToEmpty(filter.domain()), blankToEmpty(filter.proposedBy()))
                .forEach(row -> byState.computeIfPresent(LifecycleState.valueOf(row.getState()),
                        (state, zero) -> row.getTotal()));
        var all = byState.values().stream().mapToLong(Long::longValue).sum();
        var proposers = versionRepository.proposers(names(visible), classifications).stream()
                .map(row -> new ProposerCount(row.getCreatedBy(), row.getAgentId() != null,
                        row.getAgentId(), row.getTotal()))
                .toList();
        return new StateCounts(byState, all, caller.mayReadProposals(), proposers);
    }

    private static java.util.Set<LifecycleState> visibleStates(CallerIdentity caller) {
        return caller.mayReadProposals()
                ? java.util.EnumSet.allOf(LifecycleState.class)
                : java.util.EnumSet.of(LifecycleState.CONFIRMED, LifecycleState.SUPERSEDED);
    }

    private static java.util.Set<LifecycleState> requestedStates(CallerIdentity caller, String state) {
        var visible = visibleStates(caller);
        if (state == null || state.isBlank()) {
            return java.util.EnumSet.of(LifecycleState.CONFIRMED);
        }
        var wanted = state.strip().toUpperCase(java.util.Locale.ROOT);
        if (ALL_STATES.equals(wanted)) {
            return visible;
        }
        LifecycleState one;
        try {
            one = LifecycleState.valueOf(wanted);
        } catch (IllegalArgumentException unknown) {
            throw new IllegalArgumentException("state must be one of CONFIRMED, PROPOSED, SUPERSEDED, "
                    + "REJECTED, ARCHIVED or ALL; '%s' is none of them.".formatted(state));
        }
        return visible.contains(one) ? java.util.EnumSet.of(one) : java.util.EnumSet.noneOf(LifecycleState.class);
    }

    private static String[] names(java.util.Set<LifecycleState> states) {
        return states.stream().map(Enum::name).toArray(String[]::new);
    }

    private static String[] readableClassifications(CallerIdentity caller) {
        return java.util.Arrays.stream(com.isc.edrak.common.Classification.values())
                .filter(caller::mayRead)
                .map(Enum::name)
                .toArray(String[]::new);
    }

    /**
     * {@code text} as one LIKE pattern per word, every one of which must be
     * found (in any order, in the title, the content or the public id), or no
     * patterns for none. Each word is folded as a reader reads it (ADR-062,
     * {@link com.isc.edrak.common.ArabicFold}) — the statement folds the
     * columns with {@code edrak_fold} by the same rules — and only then are its
     * wildcards escaped by {@code !}, so folding cannot undo an escape.
     */
    static String[] patterns(String text) {
        var folded = com.isc.edrak.common.ArabicFold.fold(text);
        if (folded.isEmpty()) {
            return new String[0];
        }
        return java.util.Arrays.stream(folded.split(" "))
                .map(word -> "%" + word.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%")
                .distinct()
                .toArray(String[]::new);
    }

    private static String blankToEmpty(String value) {
        return value == null || value.isBlank() ? "" : value.strip();
    }

    /**
     * The current authoritative version: CONFIRMED and effective today.
     * A superseded version must never be returned here (section 20.1).
     */
    @Transactional(readOnly = true)
    public KnowledgeVersion currentConfirmed(String publicId, CallerIdentity caller) {
        // Section 25's canonical read target, measured as a p95.
        return latencyMetrics.timeCanonicalRead(() -> readCurrentConfirmed(publicId, caller));
    }

    private KnowledgeVersion readCurrentConfirmed(String publicId, CallerIdentity caller) {
        var entry = requireEntry(publicId);
        var today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        // The refusal is deliberately the same one requireEntry gives for an id
        // that was never issued. Saying "this exists but has no confirmed
        // version" told a caller which identifiers are real, which is a way to
        // enumerate proposals without being allowed to read one.
        var current = versionRepository
                .findByEntryIdAndState(entry.getId(), LifecycleState.CONFIRMED)
                .filter(version -> version.isEffectiveOn(today))
                .orElseThrow(() -> new KnowledgeNotFoundException(publicId));
        return requireReadable(current, caller);
    }

    /**
     * An exact historical version. Reaching outside the default recall window
     * is deliberate query intent, so the caller is re-checked against the
     * classification of the specific version requested.
     */
    @Transactional(readOnly = true)
    public KnowledgeVersion exactVersion(String publicId, long version, CallerIdentity caller) {
        var entry = requireEntry(publicId);
        var found = versionRepository.findByEntryIdAndVersion(entry.getId(), version)
                .orElseThrow(() -> new KnowledgeNotFoundException(publicId, version));
        return requireReadable(found, caller);
    }

    /** Full version history, oldest first, filtered by what the caller may read. */
    @Transactional(readOnly = true)
    public List<KnowledgeVersion> history(String publicId, CallerIdentity caller) {
        var entry = requireEntry(publicId);
        return versionRepository.findByEntryIdOrderByVersionAsc(entry.getId()).stream()
                .filter(version -> caller.mayRead(version.getClassification()))
                .toList();
    }

    private KnowledgeVersion requireReadable(KnowledgeVersion version, CallerIdentity caller) {
        if (!caller.mayRead(version.getClassification())) {
            // Section 17: no search or index path may bypass this check, and a
            // refusal reveals nothing about the content it withheld.
            throw new NotAuthorizedException(
                    "Caller clearance %s is insufficient for %s classified knowledge."
                            .formatted(caller.clearance(), version.getClassification()));
        }
        return version;
    }

    private KnowledgeEntry requireEntry(String publicId) {
        return entryRepository.findByPublicId(publicId)
                .orElseThrow(() -> new KnowledgeNotFoundException(publicId));
    }
}
