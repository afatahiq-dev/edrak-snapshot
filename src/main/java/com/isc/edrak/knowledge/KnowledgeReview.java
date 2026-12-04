package com.isc.edrak.knowledge;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The review screen's read side (owner, 18 Oct 2026): the proposals awaiting a
 * person, grouped by area and by the conversation they came from, each with
 * the words it was drawn from — so a validator can read many and decide them
 * together, still one decision each ({@link KnowledgeBatchDecider}).
 *
 * <p>Validators only, and never an agent: this is the deciding surface, and
 * ADR-004 keeps deciding with people. Clearance first, as every knowledge read
 * (section 17): a version classified above the caller is omitted, never
 * counted. Audited as a read like the other list reads.
 *
 * <p>Provenance is read, never inferred. Where a proposal's conversation was
 * not recorded, it is grouped under whoever proposed it and its words are
 * empty, rather than attributed to a conversation by time or by subject —
 * ruling R-C's warning about guessed origins applies here exactly.
 */
@Service
public class KnowledgeReview {

    public static final String ACTION_READ = "KNOWLEDGE_REVIEW_READ";

    /** The page the review returns when not told otherwise, and the most it ever returns. */
    public static final int DEFAULT_PAGE = 200;
    public static final int MAX_PAGE = 500;

    /** At most this many passages of source words per item, each at most this long. */
    static final int MAX_WORDS = 12;
    static final int MAX_WORD_LENGTH = 1000;

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
            .withZone(ZoneOffset.UTC);

    /** What a source is: a conversation with an agent, a person's console chat, a proposer with none recorded, or other. */
    public enum SourceKind { SESSION, AGENT, CONSOLE_CHAT, OTHER }

    /**
     * What the review asks for. {@code state} is a lifecycle state name, PROPOSED
     * when blank; {@code area} one domain code; {@code source} a source key as
     * the response names it; {@code q} matched as the knowledge list matches it
     * (ADR-062). Blank means no filter.
     */
    public record Filter(String state, String area, String source, String q) {
    }

    public record ReviewArea(String code, String name, long count) {
    }

    public record ReviewSource(String key, SourceKind kind, String label, long count) {
    }

    public record ReviewItem(String ref, long version, String title, String content, String type,
                       List<String> domainCodes, String classification, String proposedBy, Instant proposedAt,
                       String sourceKey, List<String> sourceWords, List<String> evidenceRefs,
                       List<String> blockers) {
    }

    /** {@code areas} and {@code sources} count the whole filtered set, not the page. */
    public record ReviewPage(long total, List<ReviewArea> areas, List<ReviewSource> sources, List<ReviewItem> items) {
    }

    private final KnowledgeVersionRepository versionRepository;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final com.isc.edrak.domain.DomainRegistryService domainRegistry;
    /** The console's answer to which conversations its chats carry; absent where no console runs. */
    private final org.springframework.beans.factory.ObjectProvider<
            com.isc.edrak.session.winddown.ConsoleCarriedSessions> consoleSessions;

    public KnowledgeReview(KnowledgeVersionRepository versionRepository, AuthorityService authorityService,
                           AuditService auditService, com.isc.edrak.domain.DomainRegistryService domainRegistry,
                           org.springframework.beans.factory.ObjectProvider<
                                   com.isc.edrak.session.winddown.ConsoleCarriedSessions> consoleSessions) {
        this.consoleSessions = consoleSessions;
        this.versionRepository = versionRepository;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.domainRegistry = domainRegistry;
    }

