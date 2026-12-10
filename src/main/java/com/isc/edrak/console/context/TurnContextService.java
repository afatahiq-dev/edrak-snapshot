package com.isc.edrak.console.context;

import com.isc.edrak.attention.AttentionService;
import com.isc.edrak.console.ConsoleChatSession;
import com.isc.edrak.common.QuotedData;
import com.isc.edrak.domain.DomainRegistryService;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Composes what a model is given for one turn (ADR-048).
 *
 * <p>Everything here is a read of the record — areas, what awaits a decision,
 * the experiences and how whole they are, the one in hand and what it lacks —
 * and every one of those reads is tens of milliseconds. A composition that
 * cost seconds would be paid on every turn by the person waiting, so what is
 * expensive is deliberately left out until it earns its place: recall over the
 * semantic memory stays a tool the model may ask for.
 *
 * <p>A failure here is never a failed turn: the conversation continues with
 * whatever was composed, down to nothing, exactly as it did before this
 * existed.
 */
@Component
public class TurnContextService {

    private static final Logger log = LoggerFactory.getLogger(TurnContextService.class);
    /** Enough experiences to see the shape of the portfolio, not so many that the turn is a list. */
    private static final int EXPERIENCES_SHOWN = 8;
    private static final int AWAITING_SHOWN = 3;
    private static final int GAPS_SHOWN = 4;
    /** Composition is worth a line in a turn, never a page. */
    private static final int COMPOSITION_SHOWN = 4;
    /** The longest name or title a turn carries; a longer one is cut and says so. */
    static final int NAME_CHARS = 200;

    /**
     * Words a person or an agent wrote — an area's name, an item's title, an
     * experience's name, a capability gap, an outcome's word — as a JSON string.
     * The turn's context is EdrakQi's own voice; written raw, a closing quote and
     * a line break are enough for stored words to step out of it and speak as
     * the room. EdrakQi's own words (kinds, states, facet titles, lifecycle
     * actors) are not passed through here.
     */
    private static String quoted(String words) {
        return QuotedData.json(words, NAME_CHARS);
    }

    private final ObjectProvider<DomainRegistryService> domains;
    private final ObjectProvider<AttentionService> attention;
    private final ObjectProvider<ExperienceJourneyService> journeys;
    private final ObjectProvider<com.isc.edrak.outcome.OutcomeCompositionService> composition;

    public TurnContextService(ObjectProvider<DomainRegistryService> domains, ObjectProvider<AttentionService> attention,
                              ObjectProvider<ExperienceJourneyService> journeys,
                              ObjectProvider<com.isc.edrak.outcome.OutcomeCompositionService> composition) {
        this.composition = composition;
        this.domains = domains;
        this.attention = attention;
        this.journeys = journeys;
    }

    /** How what this conversation produced stands now (10 December 2026); absent, it is told as it was produced. */
    private ObjectProvider<ProducedStanding> standing;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStanding(ObjectProvider<ProducedStanding> standing) {
        this.standing = standing;
    }

    public TurnContext compose(ConsoleChatSession session, CallerIdentity caller) {
        var started = System.nanoTime();
        // The four reads know nothing of each other, and the person waits
        // through all of them before the model is even asked. Done together,
        // the turn pays for the slowest rather than the sum.
        java.util.List<String> areas;
        TurnContext.Awaiting awaiting;
        java.util.List<TurnContext.Experience> experiences;
        TurnContext.InHand inHand;
        // Each read is timed where it runs. Timed at the point they are
        // collected instead, four reads racing each other report the slowest's
        // time against whichever was asked for first, and the warning names the
        // wrong one: for a while it blamed the areas, which cost under a
        // millisecond, for what the attention board was spending.
        var spent = new java.util.concurrent.ConcurrentHashMap<String, Long>();
        try (var together = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var areasRead = together.submit(timed("areas", spent, this::areas));
            var awaitingRead = together.submit(timed("awaiting", spent, () -> awaiting(caller)));
            var experiencesRead = together.submit(timed("experiences", spent, () -> experiences(caller)));
            var inHandRead = together.submit(timed("inHand", spent, () -> inHand(session, caller)));
            areas = get(areasRead, List.of());
            awaiting = get(awaitingRead, new TurnContext.Awaiting(0, List.of()));
            experiences = get(experiencesRead, List.of());
            inHand = get(inHandRead, (TurnContext.InHand) null);
        }
        var composed = new TurnContext(areas, awaiting, experiences, inHand, produced(session), audiences(session, caller));
        var total = (System.nanoTime() - started) / 1_000_000;
        // This runs on every turn, before the model is asked anything, and the
        // person waits through all of it. It was built to cost tens of
        // milliseconds; if it ever stops being that, it must say so rather than
        // hide inside the turn's total.
        if (total > 400) {
            log.warn("Composing the turn's context took {} ms — the areas {} ms, what awaits {} ms, "
                            + "{} experience(s) {} ms, the one in hand {} ms. This is paid on every turn.",
                    total, spent.getOrDefault("areas", 0L), spent.getOrDefault("awaiting", 0L),
                    experiences.size(), spent.getOrDefault("experiences", 0L), spent.getOrDefault("inHand", 0L));
        } else {
            log.debug("Composed the turn's context in {} ms ({} experiences).", total, experiences.size());
        }
        return composed;
    }

