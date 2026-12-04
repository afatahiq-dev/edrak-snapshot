package com.isc.edrak.acquisition;

import com.isc.edrak.common.Classification;
import com.isc.edrak.experience.ExperienceRecallService;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.experience.SimilarExperienceQuery;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionTurnRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Which experiences a conversation is materially about (ARP-001 §3, §6.2;
 * ADR-065).
 *
 * <p>An open acquisition request is a question about one experience. Until
 * ADR-065 the question went to whichever enterprise conversation had the
 * experience's <em>domain</em> in its scope, and a domain is a filing
 * cabinet, not a subject: on 10 October 2026 a conversation about a social
 * takaful app, opened with {@code merchant} among ten domains, was handed the
 * advertising-space marketplace's eight open questions, and its customer's
 * sentences were filed as that marketplace's evidence.
 *
 * <p>A conversation is about an experience when one of these holds, and only
 * then:
 *
 * <ul>
 *   <li>{@link Basis#TOUCHED} — the conversation recalled, cited or proposed it
 *       ({@link AgentSession#hasTouched}, the §6.2 structural predicate);</li>
 *   <li>{@link Basis#ORIGIN} — the experience was proposed in this conversation;</li>
 *   <li>{@link Basis#NAMED} — its id is named in the conversation's stated intent
 *       or in one of its turns;</li>
 *   <li>{@link Basis#INTENT} — the conversation's stated intent (purpose,
 *       business_objective, current_pain_hypothesis, intended_outcome) recalls
 *       it through {@link ExperienceRecallService#findSimilar} among the first
 *       {@value #INTENT_TOP}, held to the calibrated noise floor (ADR-063).</li>
 * </ul>
 *
 * <p>Nothing else: not the domain scope, not how recently the conversation was
 * active. When none holds the answer is "not about it", and the request stays
 * on the record rather than in the conversation (ruling R-A4: silence over the
 * least-distant point).
 */
@Component
public class ConversationSubject {

    private static final Logger log = LoggerFactory.getLogger(ConversationSubject.class);

    /** How many recalled experiences a stated intent may be about. */
    static final int INTENT_TOP = 3;

    /** The context keys ELCP-001 §3 names as the conversation's stated intent. */
    static final List<String> INTENT_KEYS = List.of(
            "business_objective", "current_pain_hypothesis", "intended_outcome");

    public enum Basis { TOUCHED, ORIGIN, NAMED, INTENT }

    private final ExperienceRecallService recall;
    private final ExperienceVersionRepository versions;
    private final AgentSessionTurnRepository turns;
    private final Duration liveWindow;
    private final Clock clock;

    public ConversationSubject(ExperienceRecallService recall, ExperienceVersionRepository versions,
                               AgentSessionTurnRepository turns,
                               @Value("${edrak.acquisition.live-conversation-window:PT24H}") Duration liveWindow,
                               Clock clock) {
        this.recall = recall;
        this.versions = versions;
        this.turns = turns;
        this.liveWindow = liveWindow;
        this.clock = clock;
    }

    /**
     * What one conversation is about, asked once and then consulted per
     * experience. The intent search runs at most once, and only if a cheaper
     * basis did not already answer.
     */
    public View of(AgentSession session) {
        return new View(session, null);
    }

    /** The same, knowing the conversation an experience was proposed in. */
    public View of(AgentSession session, String originSessionPublicId) {
        return new View(session, originSessionPublicId);
    }

    /**
     * Whether a conversation is still being held: its last turn — or, with no
     * turn yet, its opening — is inside the live window.
     *
     * <p>Not {@code last_activity_at}. A resume refreshes that, and on 15 October
     * a session whose conversation had ended five days earlier was resuming in a
     * loop, so it was the "most recently active" conversation in the domain and
     * attracted every new proposal's questions. A turn is somebody speaking; a
     * resume is a socket reconnecting.
     */
    public boolean isBeingHeld(AgentSession session) {
        var last = turns.lastRecordedAt(session.getId());
        var since = last != null ? last : session.getOpenedAt();
        return since != null && !since.isBefore(clock.instant().minus(liveWindow));
    }

    /** When somebody last spoke in it, or when it opened; for choosing between two conversations of one agent. */
    public Instant lastSpokenIn(AgentSession session) {
        var last = turns.lastRecordedAt(session.getId());
        return last != null ? last : session.getOpenedAt();
    }

    /**
     * The experience as a person reads it — its name — or empty when the
     * conversation's clearance may not see it. A request about an experience
     * the conversation may not read is not offered to it, whatever else holds.
     */
    public Optional<String> titleFor(String experiencePublicId, Classification clearance) {
        var latest = latestStanding(experiencePublicId);
        if (latest == null) {
            return Optional.empty();
        }
        if (clearance != null && latest.getClassification() != null
                && !clearance.isAtLeastAsSensitiveAs(latest.getClassification())) {
            return Optional.empty();
        }
        return Optional.ofNullable(latest.getName()).or(() -> Optional.of(experiencePublicId));
    }

    private ExperienceVersion latestStanding(String experiencePublicId) {
        return versions.findByExperiencePublicId(experiencePublicId).stream()
                .filter(v -> v.getState() == LifecycleState.PROPOSED || v.getState() == LifecycleState.CONFIRMED)
                .max(Comparator.comparingLong(ExperienceVersion::getVersion))
                .orElse(null);
    }

    /** The stated intent as one text, or blank. */
    static String statedIntent(AgentSession session) {
        var parts = new ArrayList<String>();
        if (session.getPurpose() != null && !session.getPurpose().isBlank()) {
            parts.add(session.getPurpose().strip());
        }
        var context = session.getContext() == null ? Map.<String, Object>of() : session.getContext();
        for (var key : INTENT_KEYS) {
            if (context.get(key) instanceof String value && !value.isBlank()) {
                parts.add(value.strip());
            }
        }
        return String.join("\n", parts);
    }

    /** One conversation's subject, computed lazily. */
    public final class View {

        private final AgentSession session;
        private final String origin;
        private List<String> intentMatches;
        private String intentText;

        private View(AgentSession session, String origin) {
            this.session = session;
            this.origin = origin;
        }

        public AgentSession session() {
            return session;
        }

        /** Why this conversation is about the experience, or empty when it is not. */
        public Optional<Basis> basisFor(String experiencePublicId) {
            if (experiencePublicId == null || experiencePublicId.isBlank()) {
                return Optional.empty();
            }
            if (session.hasTouched(experiencePublicId)) {
                return Optional.of(Basis.TOUCHED);
            }
            if (origin != null && origin.equals(session.getPublicId())) {
                return Optional.of(Basis.ORIGIN);
            }
            if (intent().contains(experiencePublicId)
                    || turns.anyTurnNames(session.getId(), experiencePublicId)) {
                return Optional.of(Basis.NAMED);
            }
            if (intentMatches().contains(experiencePublicId)) {
                return Optional.of(Basis.INTENT);
            }
            return Optional.empty();
        }

        /**
         * Of the given experiences, those this conversation is about, best basis
         * first and, within INTENT, in recall order.
         */
        public Map<String, Basis> about(Set<String> experiencePublicIds) {
            var each = new LinkedHashMap<String, Basis>();
            for (var id : experiencePublicIds) {
                basisFor(id).ifPresent(basis -> each.put(id, basis));
            }
            var rank = intentMatches();
            var found = new LinkedHashMap<String, Basis>();
            each.entrySet().stream()
                    .sorted(Comparator.<Map.Entry<String, Basis>>comparingInt(e -> e.getValue().ordinal())
                            .thenComparingInt(e -> rank.indexOf(e.getKey()) < 0 ? Integer.MAX_VALUE
                                    : rank.indexOf(e.getKey())))
                    .forEach(e -> found.put(e.getKey(), e.getValue()));
            return found;
        }

        private String intent() {
            if (intentText == null) {
                intentText = statedIntent(session);
            }
            return intentText;
        }

        /**
         * The experiences the stated intent recalls, best first, at most
         * {@value #INTENT_TOP}, held to the calibrated floor. Searched as
         * EdrakQi, at the conversation's own clearance, with working memory —
         * nearly every experience ISC holds is still proposed.
         */
        private List<String> intentMatches() {
            if (intentMatches != null) {
                return intentMatches;
            }
            var text = intent();
            if (text.isBlank()) {
                intentMatches = List.of();
                return intentMatches;
            }
            try {
                var reader = new CallerIdentity("edrakqi", ActorType.SYSTEM, null, "PLATFORM",
                        session.getClearance() == null ? Classification.INTERNAL : session.getClearance(),
                        Set.of(CallerIdentity.SCOPE_READ, CallerIdentity.SCOPE_PROPOSE));
                intentMatches = recall.findSimilar(new SimilarExperienceQuery(text, null, List.of(), List.of(),
                                List.of(), List.of(), INTENT_TOP, true), reader).stream()
                        .map(ExperienceRecallService.SimilarExperience::canonicalPublicId)
                        .toList();
            } catch (RuntimeException failure) {
                // No answer is "not about it", never "about everything".
                log.debug("Could not read what {} is about from its stated intent: {}",
                        session.getPublicId(), failure.getMessage());
                intentMatches = List.of();
            }
            return intentMatches;
        }
    }
}
