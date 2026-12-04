package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.constitution.ProposePrincipleCommand;
import jakarta.validation.constraints.NotBlank;

import java.time.LocalDate;
import java.util.List;

/**
 * A proposed Constitution principle (section 13).
 *
 * <p>{@code interpretation} is required because section 13 requires it: a
 * principle without the interpretation it demands of an agent is a slogan, and
 * an agent cannot be held to a slogan.
 *
 * <p>{@code scope} is {@code experience} (the default) or {@code operating}
 * (EOC-001, V073); an operating article names its {@code edition}, e.g. "1.0". {@code vision} (ADR-068) is
 * higher management's vision: it names the {@code areas} (domain codes, or {@code *}) it applies to, and its
 * {@code normativeTest} is required. It may name what its addressing evidence must carry,
 * {@code expects: {"facets": ["money-flow"]}} (V108): ECD-001 facet codes, each refused unless it is one.
 */
public record ProposePrincipleRequest(
        @NotBlank String code,
        @NotBlank String title,
        @NotBlank String interpretation,
        String normativeTest,
        List<String> antiPatterns,
        Classification classification,
        String ownerFunction,
        LocalDate effectiveFrom,
        String scope,
        String edition,
        List<String> areas,
        Expects expects) {

    /** What the evidence addressing a vision statement must carry besides {@code vision:<code>}. */
    public record Expects(List<String> facets) {
    }

    public ProposePrincipleCommand toCommand() {
        return new ProposePrincipleCommand(code, title, interpretation, normativeTest,
                antiPatterns, classification, ownerFunction, effectiveFrom, scope, edition, areas,
                expects == null ? null : expects.facets());
    }
}
