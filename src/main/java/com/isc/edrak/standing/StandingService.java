package com.isc.edrak.standing;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.graph.RelationshipService;
import com.isc.edrak.graph.RelationshipType;
import com.isc.edrak.knowledge.KnowledgeEntryRepository;
import com.isc.edrak.knowledge.KnowledgeNotFoundException;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * How a confirmed piece of knowledge stands today (ADR-039).
 *
 * <p>Authority says who vouched for a belief; standing says what has
 * happened to it since — how long it has held, how often it was relied on,
 * what cites it, what has contradicted it and how those ended, how many
 * independent sources it rests on, how close its validity is to running
 * out. Every component is read from the record and shown with its number,
 * and the verdict is a rule anyone can check, not a score: a belief is
 * <em>contested</em>, <em>expiring</em>, <em>volatile</em>, <em>unused</em>
 * or <em>settled</em>, and the reason is beside it.
 *
 * <p>Standing is always read for somebody. Its citations and contradictions
 * name other objects, and an object named here is an object disclosed: so
 * each is shown only to a caller who may read it, by the rule a relationship
 * read applies — both ends readable, a proposal only to a caller entitled to
 * proposals. What a caller cannot see is left out entirely, from the lists
 * and from every count and verdict built on them, rather than summarised as
 * "N above your clearance": section 17 holds that a count of withheld records
 * is itself a disclosure that they exist, which is how recall already treats
 * what its gates remove. A cleared caller therefore gets the institution's
 * standing unchanged, and a less cleared one gets the standing of the record
 * as far as they can see it.
 *
 * <p>Deliberately not a ranking input. Recall's factors are frozen; whether
 * standing should ever weigh on retrieval is Architecture's to rule, with
 * this read model as the evidence.
 */
@Service
public class StandingService {

    /** Days before {@code effectiveTo} at which a belief counts as expiring. */
    static final int EXPIRY_WINDOW_DAYS = 90;
    /** Supersessions within this window that make a belief volatile. */
    static final int VOLATILITY_WINDOW_DAYS = 365;
    static final int VOLATILITY_THRESHOLD = 2;

