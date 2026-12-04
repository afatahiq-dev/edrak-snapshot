package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.decision.RecordDecisionCommand;
import jakarta.validation.constraints.NotBlank;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * A decision being recorded (section 6.1).
 *
 * <p>Context, decision and rationale are all required. A decision recorded
 * without its rationale keeps the outcome and discards the reasoning, which is
 * the half a later reader needs in order to judge whether it still holds.
 */
public record RecordDecisionRequest(
        @NotBlank String title,
        @NotBlank String context,
        @NotBlank String decision,
        @NotBlank String rationale,
        List<Map<String, Object>> alternatives,
        String consequences,
        String experienceRef,
        List<String> knowledgeRefs,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction,
        LocalDate decidedOn,
        String supersedesDecisionRef) {

    public RecordDecisionCommand toCommand() {
        return new RecordDecisionCommand(title, context, decision, rationale, alternatives,
                consequences, experienceRef, knowledgeRefs, domainCodes, classification,
                ownerFunction, decidedOn, supersedesDecisionRef);
    }
}
