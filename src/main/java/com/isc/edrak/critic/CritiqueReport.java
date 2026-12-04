package com.isc.edrak.critic;

import com.isc.edrak.assembly.AssemblyVersion;

import java.util.List;
import java.util.Map;

/**
 * A critique as a caller reads it (section 22, M9).
 *
 * <p>{@code principlesDeferred} is as much a part of the answer as the
 * findings. A report showing no violations against six principles has not
 * shown compliance with the Constitution; it has shown compliance with the
 * decidable part of it, and an author who cannot see the difference will read
 * silence as approval.
 *
 * @param principlesChecked  confirmed principles a rule could decide
 * @param principlesDeferred confirmed principles needing a human reviewer
 */
public record CritiqueReport(
        String canonicalPublicId,
        String experienceCode,
        long experienceVersion,
        String assemblyPublicId,
        Long assemblyVersion,
        int violations,
        int advisories,
        List<String> principlesChecked,
        List<String> principlesDeferred,
        List<ReportedFinding> findings,
        String requestedBy,
        String createdAt) {

    static CritiqueReport of(Critique critique, String experienceCode, long experienceVersion,
                             AssemblyVersion assembly) {
        return new CritiqueReport(
                critique.getPublicId(),
                experienceCode,
                experienceVersion,
                assembly == null ? null : assembly.getAssembly().getPublicId(),
                assembly == null ? null : assembly.getVersion(),
                critique.getViolationCount(),
                critique.getAdvisoryCount(),
                critique.getPrinciplesChecked(),
                critique.getPrinciplesDeferred(),
                critique.getFindings().stream()
                        .map(finding -> new ReportedFinding(
                                finding.getPrincipleCode(),
                                finding.getCode(),
                                finding.getSeverity(),
                                finding.getStepKey(),
                                finding.getMessage(),
                                finding.getEvidence()))
                        .toList(),
                critique.getRequestedBy(),
                critique.getCreatedAt().toString());
    }

    /** @param evidence what led to the finding, so it can be checked or refuted */
    public record ReportedFinding(String principleCode, String code, String severity,
                                  String step, String message, Map<String, Object> evidence) {
    }
}
