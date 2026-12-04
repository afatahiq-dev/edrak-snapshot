package com.isc.edrak.constitution;

import com.isc.edrak.common.Classification;

import java.time.LocalDate;
import java.util.List;

/**
 * A proposed Constitution principle or a revision of one (section 13).
 *
 * <p>{@code code} identifies the principle across versions; proposing against
 * an existing code revises that principle rather than creating a rival one.
 *
 * <p>{@code scope} names the constitution (V073): {@code experience}, the
 * default, or {@code operating} for EOC-001, whose articles also carry the
 * {@code edition} of the document they were written for. {@code vision} (ADR-068, V086) holds higher management's
 * vision statements: each names the {@code areas} (domain codes, or {@code *}) it applies to and must carry a
 * normative test, and may name the ECD-001 facets its addressing evidence must carry ({@code expectsFacets}, V108;
 * vision statements §5, condition 3).
 */
public record ProposePrincipleCommand(
        String code,
        String title,
        String interpretation,
        String normativeTest,
        List<String> antiPatterns,
        Classification classification,
        String ownerFunction,
        LocalDate effectiveFrom,
        String scope,
        String edition,
        List<String> areas,
        List<String> expectsFacets) {

    public ProposePrincipleCommand {
        antiPatterns = antiPatterns == null ? List.of() : List.copyOf(antiPatterns);
        areas = areas == null ? List.of() : areas.stream()
                .filter(java.util.Objects::nonNull).map(a -> a.trim().toLowerCase(java.util.Locale.ROOT))
                .filter(a -> !a.isEmpty()).distinct().toList();
        scope = scope == null || scope.isBlank() ? ConstitutionService.SCOPE_EXPERIENCE : scope.trim().toLowerCase();
        edition = edition == null || edition.isBlank() ? null : edition.trim();
        expectsFacets = expectsFacets == null ? List.of() : expectsFacets.stream()
                .filter(java.util.Objects::nonNull).map(f -> f.trim().toLowerCase(java.util.Locale.ROOT))
                .filter(f -> !f.isEmpty()).distinct().toList();
    }

    public ProposePrincipleCommand(String code, String title, String interpretation, String normativeTest,
                                   List<String> antiPatterns, Classification classification,
                                   String ownerFunction, LocalDate effectiveFrom, String scope, String edition,
                                   List<String> areas) {
        this(code, title, interpretation, normativeTest, antiPatterns, classification, ownerFunction,
                effectiveFrom, scope, edition, areas, null);
    }

    public ProposePrincipleCommand(String code, String title, String interpretation, String normativeTest,
                                   List<String> antiPatterns, Classification classification,
                                   String ownerFunction, LocalDate effectiveFrom, String scope, String edition) {
        this(code, title, interpretation, normativeTest, antiPatterns, classification, ownerFunction,
                effectiveFrom, scope, edition, null, null);
    }

    public ProposePrincipleCommand(String code, String title, String interpretation, String normativeTest,
                                   List<String> antiPatterns, Classification classification,
                                   String ownerFunction, LocalDate effectiveFrom) {
        this(code, title, interpretation, normativeTest, antiPatterns, classification, ownerFunction,
                effectiveFrom, null, null);
    }
}