    /** One read, carrying how long it took, so the warning can name what was slow. */
    private <T> java.util.concurrent.Callable<T> timed(String part, java.util.Map<String, Long> spent,
                                                       java.util.concurrent.Callable<T> read) {
        return () -> {
            var at = System.nanoTime();
            try {
                return read.call();
            } finally {
                spent.put(part, (System.nanoTime() - at) / 1_000_000);
            }
        };
    }

    /** A read that failed is an empty read: the turn goes on with what it has. */
    private <T> T get(java.util.concurrent.Future<T> reading, T whenItCannot) {
        try {
            var value = reading.get();
            return value == null ? whenItCannot : value;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return whenItCannot;
        } catch (java.util.concurrent.ExecutionException failed) {
            log.debug("Turn context: one part could not be read: {}", failed.getMessage());
            return whenItCannot;
        }
    }

    private List<String> areas() {
        var registry = domains.getIfAvailable();
        if (registry == null) {
            return List.of();
        }
        try {
            return registry.confirmedDomains().stream()
                    .map(d -> quoted(d.getName() == null || d.getName().isBlank() ? d.getDomain().getCode() : d.getName()))
                    .toList();
        } catch (RuntimeException unreadable) {
            log.debug("Turn context: the areas could not be read: {}", unreadable.getMessage());
            return List.of();
        }
    }

    /** What waits for this person — their function's acts, and the Knowledge Office's if they hold it. */
    private TurnContext.Awaiting awaiting(CallerIdentity caller) {
        var service = attention.getIfAvailable();
        if (service == null) {
            return new TurnContext.Awaiting(0, List.of());
        }
        try {
            var function = caller.function() == null ? "" : caller.function().toUpperCase();
            var mine = service.forCaller(caller).items().stream()
                    .filter(item -> item.owner().contains(function) || "KNOWLEDGE_OFFICE".equals(function))
                    .toList();
            var examples = mine.stream().limit(AWAITING_SHOWN)
                    .map(item -> item.kind().toLowerCase().replace('_', ' ') + " " + quoted(item.title()))
                    .toList();
            return new TurnContext.Awaiting(mine.size(), examples);
        } catch (RuntimeException unreadable) {
            log.debug("Turn context: what awaits could not be read: {}", unreadable.getMessage());
            return new TurnContext.Awaiting(0, List.of());
        }
    }

    /**
     * The experiences and how whole each one is.
     *
     * <p>The readiness is read for each, together rather than in turn — the
     * question a person asks about a portfolio is "how whole is each of
     * these", and a turn that has to ask it of five experiences one after
     * another is the turn this exists to remove. Warm, each reading is a
     * query; cold, the critic computes once and is then reused until
     * something it rests on changes.
     */
    private List<TurnContext.Experience> experiences(CallerIdentity caller) {
        var review = journeys.getIfAvailable();
        if (review == null) {
            return List.of();
        }
        try {
            var summaries = review.all(caller).stream().limit(EXPERIENCES_SHOWN).toList();
            var out = new TurnContext.Experience[summaries.size()];
            try (var together = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                var running = new ArrayList<java.util.concurrent.Future<?>>();
                for (var i = 0; i < summaries.size(); i++) {
                    var at = i;
                    var summary = summaries.get(i);
                    running.add(together.submit(() -> out[at] = withReadiness(review, summary, caller)));
                }
                for (var future : running) {
                    try {
                        future.get();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } catch (java.util.concurrent.ExecutionException failed) {
                        log.debug("Turn context: one experience could not be read: {}", failed.getMessage());
                    }
                }
            }
            var list = new ArrayList<TurnContext.Experience>(summaries.size());
            for (var i = 0; i < summaries.size(); i++) {
                list.add(out[i] != null ? out[i] : experience(summaries.get(i), summaries.get(i).score(), summaries.get(i).scoreOf()));
            }
            return list;
        } catch (RuntimeException unreadable) {
            log.debug("Turn context: the experiences could not be read: {}", unreadable.getMessage());
            return List.of();
        }
    }

