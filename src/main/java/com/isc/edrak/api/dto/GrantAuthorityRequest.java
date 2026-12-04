package com.isc.edrak.api.dto;

import com.isc.edrak.governance.AuthorityForm;
import com.isc.edrak.governance.AuthorityKind;
import com.isc.edrak.governance.GrantAuthorityCommand;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

/**
 * A grant of authority over one domain (CC-1).
 *
 * <p>{@code effectiveTo} is the field worth using. Authority is often meant to
 * be temporary, and a date here is a delegation that ends by itself rather than
 * one somebody has to remember to withdraw.
 *
 * <p>{@code kind} says which of the two things is being granted, and omitting
 * it means {@code CONFIRM} — so every grant written before 3 October 2026, and
 * every caller that has not been told about the field, keeps the meaning it
 * already had. {@code SUPPLY} makes a function <em>answerable</em> for a
 * domain: EdrakQi then addresses its acquisition requests to that function and
 * Labeeb goes and collects the answer from them. It confers no right to confirm
 * what comes back; see {@link AuthorityKind}.
 *
 * <p>{@code form} says which of ADR-095's three forms of authority the grant
 * gives — {@code KNOWLEDGE}, {@code DECISION} or {@code CONSTITUTIONAL} — and
 * omitting it means {@code KNOWLEDGE}. A knowledge or decision grant without an
 * {@code effectiveTo} is accepted and flagged in the response; Phase 1 records,
 * it does not refuse. See {@link AuthorityForm}.
 */
public record GrantAuthorityRequest(
        @NotBlank String functionCode,
        @NotBlank String domainCode,
        @Min(0) @Max(100) int authorityLevel,
        @NotBlank String reason,
        @NotNull LocalDate effectiveFrom,
        LocalDate effectiveTo,
        AuthorityKind kind,
        AuthorityForm form) {

    public GrantAuthorityCommand toCommand() {
        return new GrantAuthorityCommand(functionCode, domainCode, authorityLevel, reason,
                effectiveFrom, effectiveTo, kind == null ? AuthorityKind.CONFIRM : kind,
                form == null ? AuthorityForm.KNOWLEDGE : form);
    }
}
