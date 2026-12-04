package com.isc.edrak.session.context;

import com.isc.edrak.outbox.EventType;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns one governed change into CONTEXT_UPDATE events for the open
 * sessions it is material to (§8.2). Deterministic: the topics are the
 * change's own domains; materiality is the event type, not the meaning.
 */
@Component
public class DomainContextRefresher {

    private static final Logger log = LoggerFactory.getLogger(DomainContextRefresher.class);

    /** The changes a domain context can go stale on. Proposals are not among them: they are not memory. */
    static final Set<EventType> MATERIAL = Set.of(
            EventType.KNOWLEDGE_CONFIRMED, EventType.KNOWLEDGE_SUPERSEDED, EventType.KNOWLEDGE_ARCHIVED,
            EventType.EXPERIENCE_CONFIRMED, EventType.EXPERIENCE_SUPERSEDED, EventType.EXPERIENCE_ARCHIVED,
            EventType.DECISION_CONFIRMED,
            EventType.RELATIONSHIP_CONFIRMED, EventType.RELATIONSHIP_ARCHIVED,
            EventType.PRINCIPLE_CONFIRMED, EventType.PRINCIPLE_SUPERSEDED,
            EventType.CAPABILITY_REGISTERED);

    private final DomainContextService contexts;
    private final AgentSessionService sessions;
    private final Counter pushed;
    private final Counter undeliverable;

    public DomainContextRefresher(DomainContextService contexts, AgentSessionService sessions, MeterRegistry meters) {
        this.contexts = contexts;
        this.sessions = sessions;
        this.pushed = Counter.builder("edrak.session.context.pushed").description("CONTEXT_UPDATE events written for governed changes (ARP-001 §8.2)").register(meters);
        this.undeliverable = Counter.builder("edrak.session.context.undeliverable").description("Governed changes the context routes could not fan out").register(meters);
    }

    public boolean isMaterial(CanonicalChanged changed) {
        return changed != null && MATERIAL.contains(changed.eventType());
    }

    public void fanOut(CanonicalChanged changed) {
        var topics = topicsOf(changed);
        if (topics.isEmpty()) {
            return;
        }
        var change = new LinkedHashMap<String, Object>();
        change.put("eventType", changed.eventType().name());
        change.put("objectType", changed.aggregateType());
        change.put("publicId", changed.aggregatePublicId());
        if (changed.aggregateVersion() != null) {
            change.put("version", changed.aggregateVersion());
        }
        var governanceState = stateOf(changed.eventType());
        for (var session : sessions.openSessions()) {
            var scope = scopeOf(session);
            var hit = topics.stream().filter(t -> t.equals("constitution") || t.equals("capability:*")
                    || scope.contains(t.substring(t.indexOf(':') + 1))).toList();
            if (hit.isEmpty()) {
                continue;
            }
            try {
                sessions.pushContextUpdate(session.getPublicId(), hit, change, governanceState,
                        changed.aggregatePublicId() == null ? List.of() : List.of(changed.aggregatePublicId()));
                pushed.increment();
            } catch (RuntimeException failure) {
                log.warn("Context update for {} not written to session {}: {}", changed.aggregatePublicId(),
                        session.getPublicId(), failure.getMessage());
            }
        }
    }

    public void undeliverable(CanonicalChanged changed) {
        undeliverable.increment();
        log.warn("Governed change {} could not be fanned out to sessions; packages are rebuilt on request.",
                changed == null ? "?" : changed.aggregatePublicId());
    }

    /** The invalidation topics of §8.1 this change falls under. */
    List<String> topicsOf(CanonicalChanged changed) {
        return switch (changed.aggregateType()) {
            case "CONSTITUTION_PRINCIPLE" -> List.of("constitution");
            case "CAPABILITY" -> List.of("capability:*");
            case "KNOWLEDGE" -> contexts.domainsOf("KNOWLEDGE", changed.aggregateId()).stream().map(d -> "knowledge:" + d).toList();
            case "EXPERIENCE" -> contexts.domainsOf("EXPERIENCE", changed.aggregateId()).stream().map(d -> "experience:" + d).toList();
            case "DECISION" -> contexts.domainsOf("DECISION", changed.aggregateId()).stream().map(d -> "decision:" + d).toList();
            case "RELATIONSHIP" -> contexts.domainsOf("RELATIONSHIP", changed.aggregateId()).stream().map(d -> "relationship:" + d).toList();
            default -> List.of();
        };
    }

    private static Set<String> scopeOf(AgentSession session) {
        var scope = new java.util.LinkedHashSet<>(session.getDomainScope());
        if (session.getContext().get("business_domain") instanceof List<?> l) {
            l.forEach(d -> scope.add(String.valueOf(d)));
        }
        return scope;
    }

    private static String stateOf(EventType type) {
        var name = type.name();
        return name.substring(name.lastIndexOf('_') + 1);
    }
}
