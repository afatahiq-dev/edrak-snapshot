package com.isc.edrak.knowledge;

import com.isc.edrak.common.Classification;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * A proposal for new knowledge, or for a new version of existing knowledge.
 *
 * @param sourceFragmentIds evidence spans this claim rests on (section 7)
 */
public record ProposeKnowledgeCommand(
        KnowledgeType type,
        String title,
        String content,
        Map<String, Object> structuredContent,
        List<String> domainCodes,
        List<String> conceptCodes,
        Classification classification,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        BigDecimal confidence,
        String ownerFunction,
        List<String> sourceFragmentIds) {
}