    private final KnowledgeEntryRepository entries;
    private final KnowledgeVersionRepository versions;
    private final RelationshipService relationships;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public StandingService(KnowledgeEntryRepository entries, KnowledgeVersionRepository versions,
                           RelationshipService relationships, JdbcTemplate jdbc, Clock clock) {
        this.entries = entries;
        this.versions = versions;
        this.relationships = relationships;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record Standing(
            String publicId, long version, String state,
            String verdict, List<String> reasons,
            Authority authority, Currency currency, Reliance reliance,
            Challenge challenge, Corroboration corroboration) {
    }

    public record Authority(int level, String ownerFunction, String confirmedBy, String confirmedAt) {
    }

    public record Currency(String effectiveFrom, String effectiveTo, Integer daysUntilExpiry,
                           long daysHeld, int supersededVersions, int supersessionsInWindow) {
    }

    /** @param recalled how many recalls returned it (recorded since ADR-039); @param citedBy what refers to it */
    public record Reliance(long recalled, List<String> citedBy) {
    }

    public record Challenge(int openContradictions, int resolvedFor, int resolvedAgainst, int resolvedUndecided,
                            List<String> openWith) {
    }

    public record Corroboration(int documents, int conversations, int fragments) {
    }

    @Transactional(readOnly = true)
    public Standing of(String publicId, CallerIdentity caller) {
        var entry = entries.findByPublicId(publicId)
                .orElseThrow(() -> new KnowledgeNotFoundException(publicId));
        var current = versions.findByEntryIdAndState(entry.getId(), LifecycleState.CONFIRMED)
                .orElseGet(() -> versions.findByEntryIdOrderByVersionAsc(entry.getId()).stream()
                        .reduce((a, b) -> b).orElseThrow(() -> new KnowledgeNotFoundException(publicId)));
        var today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        var now = clock.instant();

        var authority = new Authority(current.getAuthorityLevel(), current.getOwnerFunction(),
                current.getValidatedBy(), current.getValidatedAt() == null ? null : current.getValidatedAt().toString());

        var history = versions.findByEntryIdOrderByVersionAsc(entry.getId());
        var superseded = (int) history.stream().filter(v -> v.getState() == LifecycleState.SUPERSEDED).count();
        var recentSupersessions = (int) history.stream()
                .filter(v -> v.getState() == LifecycleState.SUPERSEDED)
                .filter(v -> v.getValidatedAt() != null
                        && v.getValidatedAt().isAfter(now.minus(VOLATILITY_WINDOW_DAYS, ChronoUnit.DAYS)))
                .count();
        var held = current.getValidatedAt() == null ? 0 : ChronoUnit.DAYS.between(current.getValidatedAt(), now);
        Integer untilExpiry = current.getEffectiveTo() == null ? null
                : (int) ChronoUnit.DAYS.between(today, current.getEffectiveTo());
        var currency = new Currency(
                current.getEffectiveFrom() == null ? null : current.getEffectiveFrom().toString(),
                current.getEffectiveTo() == null ? null : current.getEffectiveTo().toString(),
                untilExpiry, held, superseded, recentSupersessions);

        var reliance = new Reliance(recalls(publicId), citedBy(entry.getId(), publicId, caller));
        var challenge = challenge(entry.getId(), caller);
        var corroboration = corroboration(current);

        var reasons = new ArrayList<String>();
        String verdict;
        var atRisk = atRisk(publicId, challenge.openContradictions(), challenge.openWith(),
                untilExpiry, recentSupersessions);
        if (atRisk != null) {
            verdict = atRisk.verdict();
            reasons.add(atRisk.reason());
        } else if (reliance.recalled() == 0 && reliance.citedBy().isEmpty()) {
            verdict = "UNUSED";
            reasons.add("never returned by a recall since recording began, and nothing cites it");
        } else {
            verdict = "SETTLED";
            reasons.add("held " + held + " day(s) at authority " + authority.level()
                    + (reliance.citedBy().isEmpty() ? "" : ", cited by " + reliance.citedBy().size() + " object(s)")
                    + (challenge.resolvedAgainst() > 0 ? ", but on the losing side of " + challenge.resolvedAgainst() + " resolved contradiction(s)" : ""));
        }
        if (challenge.resolvedAgainst() > 0 && !verdict.equals("SETTLED")) {
            reasons.add("on the losing side of " + challenge.resolvedAgainst() + " resolved contradiction(s)");
        }
        if (corroboration.documents() + corroboration.conversations() > 1) {
            reasons.add("corroborated by " + corroboration.documents() + " document(s) and "
                    + corroboration.conversations() + " conversation(s)");
        }
        return new Standing(publicId, current.getVersion(), current.getState().name(), verdict,
                List.copyOf(reasons), authority, currency, reliance, challenge, corroboration);
    }

    /**
     * A belief whose standing needs somebody, and the one sentence that says
     * why — the first of {@link Standing#reasons()}.
     */
    public record AtRisk(String publicId, String verdict, String reason) {
    }

    /**
     * The at-risk verdict, from the three things it rests on.
     *
     * <p>One rule, in one place: {@link #of} reaches it after gathering
     * everything a single belief's standing shows, and {@link #atRiskAmong}
     * reaches it after gathering the same three things for many beliefs at
     * once. Written twice it would drift, and the sentence a person is told
     * about a contested belief would depend on which page they opened.
     *
     * <p>Null when nothing is at risk: whether that is UNUSED or SETTLED is a
     * question only a full standing read can answer, and no board asks it.
     */
    static AtRisk atRisk(String publicId, int openContradictions, List<String> openWith,
                         Integer untilExpiry, int recentSupersessions) {
        if (openContradictions > 0) {
            return new AtRisk(publicId, "CONTESTED",
                    openContradictions + " open contradiction(s) with " + String.join(", ", openWith));
        }
        if (untilExpiry != null && untilExpiry <= EXPIRY_WINDOW_DAYS) {
            return new AtRisk(publicId, untilExpiry < 0 ? "EXPIRED" : "EXPIRING",
                    untilExpiry < 0 ? "effective-to passed " + (-untilExpiry) + " day(s) ago"
                            : "effective-to in " + untilExpiry + " day(s)");
        }
        if (recentSupersessions >= VOLATILITY_THRESHOLD) {
            return new AtRisk(publicId, "VOLATILE",
                    recentSupersessions + " supersessions in the last " + VOLATILITY_WINDOW_DAYS + " days");
        }
        return null;
    }

    /**
     * Which of these confirmed beliefs are at risk, in two queries rather than
     * one standing read each.
     *
     * <p>A board that asks "what needs a person" asked this belief by belief,
     * and a full standing read is nine queries — among them a count over the
     * whole audit log, which grows with every turn the enterprise takes. The
     * board was therefore getting slower the more the enterprise was used, and
     * it is read before the model is asked anything, with the person waiting.
     *
     * <p>Nothing here is a shortcut past the rule: what a full standing read
     * spends on reliance, citation and corroboration cannot change an at-risk
     * verdict — those separate UNUSED from SETTLED, and neither of those needs
     * anybody. So they are not read.
     *
     * <p>As this caller may be told it: a contradiction counts, and its far
     * end is named, only when the caller may read both ends, exactly as
     * {@link #of} counts it. The reason is shown to a person or an agent, and
     * a contested verdict that names a restricted belief to an internal reader
     * has told them it exists and what it says against this one. There is no
     * unfiltered form: nothing that reads this serves the institution rather
     * than a reader.
     */
    @Transactional(readOnly = true)
    public List<AtRisk> atRiskAmong(List<KnowledgeVersion> confirmed, CallerIdentity caller) {
        java.util.Objects.requireNonNull(caller, "a caller: at-risk verdicts are read as somebody");
        if (confirmed == null || confirmed.isEmpty()) {
            return List.of();
        }
        var entryIds = new java.util.LinkedHashSet<UUID>();
        for (var v : confirmed) {
            entryIds.add(v.getEntry().getId());
        }
        // A literal cast to uuid[] rather than a bound array: the driver builds
        // a SQL array only from a live connection, and one text parameter keeps
        // both of these reads a single round trip whatever the record's size.
        var ids = "{" + entryIds.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(",")) + "}";
        var now = clock.instant();
        var today = LocalDate.ofInstant(now, ZoneOffset.UTC);

        // The far ends are collected first and named afterwards: naming one is
        // itself a query, and running it while this result set is still open
        // would nest a read inside a read for every contradiction on the shelf.
        var openByEntry = new java.util.HashMap<UUID, List<Object[]>>();
        jdbc.query("select source_object_type, source_object_id, target_object_type, target_object_id "
                        + "from knowledge_relationship where state = 'CONFIRMED' and relationship_type = 'CONTRADICTS' "
                        + "and (source_object_id = any(?::uuid[]) or target_object_id = any(?::uuid[]))",
                (java.sql.ResultSet rs) -> {
                    var sourceId = rs.getObject("source_object_id", UUID.class);
                    var targetId = rs.getObject("target_object_id", UUID.class);
                    if (entryIds.contains(sourceId)) {
                        openByEntry.computeIfAbsent(sourceId, k -> new ArrayList<>())
                                .add(new Object[] {rs.getString("target_object_type"), targetId});
                    }
                    if (entryIds.contains(targetId)) {
                        openByEntry.computeIfAbsent(targetId, k -> new ArrayList<>())
                                .add(new Object[] {rs.getString("source_object_type"), sourceId});
                    }
                }, ids, ids);

        var supersessions = new java.util.HashMap<UUID, Integer>();
        jdbc.query("select knowledge_id, count(*) as n from knowledge_version "
                        + "where knowledge_id = any(?::uuid[]) and state = 'SUPERSEDED' and validated_at > ? "
                        + "group by knowledge_id",
                (java.sql.ResultSet rs) -> {
                    supersessions.put(rs.getObject("knowledge_id", UUID.class), rs.getInt("n"));
                },
                ids, java.sql.Timestamp.from(now.minus(VOLATILITY_WINDOW_DAYS, ChronoUnit.DAYS)));

        // Readability is asked once per object however many contradictions it
        // is party to. The beliefs themselves are checked too: they were handed
        // in by the caller, and this method does not assume they were filtered,
        // so one the caller may not read is not reported on at all.
        var readable = new java.util.HashMap<UUID, Boolean>();
        java.util.function.BiPredicate<String, UUID> mayRead = (type, id) -> readable.computeIfAbsent(id, key -> {
                    try {
                        return relationships.endpointVisibleTo(
                                com.isc.edrak.graph.CanonicalObjectType.valueOf(type), key, caller);
                    } catch (IllegalArgumentException unknown) {
                        // A type this build does not know is an end it cannot vouch for.
                        return false;
                    }
                });

        var out = new ArrayList<AtRisk>();
        for (var v : confirmed) {
            var entryId = v.getEntry().getId();
            if (!caller.mayRead(v.getClassification())) {
                continue;
            }
            var openWith = openByEntry.getOrDefault(entryId, List.<Object[]>of()).stream()
                    .filter(end -> mayRead.test((String) end[0], (UUID) end[1]))
                    .map(end -> relationships.publicIdOf(
                            com.isc.edrak.graph.CanonicalObjectType.valueOf((String) end[0]), (UUID) end[1]))
                    .toList();
            Integer untilExpiry = v.getEffectiveTo() == null ? null
                    : (int) ChronoUnit.DAYS.between(today, v.getEffectiveTo());
            var verdict = atRisk(v.getEntry().getPublicId(), openWith.size(), openWith, untilExpiry,
                    supersessions.getOrDefault(entryId, 0));
            if (verdict != null) {
                out.add(verdict);
            }
        }
        return List.copyOf(out);
    }

