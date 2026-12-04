package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.knowledge.KnowledgeType;
import com.isc.edrak.knowledge.ProposeKnowledgeCommand;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * A knowledge proposal. {@code domainCodes} is mandatory because the authority
 * gate is expressed in domains: knowledge that belongs to no domain could never
 * be confirmed by anyone.
 */
public record ProposeKnowledgeRequest(
        @NotNull KnowledgeType type,
        @NotBlank String title,
        @NotBlank String content,
        Map<String, Object> structuredContent,
        @NotEmpty List<String> domainCodes,
        List<String> conceptCodes,
        @NotNull Classification classification,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        @DecimalMin("0.0") @DecimalMax("1.0") BigDecimal confidence,
        String ownerFunction,
        List<String> sourceFragmentIds) {

    public ProposeKnowledgeCommand toCommand() {
        return new ProposeKnowledgeCommand(
                type, title, content, structuredContent,
                domainCodes, conceptCodes == null ? List.of() : conceptCodes,
                classification, effectiveFrom, effectiveTo, confidence, ownerFunction,
                sourceFragmentIds == null ? List.of() : sourceFragmentIds);
    }
}
