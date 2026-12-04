package com.isc.edrak.session.intervention;

import java.util.List;
import java.util.Map;

/**
 * The intervention envelope of ARP-001 v1.1 §6.1. Everything a person or an
 * agent needs to act: what kind, how urgent, which rule fired (in words),
 * which governed objects with their standing, and what is asked.
 *
 * <p>{@code phase} is {@code DETERMINISTIC} for every intervention this
 * deployment emits: each one reports what governed state already says,
 * never what EdrakQi infers from the conversation (scenario A14).
 */
public record Intervention(
        String interventionId,
        String sessionId,
        String type,
        String phase,
        String priority,
        Trigger trigger,
        String message,
        InstitutionalContext institutionalContext,
        RequiredAction requiredAction,
        boolean blocksProgress,
        String createdAt,
        Map<String, Object> detail) {

    /** The envelope without a detail: every intervention before PAIN_WEIGHED (fix 3). */
    public Intervention(String interventionId, String sessionId, String type, String phase, String priority,
                        Trigger trigger, String message, InstitutionalContext institutionalContext,
                        RequiredAction requiredAction, boolean blocksProgress, String createdAt) {
        this(interventionId, sessionId, type, phase, priority, trigger, message, institutionalContext,
                requiredAction, blocksProgress, createdAt, null);
    }

    public record Trigger(List<String> sourceTurnIds, List<String> detectedConceptIds, String rule) {
    }

    public record InstitutionalContext(List<String> knowledgeRefs, List<String> provenanceRefs, String standing) {
    }

    public record RequiredAction(String actionType, String authorityScope) {
    }

    public static final String PHASE_DETERMINISTIC = "DETERMINISTIC";
    /** Phase 2: inferred from the conversation by a qualified evaluator. Emitted by no deployment until WP3 qualifies. */
    public static final String PHASE_SEMANTIC = "SEMANTIC";

    /**
     * The §6.1 envelope as the event carries it. {@code detail} — structured
     * facts the message states in words, for an agent that reads fields rather
     * than prose — is present only when the intervention has one, so every
     * envelope without it is byte-for-byte what it was.
     */
    public Map<String, Object> asPayload() {
        var payload = new java.util.LinkedHashMap<String, Object>(Map.of(
                "interventionId", interventionId,
                "type", type,
                "phase", phase,
                "priority", priority,
                "trigger", Map.of("sourceTurnIds", trigger.sourceTurnIds(), "detectedConceptIds", trigger.detectedConceptIds(),
                        "rule", trigger.rule()),
                "message", message,
                "institutionalContext", Map.of("knowledgeRefs", institutionalContext.knowledgeRefs(),
                        "provenanceRefs", institutionalContext.provenanceRefs(),
                        "standing", institutionalContext.standing() == null ? "" : institutionalContext.standing()),
                "requiredAction", Map.of("actionType", requiredAction.actionType(),
                        "authorityScope", requiredAction.authorityScope() == null ? "" : requiredAction.authorityScope()),
                "blocksProgress", blocksProgress,
                "createdAt", createdAt));
        if (detail != null && !detail.isEmpty()) {
            payload.put("detail", detail);
        }
        return payload;
    }
}