    private long recalls(String publicId) {
        var n = jdbc.queryForObject(
                // The ? operator, written ?? because the JDBC driver reads a single
                // ? as a parameter marker and unescapes this to the operator before
                // the server sees it. It was jsonb_exists(...) for the same reason,
                // and that cost a sequential scan of every audit event ever written:
                // the planner matches a GIN index to the operator, never to the
                // function that means the same thing (V043).
                // EdrakQi's own memory check of a Helix challenge (ADR-100 part A) recalls too; that is EdrakQi
                // reading, not anyone relying on the belief, so it never counts towards standing.
                "select count(*) from audit_event where action = 'KNOWLEDGE_RECALLED' and detail -> 'returnedIds' ?? ? "
                        + "and not (actor_type = 'SYSTEM' and actor = ?)",
                Long.class, publicId, com.isc.edrak.challenge.ChallengeAssessments.CHECKED_BY);
        return n == null ? 0 : n;
    }

    private List<String> citedBy(UUID entryId, String publicId, CallerIdentity caller) {
        var out = new ArrayList<String>();
        // A citation is a statement by the citing version, so that version's
        // own state and label decide whether this caller may be told of it: a
        // proposal that cites this belief is a draft, whatever else the
        // experience has confirmed.
        jdbc.queryForList("select e.public_id, v.state, v.classification from experience_version v join experience e on e.id = v.experience_id "
                        + "where v.state in ('CONFIRMED','PROPOSED') and ? = any(v.knowledge_refs)", publicId)
                .stream().filter(row -> citerReadable(row, caller)).map(row -> row.get("public_id"))
                .forEach(id -> out.add(id + " (experience)"));
        jdbc.queryForList("select public_id, state, classification from decision_record where state in ('CONFIRMED','PROPOSED') and ? = any(knowledge_refs)",
                        publicId)
                .stream().filter(row -> citerReadable(row, caller))
                .forEach(row -> out.add(row.get("public_id") + " (decision)"));
        for (var r : relationships.confirmedOf(entryId, caller)) {
            if (r.getRelationshipType() == RelationshipType.CONTRADICTS) {
                continue;
            }
            var outgoing = r.getSourceObjectId().equals(entryId);
            var other = outgoing
                    ? relationships.publicIdOf(r.getTargetObjectType(), r.getTargetObjectId())
                    : relationships.publicIdOf(r.getSourceObjectType(), r.getSourceObjectId());
            out.add(other + " (" + (outgoing ? "" : "inverse ") + r.getRelationshipType().name().toLowerCase().replace('_', ' ') + ")");
        }
        return List.copyOf(out);
    }

