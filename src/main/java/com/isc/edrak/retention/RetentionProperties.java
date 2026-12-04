package com.isc.edrak.retention;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * The retention policy (decisions §2, ADR-042): what may be forgotten, and
 * when. The numbers are the recommended defaults until signed; nothing is
 * removed while {@code signedBy} is empty — the review still says what
 * would be, so the decision is taken on evidence.
 *
 * @param readAuditMonths      read audit rows (recalls, tool reads) older than this may be purged
 * @param proposalMonths       proposals nobody decided within this are candidates to be closed
 * @param sourceMonths         sources nothing cites, older than this, are candidates to leave
 * @param policyVersion        recorded on every act of forgetting
 * @param suspendedSessionDays a suspended agent session (ARP-001 §13) is resumable this long; after it, a candidate to close
 * @param signedBy             the functions that signed the policy; empty means unsigned
 */
@ConfigurationProperties(prefix = "edrak.retention")
public record RetentionProperties(
        Integer readAuditMonths,
        Integer proposalMonths,
        Integer sourceMonths,
        String policyVersion,
        Integer suspendedSessionDays,
        List<String> signedBy) {

    public RetentionProperties {
        readAuditMonths = readAuditMonths == null ? 24 : readAuditMonths;
        proposalMonths = proposalMonths == null ? 18 : proposalMonths;
        sourceMonths = sourceMonths == null ? 36 : sourceMonths;
        policyVersion = policyVersion == null || policyVersion.isBlank() ? "draft-2026-09-13" : policyVersion;
        suspendedSessionDays = suspendedSessionDays == null ? 14 : suspendedSessionDays;
        signedBy = signedBy == null ? List.of() : List.copyOf(signedBy);
    }

    public boolean signed() {
        return !signedBy.isEmpty();
    }
}
