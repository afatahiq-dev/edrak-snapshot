package com.isc.edrak.session.intervention;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.QuotedData;
import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.OneConversationEach;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import com.isc.edrak.suggestion.HelixSuggestionView;
import com.isc.edrak.suggestion.HelixSuggestionsLanded;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * EdrakQi tells Labeeb that Helix has suggestions for the area it is talking
 * in (owner, 18 October 2026: people sometimes do not know exactly which pain
 * to remove, and Helix's surveys and knowledge can guide them). One
 * {@code SUGGESTED_PROBE}: INFO, never blocking, deliverable once (ADR-066),
 * carrying the area's top open suggestions and the words that say what they
 * are — ask openly; never offer one as fact.
 *
 * <p><strong>When.</strong> As a conversation opens in an area with open
 * suggestions, and when new suggestions land in an area
 * ({@link HelixSuggestionsLanded}). A suspended conversation hears it too:
 * the notice is on its log, and a resume replays it.
 *
 * <p><strong>Once per session and area.</strong> The primary object is the
 * area ({@code area:<code>}) at the standing {@code SUGGESTION}, so
 * {@link InterventionService}'s §6.2 deduplication says it once in a
 * conversation, however many suggestions land later; the newer ones are in the
 * session package and {@code edrak.recall_suggestions}.
 *
 * <p><strong>No storm.</strong> Suggestions landing reach one conversation per
 * agent in the area ({@link OneConversationEach}), never every conversation an
 * agent holds; every other conversation hears as it opens. Agents in a free
 * conversation are told — the enterprise's, and since 19 October 2026 a
 * business agent's relationship too (ADR-069: Nawaar puts Helix's worldwide
 * suggestions to the experts; the owner chose MCP for Nawaar) — each only the
 * suggestions its session's clearance may read. A directed session's
 * suggestions are its pool's, put by directive (BAIP-001 §13).
 */
@Component
public class SuggestedProbe {

    /** ADR-106 stage 1: an agent whose conversation EdrakQi does not read. Null in a unit test: every one is read. */
    private com.isc.edrak.session.ConversationReading reading;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReading(com.isc.edrak.session.ConversationReading reading) {
        this.reading = reading;
    }

    private static final Logger log = LoggerFactory.getLogger(SuggestedProbe.class);

    public static final String TYPE = "SUGGESTED_PROBE";
    public static final String STANDING = "SUGGESTION";
    static final String AREA = "area:";
    static final int TOP = 5;
    private static final Set<AgentClass> TOLD = Set.of(AgentClass.ENTERPRISE_AGENT, AgentClass.HUMAN_MEDIATED_AGENT,
            AgentClass.BUSINESS_AGENT);

    private final InterventionService interventions;
    private final AgentSessionService sessions;
    private final ObjectProvider<HelixSuggestionRegister> register;
    private final DirectedSessionRepository directed;
    private final com.isc.edrak.session.AgentSessionRepository sessionRows;
    private final Clock clock;
    private com.isc.edrak.session.area.AreaMisfits misfits;