    /**
     * Whether this caller may be told that this version cites the belief. An
     * unknown label is unreadable: what cannot be accounted for is withheld.
     */
    private static boolean citerReadable(java.util.Map<String, Object> row, CallerIdentity caller) {
        if (!"CONFIRMED".equals(row.get("state")) && !caller.mayReadProposals()) {
            return false;
        }
        try {
            return caller.mayRead(Classification.valueOf(String.valueOf(row.get("classification"))));
        } catch (IllegalArgumentException unknown) {
            return false;
        }
    }

    private Challenge challenge(UUID entryId, CallerIdentity caller) {
        var open = relationships.visibleTo(relationships.openContradictionsOf(entryId), caller);
        var openWith = open.stream().map(r -> {
            var outgoing = r.getSourceObjectId().equals(entryId);
            return outgoing ? relationships.publicIdOf(r.getTargetObjectType(), r.getTargetObjectId())
                    : relationships.publicIdOf(r.getSourceObjectType(), r.getSourceObjectId());
        }).toList();
        int forIt = 0, against = 0, undecided = 0;
        for (var r : relationships.visibleTo(relationships.resolvedContradictionsOf(entryId), caller)) {
            if (r.getResolvedInFavourOf() == null) {
                undecided++;
            } else if (r.getResolvedInFavourOf().equals(entryId)) {
                forIt++;
            } else {
                against++;
            }
        }
        return new Challenge(open.size(), forIt, against, undecided, openWith);
    }

    private Corroboration corroboration(KnowledgeVersion current) {
        var rows = jdbc.queryForList(
                "select a.kind, count(distinct a.id) as artifacts, count(*) as fragments from ("
                        + " select f.source_artifact_id from knowledge_version_source_ref r join source_fragment f on f.id = r.source_fragment_id where r.knowledge_version_id = ?"
                        + " union all"
                        + " select f.source_artifact_id from object_source_ref o join source_fragment f on f.id = o.source_fragment_id where o.object_type = 'KNOWLEDGE_VERSION' and o.object_id = ?"
                        + ") x join source_artifact a on a.id = x.source_artifact_id group by a.kind",
                current.getId(), current.getId());
        int documents = 0, conversations = 0, fragments = 0;
        for (var row : rows) {
            var kind = String.valueOf(row.get("kind"));
            var artifacts = ((Number) row.get("artifacts")).intValue();
            fragments += ((Number) row.get("fragments")).intValue();
            if ("CONVERSATION".equals(kind)) {
                conversations += artifacts;
            } else {
                documents += artifacts;
            }
        }
        return new Corroboration(documents, conversations, fragments);
    }
}
