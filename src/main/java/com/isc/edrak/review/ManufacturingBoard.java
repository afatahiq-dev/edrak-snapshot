package com.isc.edrak.review;

import com.isc.edrak.domain.DomainRegistryService;
import com.isc.edrak.governance.AuditEventRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The manufacturing board: every experience, from every person and agent, at
 * the stage of the lifecycle it has reached — who made it, whose act it waits
 * on, since when, and what keeps it from the next stage.
 *
 * <p>Nothing here decides a stage. The stage is the one the experience's
 * journey reads ({@link ExperienceJourneyService#forBoard}); the blockers are
 * the journey's own readiness checks that fail; the awaited functions are the
 * confirmation authorities the domain registry names, as the attention board
 * reads them. What this class adds is only what the journey did not gather in
 * one place: the maker as the audit trail recorded it, and the time the
 * experience reached its stage.
 */
@Service
public class ManufacturingBoard {

    /**
     * Who made it. {@code kind} is HUMAN, AGENT or SYSTEM as the credential
     * that proposed it said; {@code actingForType}/{@code actingForId} are
     * read from the agent's relationship (session) open at that moment, and
     * are null where none was.
     */
    public record Maker(String subject, String kind, String agentId, String actingForType, String actingForId) {
    }

    /** For a REVEALED card: the conversation that revealed it, and the person whose conversation it is. */
    public record RevealedIn(String conversationId, String person, String counterpart, String openedAt) {
    }

    /**
     * One experience on the board.
     *
     * @param stage          the lifecycle code, as {@code /api/v1/journeys/{ref}} reads it
     * @param state          the version's own state (PROPOSED, CONFIRMED …); REVEALED for a reveal
     * @param awaiting       the functions whose act moves it on, from the domain registry; empty where nobody named is
     * @param awaitingActor  who acts next in the lifecycle's words, or the builder agent once it is handed over
     * @param since          when it reached this stage, as far as the record says; null when nothing says
     * @param daysAtStage    whole days since {@code since}, by this server's clock
     * @param blockers       what keeps it from the next stage, in the journey's words
     * @param pendingVersion a newer version proposed while this one stands confirmed (proposal readers only)
     * @param readyOn        audit item 8: CAPABILITIES, PROMISES or MIXED, as the readiness says; null when no step
     *                       was checked, and for a reveal
     * @param promisedCapabilities audit item 8: the accepted, unresolved gaps its readiness counted as covered; null
     *                       for a reveal
     */
    public record Card(String publicId, String code, String name, String stage, int stageOrder, String state, long version,
                       String area, List<String> domainCodes, int score, int scoreOf,
                       Maker maker, String madeAt, List<String> awaiting, String awaitingActor, String next,
                       String since, Long daysAtStage, List<String> blockers, Long pendingVersion, RevealedIn revealedIn,
                       String readyOn, ExperienceJourneyService.PromisedCapabilities promisedCapabilities) {
    }

    private final ExperienceJourneyService journeys;
    private final AuditEventRepository audit;
    private final DomainRegistryService domains;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public ManufacturingBoard(ExperienceJourneyService journeys, AuditEventRepository audit, DomainRegistryService domains,
                              JdbcTemplate jdbc, Clock clock) {
        this.journeys = journeys;
        this.audit = audit;
        this.domains = domains;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<Card> board(CallerIdentity caller) {
        var now = clock.instant();
        var confirmers = new HashMap<String, List<String>>();
        for (var d : domains.confirmedDomains()) {
            confirmers.put(d.getDomain().getCode(), d.getConfirmationAuthorities());
        }
        var out = new ArrayList<Card>();
        for (var read : journeys.forBoard(caller)) {
            out.add(cardOf(read, confirmers, now));
        }
        for (var r : journeys.unrecordedReveals(caller)) {
            out.add(cardOfReveal(r, now));
        }
        out.sort(Comparator.comparingInt(Card::stageOrder)
                .thenComparing(c -> c.since() == null ? "" : c.since()));
        return out;
    }

    private Card cardOf(ExperienceJourneyService.BoardRead read, Map<String, List<String>> confirmers, Instant now) {
        var v = read.version();
        var j = read.journey();
        var e = v.getExperience();
        var stage = j.lifecycle().state();

        // The maker: the proposal of this version, as the audit trail recorded the credential.
        var proposal = audit.findByObjectIdAndObjectTypeOrderByOccurredAtAsc(v.getId(), AuditService.OBJECT_EXPERIENCE_VERSION).stream()
                .filter(a -> "EXPERIENCE_PROPOSED".equals(a.getAction())).findFirst();
        var kind = proposal.map(a -> a.getActorType().name()).orElse(null);
        var agentId = proposal.map(a -> a.getAgentId()).orElse(null);
        var madeAt = proposal.map(a -> a.getOccurredAt()).orElse(v.getCreatedAt());
        String actingForType = null;
        String actingForId = null;
        if (proposal.isPresent() && proposal.get().getActorType() == ActorType.AGENT && agentId != null) {
            var session = jdbc.queryForList("SELECT acting_for_type, acting_for_id FROM agent_session "
                    + "WHERE agent_id = ? AND subject = ? AND opened_at <= ? AND (closed_at IS NULL OR closed_at >= ?) "
                    + "ORDER BY opened_at DESC LIMIT 1", agentId, v.getCreatedBy(), Timestamp.from(madeAt), Timestamp.from(madeAt));
            if (!session.isEmpty()) {
                actingForType = Objects.toString(session.get(0).get("acting_for_type"), null);
                actingForId = Objects.toString(session.get(0).get("acting_for_id"), null);
            }
        }
        var maker = new Maker(v.getCreatedBy(), kind, agentId, actingForType, actingForId);

        // Whose act moves it on.
        var readiness = j.readiness();
        var open = readiness == null ? null : readiness.buildRequests().stream()
                .filter(b -> !BuildRequestStore.WITHDRAWN.equals(b.state())).findFirst().orElse(null);
        var authorities = new LinkedHashSet<String>();
        for (var code : v.getDomainCodes()) {
            authorities.addAll(confirmers.getOrDefault(code, List.of()));
        }
        if (authorities.isEmpty() && v.getOwnerFunction() != null && !v.getOwnerFunction().isBlank()) {
            authorities.add(v.getOwnerFunction());
        }
        List<String> awaiting = switch (stage) {
            case "PROPOSED", "CONFIRMED", "READY", "LEARNING" -> List.copyOf(authorities);
            default -> List.of();
        };
        var awaitingActor = switch (stage) {
            case "HANDED_OVER", "BUILDING" -> open != null && open.addressedTo() != null ? open.addressedTo() : journeys.builder();
            default -> j.lifecycle().actor();
        };

        // Since when: the latest transition the record holds for this stage.
        Instant since = switch (stage) {
            case "PROPOSED" -> madeAt;
            case "CONFIRMED" -> v.getValidatedAt();
            case "READY" -> latest(v.getValidatedAt(),
                    journeys.latestAssembly(e).map(av -> av.getValidatedAt() != null ? av.getValidatedAt() : av.getCreatedAt()).orElse(null));
            case "HANDED_OVER" -> open == null ? null : instant(open.issuedAt());
            case "BUILDING" -> open == null ? null : instant(open.acknowledgedAt() != null ? open.acknowledgedAt() : open.issuedAt());
            case "RUNNING" -> jdbc.queryForObject("SELECT min(started_at) FROM episode WHERE experience_id = ?", Timestamp.class, e.getId()) instanceof Timestamp t ? t.toInstant() : null;
            case "LEARNING" -> jdbc.queryForObject("SELECT min(v.created_at) FROM learning l JOIN learning_version v ON v.learning_id = l.id WHERE l.experience_id = ?",
                    Timestamp.class, e.getId()) instanceof Timestamp t ? t.toInstant() : null;
            default -> v.getValidatedAt() != null ? v.getValidatedAt() : v.getCreatedAt();
        };

        return new Card(e.getPublicId(), e.getCode(), v.getName(), stage, j.lifecycle().order(), v.getState().name(), v.getVersion(),
                j.area(), List.copyOf(v.getDomainCodes()), j.score(), j.scoreOf(),
                maker, madeAt.toString(), awaiting, awaitingActor, j.lifecycle().moves(),
                since == null ? null : since.toString(), days(since, now), blockers(stage, j, open), read.pendingVersion(), null,
                readiness == null ? null : readiness.readyOn(), readiness == null ? null : readiness.promisedCapabilities());
    }

    /** What keeps it from the next stage: the journey's failing checks, or the act the lifecycle still waits for. */
    private List<String> blockers(String stage, ExperienceJourneyService.Journey j, BuildRequestStore.Row open) {
        var readiness = j.readiness();
        return switch (stage) {
            case "PROPOSED", "CONFIRMED" -> readiness == null ? List.of() : Stream.concat(
                            readiness.approval().checks().stream(), readiness.feasibility().checks().stream())
                    .filter(c -> !c.ok()).map(c -> c.label() + ": " + c.detail()).distinct().toList();
            case "READY" -> List.of("nobody has handed it to the builder yet");
            case "HANDED_OVER" -> List.of((open == null ? "the build request" : open.publicId()) + " waits for "
                    + (open == null ? journeys.builder() : open.addressedTo()) + " to acknowledge it");
            case "BUILDING" -> List.of("no run of it is recorded yet");
            case "RUNNING" -> List.of("no learning has been proposed from its runs yet");
            case "LEARNING" -> List.of("no newer version has been proposed from what was learned");
            default -> List.of();
        };
    }

    private Card cardOfReveal(ExperienceJourneyService.UnrecordedReveal r, Instant now) {
        var reveal = r.reveal() == null ? Map.<String, Object>of() : r.reveal();
        var area = reveal.get("area") instanceof String a ? a : "";
        var since = instant(r.openedAt());
        var revealed = ExperienceLifecycle.at("REVEALED");
        var blockers = new ArrayList<String>();
        blockers.add("not on the record: the person records it from the reveal card");
        if (area.isBlank()) {
            blockers.add("no area named: the area must be recognised before it can be recorded");
        }
        return new Card(ExperienceJourneyService.REVEAL_REF + r.chatId(), "", String.valueOf(reveal.getOrDefault("title", "(untitled reveal)")),
                "REVEALED", revealed.order(), "REVEALED", 0, area, List.of(), 0, 6,
                new Maker(r.openedBy(), ActorType.HUMAN.name(), null, null, null), r.openedAt(), List.of(), revealed.actor(), revealed.moves(),
                since == null ? null : since.toString(), days(since, now), List.copyOf(blockers), null,
                new RevealedIn(r.chatId(), r.openedBy(), r.counterpart(), r.openedAt()), null, null);
    }

    private static Instant latest(Instant a, Instant b) {
        return a == null ? b : b == null ? a : a.isAfter(b) ? a : b;
    }

    private static Instant instant(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(iso);
        } catch (RuntimeException notIso) {
            try {
                return java.time.OffsetDateTime.parse(iso).toInstant();
            } catch (RuntimeException neither) {
                try {
                    return Timestamp.valueOf(iso).toInstant();
                } catch (RuntimeException none) {
                    return null;
                }
            }
        }
    }

    private static Long days(Instant since, Instant now) {
        return since == null ? null : Math.max(0, Duration.between(since, now).toDays());
    }
}
