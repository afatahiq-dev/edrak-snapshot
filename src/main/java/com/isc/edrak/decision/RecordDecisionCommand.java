package com.isc.edrak.decision;

import com.isc.edrak.common.Classification;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * A decision being recorded (specification section 6.1, MCP
 * {@code edrak.record_decision}).
 *
 * <p>{@code experienceRef} is optional: a decision may be about one experience,
 * or about the platform generally.
 */
public record RecordDecisionCommand(
        String title,
        String context,
        String decision,
        String rationale,
        List<Map<String, Object>> alternatives,
        String consequences,
        String experienceRef,
        List<String> knowledgeRefs,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction,
        LocalDate decidedOn,
        String supersedesDecisionRef) {

    public RecordDecisionCommand {
        alternatives = alternatives == null ? List.of() : List.copyOf(alternatives);
        knowledgeRefs = knowledgeRefs == null ? List.of() : List.copyOf(knowledgeRefs);
        domainCodes = domainCodes == null ? List.of() : List.copyOf(domainCodes);
        classification = classification == null ? Classification.INTERNAL : classification;
    }
}