    /**
     * The review of one filter. Each facet is counted with every filter but its
     * own — the areas under the chosen source and text, the sources under the
     * chosen area and text — so choosing an area does not make the others
     * vanish from the list a person chooses among. {@code total} and the items
     * are under every filter; the items are paged by {@code before}, the
     * {@code proposedAt} of the last item already shown.
     */
    @Transactional(readOnly = true)
    public ReviewPage review(CallerIdentity caller, Filter filter, int limit, Instant before) {
        requireValidator(caller);
        var state = state(filter.state());
        var area = blankToNull(filter.area());
        var source = blankToNull(filter.source());
        var rows = versionRepository.reviewRows(new String[] {state.name()}, readableClassifications(caller),
                KnowledgeQueryService.patterns(filter.q()));

        var sessions = sessions(rows);
        var console = consoleSessions.getIfAvailable();
        var carried = console == null || sessions.isEmpty() ? java.util.Set.<String>of() : console.sessionIds();
        var keyed = new ArrayList<Keyed>(rows.size());
        for (var row : rows) {
            keyed.add(new Keyed(row, domains(row), sourceOf(row, sessions, carried)));
        }

        var names = new HashMap<String, String>();
        domainRegistry.confirmedDomains().forEach(d -> names.put(d.getDomain().getCode(), d.getName()));
        var areaCounts = new LinkedHashMap<String, Long>();
        var sourceCounts = new LinkedHashMap<String, ReviewSource>();
        var matching = new ArrayList<Keyed>();
        for (var k : keyed) {
            var inArea = area == null || k.domains().contains(area);
            var inSource = source == null || source.equals(k.source().key());
            if (inSource) {
                k.domains().forEach(code -> areaCounts.merge(code, 1L, Long::sum));
            }
            if (inArea) {
                sourceCounts.merge(k.source().key(), k.source(),
                        (had, one) -> new ReviewSource(had.key(), had.kind(), had.label(), had.count() + 1));
            }
            if (inArea && inSource) {
                matching.add(k);
            }
        }
        var areas = areaCounts.entrySet().stream()
                .map(e -> new ReviewArea(e.getKey(), names.getOrDefault(e.getKey(), e.getKey()), e.getValue()))
                .sorted(Comparator.comparingLong(ReviewArea::count).reversed().thenComparing(ReviewArea::code))
                .toList();
        var sources = sourceCounts.values().stream()
                .sorted(Comparator.comparingLong(ReviewSource::count).reversed().thenComparing(ReviewSource::label))
                .toList();

        var beforeMicros = before == null ? Long.MAX_VALUE : micros(before);
        var page = matching.stream()
                .filter(k -> k.row().getCreatedAtMicros() < beforeMicros)
                .limit(Math.clamp(limit, 1, MAX_PAGE))
                .toList();
        var items = items(caller, page);

        var detail = new LinkedHashMap<String, Object>();
        detail.put("state", state.name());
        detail.put("area", String.valueOf(area));
        detail.put("source", String.valueOf(source));
        detail.put("q", String.valueOf(blankToNull(filter.q())));
        detail.put("total", matching.size());
        detail.put("returned", items.size());
        auditService.recordRead(caller, ACTION_READ, AuditService.OBJECT_KNOWLEDGE_VERSION, null, null, null, detail);
        return new ReviewPage(matching.size(), areas, sources, items);
    }

    /** One row with its areas and the source it belongs to. */
    private record Keyed(KnowledgeVersionRepository.ReviewRow row, List<String> domains, ReviewSource source) {
    }

    private Map<String, KnowledgeVersionRepository.ReviewSession> sessions(
            List<KnowledgeVersionRepository.ReviewRow> rows) {
        var ids = new LinkedHashSet<String>();
        for (var row : rows) {
            var session = sessionOf(row);
            if (session != null) {
                ids.add(session);
            }
        }
        var out = new HashMap<String, KnowledgeVersionRepository.ReviewSession>();
        if (!ids.isEmpty()) {
            versionRepository.reviewSessions(ids).forEach(s -> out.put(s.getPublicId(), s));
        }
        return out;
    }

    private static String sessionOf(KnowledgeVersionRepository.ReviewRow row) {
        var recorded = blankToNull(row.getSessionPublicId());
        return recorded != null ? recorded : blankToNull(row.getSealedSessionPublicId());
    }

    /**
     * The group a proposal belongs to: its conversation when one was recorded,
     * else the document its evidence came from, else whoever proposed it.
     * Counts are left at one; the caller adds them up.
     */
    private static ReviewSource sourceOf(KnowledgeVersionRepository.ReviewRow row,
                                         Map<String, KnowledgeVersionRepository.ReviewSession> sessions,
                                         java.util.Set<String> carriedByConsole) {
        var session = sessionOf(row);
        if (session != null) {
            var known = sessions.get(session);
            if (known == null) {
                return new ReviewSource(session, SourceKind.SESSION, session, 1);
            }
            var day = DAY.format(instant(known.getOpenedAtMicros()));
            if (carriedByConsole.contains(session)) {
                return new ReviewSource(session, SourceKind.CONSOLE_CHAT, "Console chat · " + session + " · " + day, 1);
            }
            return new ReviewSource(session, SourceKind.SESSION, known.getAgentId() + " · " + session + " · " + day, 1);
        }
        var artifact = blankToNull(row.getArtifactPublicId());
        if (artifact != null) {
            return new ReviewSource(artifact, SourceKind.OTHER, "Document · " + artifact, 1);
        }
        var proposer = proposerOf(row);
        var agent = "AGENT".equals(row.getActorType()) || row.getAgentId() != null;
        return new ReviewSource(proposer, agent ? SourceKind.AGENT : SourceKind.OTHER,
                proposer + " · no conversation recorded", 1);
    }

    private static String proposerOf(KnowledgeVersionRepository.ReviewRow row) {
        return row.getAgentId() != null ? row.getAgentId() : row.getCreatedBy();
    }