    /** Optional, so the unit tests that build this by hand need not. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setMisfits(com.isc.edrak.session.area.AreaMisfits misfits) {
        this.misfits = misfits;
    }

    public SuggestedProbe(InterventionService interventions, AgentSessionService sessions,
                          ObjectProvider<HelixSuggestionRegister> register, DirectedSessionRepository directed,
                          com.isc.edrak.session.AgentSessionRepository sessionRows, Clock clock) {
        this.interventions = interventions;
        this.sessions = sessions;
        this.register = register;
        this.directed = directed;
        this.sessionRows = sessionRows;
        this.clock = clock;
    }

    // As a conversation opens, AreaFitOnOpen offers each declared area's suggestions, or says the area does not
    // cover what the conversation is about and offers nothing in its name (owner, 7 November 2026).

    /** After the register's commit; it may publish with no transaction open, hence the fallback. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLanded(HelixSuggestionsLanded landed) {
        if (landed.areaCodes() == null || register.getIfAvailable() == null) {
            return;
        }
        var open = sessions.openSessions();
        for (var area : new LinkedHashSet<>(landed.areaCodes())) {
            if (area == null) {
                continue;
            }
            var candidates = open.stream().filter(s -> told(s, area)).toList();
            for (var session : OneConversationEach.from(candidates)) {
                safely(session.getPublicId(), area);
            }
        }
    }

    private boolean told(AgentSession s, String area) {
        return TOLD.contains(s.getAgentClass()) && !com.isc.edrak.session.ConversationReading.off(reading, s)
                && s.getDomainScope() != null && s.getDomainScope().contains(area)
                && directed.findBySessionPublicId(s.getPublicId()).isEmpty()
                && (misfits == null || !misfits.misfit(s.getPublicId(), area));
    }

    private void safely(String sessionPublicId, String area) {
        try {
            probe(sessionPublicId, area);
        } catch (RuntimeException failure) {
            // Guidance never fails the conversation it was meant for.
            log.warn("{}: Helix's suggestions in {} were not offered: {}", sessionPublicId, area, failure.getMessage());
        }
    }

    /** @return the intervention raised, or null when there is nothing to say or it was already said here */
    public Intervention probe(String sessionPublicId, String area) {
        var registry = register.getIfAvailable();
        if (registry == null || area == null || area.isBlank()) {
            return null;
        }
        if (directed.findBySessionPublicId(sessionPublicId).isPresent() || com.isc.edrak.session.ConversationReading.off(reading, sessionPublicId)) {
            return null;
        }
        // At most INTERNAL, and never above what the conversation itself may read.
        var clearance = sessionRows.findByPublicId(sessionPublicId).map(AgentSession::getClearance)
                .filter(c -> !c.isAtLeastAsSensitiveAs(Classification.INTERNAL)).orElse(Classification.INTERNAL);
        var top = registry.list(new HelixSuggestionRegister.Filter(area, null, null, null, TOP),
                        CallerIdentity.system("edrakqi")).stream()
                .filter(s -> s.classification() == null || clearance.isAtLeastAsSensitiveAs(s.classification()))
                .limit(TOP).toList();
        if (top.isEmpty()) {
            return null;
        }
        var refs = new ArrayList<String>();
        refs.add(AREA + area);
        top.forEach(s -> refs.add(s.ref()));
        var provenance = top.stream().map(HelixSuggestionView::enrichmentRef).filter(r -> r != null && !r.isBlank())
                .distinct().toList();
        return interventions.raise(sessionPublicId, new InterventionService.Request(TYPE, InterventionService.INFO,
                "Helix (an outside agent) has open suggestions for " + area + ", the area this conversation is in "
                        + "(owner, 18 October 2026): guidance for what to ask, never evidence",
                message(area, top), refs, provenance, STANDING, "NONE", null, List.of(), clock.instant(),
                detail(area, top)));
    }

    static Map<String, Object> detail(String area, List<HelixSuggestionView> top) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("area", area);
        var items = new ArrayList<Map<String, Object>>();
        for (var s : top) {
            var item = new LinkedHashMap<String, Object>();
            item.put("ref", s.ref());
            item.put("kind", s.kind() == null ? null : s.kind().name());
            item.put("text", s.text());
            item.put("seenIn", s.seenIn());
            item.put("enrichmentRef", s.enrichmentRef());
            item.put("affirmedBy", s.affirmedBy());
            item.put("declinedBy", s.declinedBy());
            items.add(item);
        }
        detail.put("suggestions", items);
        detail.put("standing", "Helix's suggestions: not anyone's words, not ISC's knowledge");
        detail.put("how", "ask openly; never offer it as fact");
        return detail;
    }

    private static String message(String area, List<HelixSuggestionView> top) {
        var said = new StringBuilder("Helix, an outside agent, suggests what people in ").append(area)
                .append(" may meet. These are its suggestions, not anyone's words and not ISC's knowledge: ask "
                        + "openly; never offer it as fact. ");
        for (var s : top) {
            said.append(s.ref()).append(' ').append(QuotedData.json(s.text() == null ? "" : s.text(), 160))
                    .append("; ");
        }
        said.append("When the person does not know which pain to name, ask about what happens to them around these, "
                + "in their words. When their own words answer one, bring them with edrak.propose_pain, "
                + "edrak.propose_experience or edrak.propose_transaction_pattern and inspiredBy; when they do not "
                + "recognise it, say so with edrak.suggestion_outcome.");
        return said.toString();
    }
}