    private TurnContext.Experience withReadiness(ExperienceJourneyService review,
                                                 ExperienceJourneyService.Summary summary, CallerIdentity caller) {
        try {
            var readiness = review.journeyAsRecorded(summary.publicId(), caller).readiness();
            if (readiness == null) {
                return experience(summary, summary.score(), summary.scoreOf());
            }
            return experience(summary, readiness.covered(), readiness.of());
        } catch (RuntimeException unreadable) {
            return experience(summary, summary.score(), summary.scoreOf());
        }
    }

    /** One experience with its stored words quoted; an experience without an area has none. */
    private static TurnContext.Experience experience(ExperienceJourneyService.Summary summary, int covered, int of) {
        var area = summary.area() == null || summary.area().isBlank() ? null : quoted(summary.area());
        return new TurnContext.Experience(quoted(summary.name()), summary.state(), covered, of, area);
    }

    /**
     * The experience this conversation is about: the last one it revealed or
     * recorded. Read with its readiness — as recorded, never critiquing, so
     * a turn is never charged for the critic running cold.
     */
    private TurnContext.InHand inHand(ConsoleChatSession session, CallerIdentity caller) {
        var review = journeys.getIfAvailable();
        if (review == null || session == null) {
            return null;
        }
        var reference = session.produced().stream()
                .filter(p -> "EXPERIENCE".equalsIgnoreCase(p.kind()) && p.publicId() != null)
                .reduce((first, second) -> second)
                .map(com.isc.edrak.console.ConsoleChatSession.Produced::publicId)
                .orElse(null);
        if (reference == null) {
            return null;
        }
        try {
            var journey = review.journeyAsRecorded(reference, caller);
            var readiness = journey.readiness();
            if (readiness == null) {
                return new TurnContext.InHand(quoted(journey.name()), journey.state(), journey.score(), journey.scoreOf(),
                        List.of(), List.of(), null, List.of(), List.of());
            }
            var missing = readiness.facets().stream()
                    .filter(f -> !"COVERED".equalsIgnoreCase(f.status()))
                    .map(ExperienceJourneyService.FacetCoverage::title)
                    .toList();
            var gaps = readiness.gaps() == null ? List.<String>of()
                    : readiness.gaps().stream().limit(GAPS_SHOWN).map(TurnContextService::quoted).toList();
            var moves = journey.lifecycle() == null ? null
                    : journey.lifecycle().actor() + " — " + journey.lifecycle().moves();
            var standing = composition(reference);
            return new TurnContext.InHand(quoted(journey.name()), journey.state(), readiness.covered(), readiness.of(),
                    missing, gaps, moves, standing.dependsOn(), standing.ingredientOf());
        } catch (RuntimeException unreadable) {
            log.debug("Turn context: the experience in hand could not be read: {}", unreadable.getMessage());
            return null;
        }
    }

    /** How the experience in hand stands to the rest of the portfolio, in words. */
    private record Standing(List<String> dependsOn, List<String> ingredientOf) {
    }

