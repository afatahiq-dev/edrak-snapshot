package com.isc.edrak.directed;

import com.isc.edrak.common.Classification;
import com.isc.edrak.enrichment.EnrichmentAnswered;
import com.isc.edrak.enrichment.EnrichmentDispatcher;
import com.isc.edrak.enrichment.EnrichmentRequest;
import com.isc.edrak.enrichment.EnrichmentRequestRepository;
import com.isc.edrak.enrichment.EnrichmentStatus;
import com.isc.edrak.enrichment.EnrichmentSuggestionRepository;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.objective.InteractionObjectiveRepository;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import com.isc.edrak.suggestion.HelixSuggestionView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Helix inside a directed session (BAIP-001 §13; ADR-057): the session's
 * suggestion pool.
 *
 * <ul>
 *   <li>When the map gains an experience reference, EdrakQi asks for automatic
 *       enrichment through the existing dispatcher, which keeps its own rules:
 *       once per version and kind, the hourly limit, the ceiling, never an
 *       external agent's own version (ADR-053 amendment 1). Only the
 *       experience's id and version are handed over: nothing the expert said
 *       goes to Helix (EOC-001 art. 11).</li>
 *   <li>What Helix answered about an experience on the map lands in the pool as
 *       a {@code suggestion} event and under the map's
 *       {@code suggestionsNotYetPutToTheExpert}, with what each suggestion is
 *       and where Helix says it is found kept in the session's memory, so a
 *       later directive can read it without a call.</li>
 *   <li>Helix's pains, experiences and knowledge are suggestions since the
 *       owner's decision of 18 October 2026 ({@link HelixSuggestionRegister}):
 *       each lands as its own pool entry under its {@code SUG-} ref, so a
 *       PUT_SUGGESTION puts one suggestion, and the expert's answer settles
 *       that one (AFFIRMED through a proposal in the expert's words, DECLINED,
 *       NOT_HEARD). What else the answer holds that is still a proposal (a
 *       transaction pattern, a pain's weight) lands under the {@code ENR-} ref
 *       as before.</li>
 * </ul>
 *
 * <p>Never on the directive's path: everything here runs after a commit, on
 * the issuer's actor system or the enrichment actors, each landing one short
 * transaction under the session's row lock. A suggestion is never evidence;
 * a PUT_SUGGESTION may put it to the expert, and the expert's answer is the
 * evidence (§12.3).
 */
@Component
public class SessionSuggestionPool {

    private static final Logger log = LoggerFactory.getLogger(SessionSuggestionPool.class);

    /** The sessions a suggestion may still land in. */
    private static final Set<DirectedState> LIVE = EnumSet.of(DirectedState.BRIEFED, DirectedState.ACTIVE,
            DirectedState.PAUSED, DirectedState.CLOSING);

    /** Where the session's memory keeps the pool's entries (working memory, beside the map). */
    static final String POOL = "suggestionPool";
    static final String STANDING = "an outside suggestion (Helix, EXTERNAL_AGENT, confidence 0.5): never evidence, "
            + "never ISC's knowledge, never the expert's words";

    private final DirectedSessionRepository repository;
    private final AgentSessionService sessions;
    private final ObjectProvider<EnrichmentDispatcher> dispatcher;
    private final EnrichmentRequestRepository requests;
    private final EnrichmentSuggestionRepository suggestions;
    private final ExperienceRepository experiences;
    private final InteractionObjectiveRepository objectives;
    private final DirectiveIssuer issuer;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final DirectedMetrics metrics;
    private final ObjectProvider<HelixSuggestionRegister> register;

    public SessionSuggestionPool(DirectedSessionRepository repository, AgentSessionService sessions,
                                 ObjectProvider<EnrichmentDispatcher> dispatcher, EnrichmentRequestRepository requests,
                                 EnrichmentSuggestionRepository suggestions, ExperienceRepository experiences,
                                 InteractionObjectiveRepository objectives, DirectiveIssuer issuer, JdbcTemplate jdbc,
                                 PlatformTransactionManager transactions, Clock clock, DirectedMetrics metrics,
                                 ObjectProvider<HelixSuggestionRegister> register) {
        this.metrics = metrics;
        this.register = register;
        this.repository = repository;
        this.sessions = sessions;
        this.dispatcher = dispatcher;
        this.requests = requests;
        this.suggestions = suggestions;
        this.experiences = experiences;
        this.objectives = objectives;
        this.issuer = issuer;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /**
     * The session's map names this experience (ADR-057). Called after the commit that put it there, off the
     * directive's path: asks Helix through the dispatcher's own rules, and lands what Helix already answered
     * about it.
     */
    public void experienceNamed(String sessionPublicId, String experienceRef, long version) {
        var experience = experiences.findByPublicId(experienceRef).orElse(null);
        if (experience == null) {
            return;
        }
        var d = dispatcher.getIfAvailable();
        if (d != null) {
            d.automatic(experience.getId(), version);
        }
        for (var request : requests.findByExperienceIdOrderByRequestedAtDesc(experience.getId())) {
            if (request.getStatus() == EnrichmentStatus.ANSWERED) {
                land(sessionPublicId, request);
            }
        }
    }

    /** At open, the map may already name experiences (§10.3: one shared map): each is named again here. */
    public void mapOpened(String sessionPublicId, List<Map<String, Object>> experienceRefs) {
        for (var e : experienceRefs) {
            var version = e.get("version") instanceof Number n ? n.longValue() : 1L;
            experienceNamed(sessionPublicId, String.valueOf(e.get("ref")), version);
        }
    }

    /** Helix answered about an experience: every live directed session whose map names it hears, off the directive path. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAnswered(EnrichmentAnswered answered) {
        issuer.offTheDirectivePath("suggestion pool for " + answered.request(), () -> deliver(answered));
    }

    void deliver(EnrichmentAnswered answered) {
        var request = requests.findByPublicId(answered.request()).orElse(null);
        if (request == null) {
            return;
        }
        for (var d : repository.findByStateInOrderByOpenedAtDesc(LIVE)) {
            var refs = new DecompositionMap(d.getDecompositionMap()).experienceRefs();
            if (refs.contains(answered.experienceRef())) {
                land(d.getSessionPublicId(), request);
            }
        }
    }

    /** One answered request into one session's pool: one short transaction under its row lock. */
    void land(String sessionPublicId, EnrichmentRequest request) {
        var entries = entriesOf(request);
        if (entries.isEmpty()) {
            return;
        }
        try {
            tx.executeWithoutResult(status -> {
                var d = repository.lock(sessionPublicId).orElse(null);
                if (d == null || !LIVE.contains(d.getState())) {
                    return;
                }
                if (!underCeiling(d)) {
                    return;
                }
                for (var entry : entries) {
                    landOne(sessionPublicId, d, String.valueOf(entry.get("ref")), entry);
                }
            });
        } catch (RuntimeException failed) {
            log.warn("{}: suggestion {} did not land in the pool: {}", sessionPublicId, request.getPublicId(),
                    failed.getMessage());
        }
    }

    /** One pool entry, under the row lock {@link #land} holds: listed once, said once, never once it was put. */
    @SuppressWarnings("unchecked")
    private void landOne(String sessionPublicId, DirectedSession d, String ref, Map<String, Object> entry) {
        var map = new DecompositionMap(JsonPatch.copy(d.getDecompositionMap()));
        if (map.suggestionPut(ref)) {
            return;
        }
        var state = new LinkedHashMap<>(d.getGuardState());
        var pool = new ArrayList<Map<String, Object>>(state.get(POOL) instanceof List<?> l
                ? (List<Map<String, Object>>) l : List.of());
        var known = pool.stream().anyMatch(p -> ref.equals(p.get("ref")));
        if (!known) {
            pool.add(entry);
            state.put(POOL, pool);
            d.guardState(state);
        }
        var added = map.addSuggestion(ref);
        if (added) {
            d.map(JsonPatch.copy(map.map()));
            sessions.speak(sessionPublicId, SessionEventType.MAP, Map.of("version", d.getMapVersion(),
                    "patch", map.operations(), "evidence", ref), null, List.of());
        }
        if (added || !known) {
            metrics.suggestion("LANDED");
            var payload = new LinkedHashMap<String, Object>(entry);
            payload.put("putToTheExpert", false);
            payload.put("note", "Lands in the suggestion pool. A PUT_SUGGESTION directive may put it to the "
                    + "expert as an outside suggestion; until then it is not said, quoted or proposed.");
            sessions.speak(sessionPublicId, SessionEventType.SUGGESTION, payload, ref, List.of(ref));
        }
    }

    /**
     * What the pool keeps for a request: one entry per Helix suggestion it filed ({@code SUG-}), and one entry
     * under the {@code ENR-} ref for what else it holds that is still a proposal.
     */
    private List<Map<String, Object>> entriesOf(EnrichmentRequest request) {
        var experience = request.getExperienceId() == null ? null
                : experiences.findById(request.getExperienceId()).map(e -> e.getPublicId()).orElse(null);
        var out = new ArrayList<Map<String, Object>>();
        for (var s : suggestionsOf(request, experience)) {
            var item = new LinkedHashMap<String, Object>();
            item.put("kind", s.kind().name());
            item.put("ref", s.ref());
            item.put("what", s.text() == null ? "" : s.text());
            item.put("seenIn", s.seenIn());
            var entry = new LinkedHashMap<String, Object>();
            entry.put("ref", s.ref());
            entry.put("kind", request.getKind().name());
            entry.put("suggestionKind", s.kind().name());
            entry.put("enrichment", request.getPublicId());
            entry.put("about", experience == null ? null : experience + "@" + request.getExperienceVersion());
            entry.put("items", List.of(item));
            entry.put("standing", STANDING);
            entry.put("landedAt", clock.instant().toString());
            out.add(entry);
        }
        var proposals = entryOf(request, experience);
        if (proposals != null) {
            out.add(proposals);
        }
        return out;
    }

    /** The suggestions this request filed, as the register holds them; none when no register is deployed. */
    private List<HelixSuggestionView> suggestionsOf(EnrichmentRequest request, String experience) {
        var registry = register.getIfAvailable();
        if (registry == null) {
            return List.of();
        }
        try {
            return registry.list(new HelixSuggestionRegister.Filter(null, experience, null, null, 200),
                            com.isc.edrak.security.CallerIdentity.system("edrakqi")).stream()
                    .filter(s -> request.getPublicId().equals(s.enrichmentRef()))
                    .filter(s -> s.classification() == null
                            || !s.classification().isAtLeastAsSensitiveAs(Classification.CONFIDENTIAL))
                    .toList();
        } catch (RuntimeException unread) {
            log.warn("The suggestions of {} were not read for the pool: {}", request.getPublicId(), unread.getMessage());
            return List.of();
        }
    }

    /** The request's rows that are still proposals (never a {@code SUG-}), each with what it is and where it is found. */
    private Map<String, Object> entryOf(EnrichmentRequest request, String experience) {
        var rows = suggestions.findByRequestIdOrderByObjectKindAscPositionAsc(request.getId()).stream()
                .filter(row -> row.getObjectRef() != null && !row.getObjectRef().startsWith("SUG-")).toList();
        if (rows.isEmpty()) {
            return null;
        }
        var items = new ArrayList<Map<String, Object>>();
        for (var row : rows) {
            var item = new LinkedHashMap<String, Object>();
            item.put("kind", row.getObjectKind().name());
            item.put("ref", row.getObjectRef());
            item.put("version", row.getObjectVersion());
            item.put("what", what(row.getObjectKind(), row.getObjectRef(), row.getObjectVersion()));
            item.put("seenIn", row.getSeenIn().stream().map(s -> String.join(", ", s.values())).toList());
            items.add(item);
        }
        var entry = new LinkedHashMap<String, Object>();
        entry.put("ref", request.getPublicId());
        entry.put("kind", request.getKind().name());
        entry.put("about", experience == null ? null : experience + "@" + request.getExperienceVersion());
        entry.put("items", items);
        entry.put("standing", STANDING);
        entry.put("landedAt", clock.instant().toString());
        return entry;
    }

    private String what(com.isc.edrak.enrichment.EnrichmentSuggestion.ObjectKind kind, String ref, long version) {
        // By name, with a default: a kind this pool does not read here (a suggestion) is the register's.
        var sql = switch (kind.name()) {
            case "EXPERIENCE" -> "select v.name from experience_version v join experience e on e.id = v.experience_id "
                    + "where e.public_id = ? and v.version = ?";
            case "PAIN", "PAIN_WEIGHT" -> "select v.statement from pain_version v join pain p on p.id = v.pain_id "
                    + "where p.public_id = ? and v.version = ?";
            case "TRANSACTION_PATTERN" -> "select v.name from transaction_pattern_version v join transaction_pattern t "
                    + "on t.id = v.pattern_id where t.public_id = ? and v.version = ?";
            case "KNOWLEDGE" -> "select v.title from knowledge_version v join knowledge_entry k on k.id = v.knowledge_id "
                    + "where k.public_id = ? and v.version = ?";
            // V099: one of Helix's suggestions, written once, so its only version is 1.
            case "SUGGESTION" -> "select s.text from helix_suggestion s where s.public_id = ? and ? = 1";
            default -> null;
        };
        return sql == null ? "" : jdbc.queryForList(sql, String.class, ref, version).stream().findFirst().orElse("");
    }

    /** Helix's suggestions are INTERNAL: a session held under a lower ceiling takes none (EOC-001 art. 11). */
    private boolean underCeiling(DirectedSession d) {
        return objectives.findByPublicIdAndVersion(d.getObjectiveRef(), d.getObjectiveVersion())
                .map(o -> o.getClassificationCeiling().isAtLeastAsSensitiveAs(Classification.INTERNAL))
                .orElse(false);
    }

    /** The pool's entries not yet put to the expert, as a directive's context reads them. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> notYetPut(Map<String, Object> guardState, DecompositionMap map) {
        var waiting = map.suggestionsNotYetPut();
        if (waiting.isEmpty() || !(guardState.get(POOL) instanceof List<?> l)) {
            return List.of();
        }
        var out = new ArrayList<Map<String, Object>>();
        for (var p : (List<Map<String, Object>>) l) {
            if (waiting.contains(String.valueOf(p.get("ref")))) {
                out.add(p);
            }
        }
        return out;
    }
}