    private List<ReviewItem> items(CallerIdentity caller, List<Keyed> page) {
        if (page.isEmpty()) {
            return List.of();
        }
        var ids = page.stream().map(k -> k.row().getVersionId()).toList();
        var byId = new HashMap<UUID, KnowledgeVersion>();
        versionRepository.findWithGroundingByIdIn(ids).forEach(v -> byId.put(v.getId(), v));
        var citations = new HashMap<UUID, List<KnowledgeVersionRepository.ReviewCitation>>();
        versionRepository.reviewCitations(ids)
                .forEach(c -> citations.computeIfAbsent(c.getVersionId(), id -> new ArrayList<>()).add(c));
        var authority = new HashMap<List<String>, Boolean>();

        var out = new ArrayList<ReviewItem>(page.size());
        for (var k : page) {
            var version = byId.get(k.row().getVersionId());
            // Belt and braces: the statement filtered by classification already.
            if (version == null || !caller.mayRead(version.getClassification())) {
                continue;
            }
            var cited = citations.getOrDefault(version.getId(), List.of());
            var words = new LinkedHashSet<String>();
            var evidence = new LinkedHashSet<String>();
            long pending = 0;
            long condemned = 0;
            for (var citation : cited) {
                var said = citation.getQuote() != null ? citation.getQuote() : citation.getExcerpt();
                if (said != null && !said.isBlank()) {
                    words.add(shorten(said.strip()));
                }
                if (citation.getArtifactPublicId() != null) {
                    evidence.add(ref(citation.getArtifactPublicId(), citation.getLocator()));
                } else if (citation.getUnresolvedReason() != null) {
                    condemned++;
                } else {
                    pending++;
                }
            }
            version.getSourceRefs().stream()
                    .sorted(Comparator.comparing(f -> String.valueOf(f.getLocator())))
                    .forEach(fragment -> {
                        if (fragment.getExcerpt() != null && !fragment.getExcerpt().isBlank()) {
                            words.add(shorten(fragment.getExcerpt().strip()));
                        }
                        evidence.add(ref(fragment.getArtifact().getPublicId(), fragment.getLocator()));
                    });

            var blockers = new ArrayList<String>();
            if (version.getState() != LifecycleState.PROPOSED) {
                blockers.add("It is %s; only a proposal can be confirmed or rejected."
                        .formatted(version.getState()));
            }
            var domains = version.getDomainCodes();
            if (!authority.computeIfAbsent(domains, d -> authorityService.canValidate(caller, d))) {
                blockers.add("You hold no validation authority over every area it names: %s."
                        .formatted(String.join(", ", domains)));
            }
            if (pending > 0) {
                blockers.add(("%d quote(s) not yet found in a sealed conversation; confirming needs "
                        + "\"confirm anyway\" (acceptUnresolvedEvidence).").formatted(pending));
            }
            if (condemned > 0) {
                blockers.add(("%d quote(s) judged unresolved once their conversation was over (ADR-036 amendment 2); "
                        + "confirming needs \"confirm anyway\" (acceptUnresolvedEvidence).").formatted(condemned));
            }
            out.add(new ReviewItem(version.getEntry().getPublicId(), version.getVersion(), version.getTitle(),
                    version.getContent(), version.getEntry().getType().name(), domains,
                    version.getClassification().name(), proposerOf(k.row()), version.getCreatedAt(),
                    k.source().key(), words.stream().limit(MAX_WORDS).toList(), List.copyOf(evidence),
                    List.copyOf(blockers)));
        }
        return out;
    }

    private void requireValidator(CallerIdentity caller) {
        if (!caller.isAgent() && caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return;
        }
        auditService.recordDenied(caller, ACTION_READ, AuditService.OBJECT_KNOWLEDGE_VERSION, null, null, null,
                Map.of("reason", caller.isAgent() ? "an agent never reviews proposals for decision"
                                : "missing scope " + CallerIdentity.SCOPE_VALIDATE,
                        "actorType", caller.actorType().name()));
        throw new NotAuthorizedException(caller.isAgent()
                ? "Agent callers may propose knowledge but never decide it, so the review is not theirs to read."
                : "The review is for validators: the caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_VALIDATE));
    }

    private static LifecycleState state(String state) {
        if (state == null || state.isBlank()) {
            return LifecycleState.PROPOSED;
        }
        try {
            return LifecycleState.valueOf(state.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new IllegalArgumentException("state must be one of PROPOSED, CONFIRMED, SUPERSEDED, REJECTED "
                    + "or ARCHIVED; '%s' is none of them.".formatted(state));
        }
    }

    private static List<String> domains(KnowledgeVersionRepository.ReviewRow row) {
        var joined = row.getDomains();
        return joined == null || joined.isEmpty() ? List.of()
                : Arrays.stream(joined.split(",")).filter(s -> !s.isBlank()).distinct().toList();
    }

    private static String[] readableClassifications(CallerIdentity caller) {
        return Arrays.stream(com.isc.edrak.common.Classification.values())
                .filter(caller::mayRead)
                .map(Enum::name)
                .toArray(String[]::new);
    }

    private static String ref(String artifactPublicId, String locator) {
        return locator == null || locator.isBlank() ? artifactPublicId : artifactPublicId + "#" + locator;
    }

    /** Cut, and said to be cut: a passage shown as whole when it is not would misquote the speaker. */
    private static String shorten(String words) {
        return words.length() <= MAX_WORD_LENGTH ? words : words.substring(0, MAX_WORD_LENGTH - 1) + "…";
    }

    static long micros(Instant instant) {
        return ChronoUnit.MICROS.between(Instant.EPOCH, instant);
    }

    static Instant instant(long micros) {
        return Instant.EPOCH.plus(micros, ChronoUnit.MICROS);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