    /**
     * What this experience takes from the portfolio and what the portfolio
     * takes from it — derived from the outcomes its steps require and produce,
     * never declared.
     *
     * <p>Here because it changes what the next sentence should be. A pain met
     * inside an experience three others depend on is one pain, not three, and
     * a model that cannot see that will propose the remedy three times. Bounded
     * and forgiving: composition is worth a line, never a page, and a portfolio
     * that cannot be read costs the turn nothing.
     */
    private Standing composition(String reference) {
        var reading = composition.getIfAvailable();
        if (reading == null) {
            return new Standing(List.of(), List.of());
        }
        var composed = reading.readingIfAssembled(reference);
        if (composed.isEmpty()) {
            return new Standing(List.of(), List.of());
        }
        try {
            var needs = composed.get().requires().stream()
                    .filter(required -> !required.producedBy().isEmpty())
                    .limit(COMPOSITION_SHOWN)
                    .map(required -> quoted(required.wordAsWritten()) + " — from "
                            + quoted(required.producedBy().getFirst().experienceCode()))
                    .toList();
            var feeds = reading.dependentsOf(reference).stream()
                    .limit(COMPOSITION_SHOWN)
                    .map(dependent -> quoted(dependent.experienceCode()) + " (needs " + quoted(dependent.wordAsWritten()) + ")")
                    .toList();
            return new Standing(needs, feeds);
        } catch (RuntimeException notComposable) {
            // No confirmed assembly, no register, nothing to say. An experience
            // without a flow is the normal early case, not a failure.
            log.debug("Turn context: composition could not be read for {}: {}", reference, notComposable.getMessage());
            return new Standing(List.of(), List.of());
        }
    }

    /**
     * What this conversation has already put on the record, so the model does not offer it twice, each with the
     * state it has now. A state that moved since it was produced says so in words: the earlier tool result is still
     * in the history, and the model has to be told which one is true (chat-a25e847b25-1, 10 December 2026: two
     * audiences confirmed on the Personas page were told to the owner as still unconfirmed).
     */
    private List<String> produced(ConsoleChatSession session) {
        if (session == null) {
            return List.of();
        }
        var all = session.produced();
        var recent = all.size() > 6 ? all.subList(all.size() - 6, all.size()) : all;
        Map<String, String> now = Map.of();
        var reader = standing == null ? null : standing.getIfAvailable();
        if (reader != null) {
            try {
                now = reader.now(recent);
            } catch (RuntimeException unreadable) {
                log.debug("Turn context: what this conversation produced could not be re-read: {}", unreadable.getMessage());
            }
        }
        var out = new ArrayList<String>();
        for (var p : recent) {
            var line = p.kind().toLowerCase() + " " + (p.publicId() == null ? "(not recorded)" : p.publicId());
            var current = p.publicId() == null ? null : now.get(p.publicId());
            if (current != null && p.state() != null && !current.equalsIgnoreCase(p.state())) {
                line += " (now " + current.toLowerCase() + "; it was " + p.state().toLowerCase()
                        + " when this conversation produced it, and an earlier tool result saying so is out of date)";
            } else if (current != null) {
                line += " (" + current.toLowerCase() + ", as the record stands now)";
            } else if (p.state() != null) {
                line += " (" + p.state().toLowerCase() + ")";
            }
            out.add(line);
        }
        return out;
    }

    /**
     * The audiences this conversation named, each as the record stands now (chat-a25e847b25-1, 10 December 2026:
     * two audiences it had proposed before it noted proposals of audiences, confirmed on the Personas page, were
     * still told to the owner as unconfirmed). Those already told among what it produced are not told twice; one
     * classified above this reader's clearance is not told at all; a code the record holds no audience for is told
     * as such, so the model stops writing it.
     */
    private List<String> audiences(ConsoleChatSession session, CallerIdentity caller) {
        if (session == null) {
            return List.of();
        }
        var reader = standing == null ? null : standing.getIfAvailable();
        if (reader == null) {
            return List.of();
        }
        try {
            var named = session.audiencesNamed();
            if (named == null || named.isEmpty()) {
                return List.of();
            }
            var producedIds = new java.util.HashSet<String>();
            session.produced().forEach(p -> producedIds.add(p.publicId()));
            var found = reader.audiences(named);
            var out = new ArrayList<String>();
            for (var name : named) {
                var audience = found.stream()
                        .filter(a -> name.equals(a.publicId()) || name.equals(a.code())).findFirst().orElse(null);
                if (audience == null) {
                    if (!name.startsWith("PSN-")) {
                        out.add(quoted(name) + " (no audience on the record has this code)");
                    }
                    continue;
                }
                if (producedIds.contains(audience.publicId()) || caller == null
                        || !caller.mayRead(audience.classification())) {
                    continue;
                }
                var line = audience.publicId() + " " + quoted(audience.code()) + " ("
                        + audience.state().toLowerCase() + ")";
                if (!out.contains(line)) {
                    out.add(line);
                }
            }
            return out;
        } catch (RuntimeException unreadable) {
            log.debug("Turn context: the audiences this conversation named could not be read: {}", unreadable.getMessage());
            return List.of();
        }
    }
}
