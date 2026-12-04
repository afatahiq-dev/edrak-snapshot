package com.isc.edrak.governance;

import java.time.LocalDate;

/**
 * A grant of authority (section 6.1).
 *
 * <p>{@code reason} is required. A grant nobody explained can be inherited but
 * never reviewed, and the review is the point of holding this in memory rather
 * than in configuration.
 */
public record GrantAuthorityCommand(
        String functionCode,
        String domainCode,
        int authorityLevel,
        String reason,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        AuthorityKind kind,
        AuthorityForm form) {

    /** A grant written without a kind is a CONFIRM grant: the conservative one. */
    public GrantAuthorityCommand(String functionCode, String domainCode, int authorityLevel,
                                 String reason, LocalDate effectiveFrom, LocalDate effectiveTo) {
        this(functionCode, domainCode, authorityLevel, reason, effectiveFrom, effectiveTo,
                AuthorityKind.CONFIRM, AuthorityForm.KNOWLEDGE);
    }

    /**
     * A grant written without a form is a KNOWLEDGE grant (ADR-050 amendment 1):
     * every grant but the owner's root was knowledge authority when forms were
     * introduced.
     */
    public GrantAuthorityCommand(String functionCode, String domainCode, int authorityLevel,
                                 String reason, LocalDate effectiveFrom, LocalDate effectiveTo,
                                 AuthorityKind kind) {
        this(functionCode, domainCode, authorityLevel, reason, effectiveFrom, effectiveTo, kind,
                AuthorityForm.KNOWLEDGE);
    }

    public GrantAuthorityCommand {
        kind = kind == null ? AuthorityKind.CONFIRM : kind;
        form = form == null ? AuthorityForm.KNOWLEDGE : form;
        if (functionCode == null || functionCode.isBlank()) {
            throw new IllegalArgumentException("A grant names the function it is granted to.");
        }
        if (domainCode == null || domainCode.isBlank()) {
            throw new IllegalArgumentException(
                    "A grant names one domain, or '*' for authority over all of them.");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException(
                    "A grant needs a reason. One nobody explained can be inherited but never "
                            + "reviewed.");
        }
        if (authorityLevel < 0 || authorityLevel > 100) {
            throw new IllegalArgumentException("An authority level is between 0 and 100.");
        }
        if (effectiveFrom == null) {
            throw new IllegalArgumentException("A grant needs a start date.");
        }
        if (effectiveTo != null && effectiveTo.isBefore(effectiveFrom)) {
            throw new IllegalArgumentException("A grant cannot end before it begins.");
        }
    }
}
