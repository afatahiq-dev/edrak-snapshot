package com.isc.edrak.transaction;

import com.isc.edrak.common.Classification;

import java.util.List;
import java.util.Locale;

/**
 * A proposed service, or a new wording of one (ADR-070).
 *
 * <p>Identity is {@code domainCode} plus {@code name} in its normal form.
 *
 * @param name           what the service is called (required)
 * @param description    what it offers, in words
 * @param domainCode     a governed domain; half of the identity, and its confirmer decides (required)
 * @param componentRef   the {@code COMP-} component it belongs to, checked to exist; optional
 * @param experienceRefs {@code EXP-} ids it serves, each checked to exist
 * @param capabilityRefs capability registry ids it rests on, as an experience names them (free strings)
 * @param classification defaults to INTERNAL
 * @param origin         null to follow the caller (PERSON or AGENT); EXTERNAL_AGENT only from enrichment
 * @param originRef      where it was proposed; optional
 * @param externalRef    the {@code ENR-} request, required with EXTERNAL_AGENT and refused otherwise
 * @param evidence       the speaker's verbatim words and the turns they came from
 */
public record ProposeServiceCommand(
        String name,
        String description,
        String domainCode,
        String componentRef,
        List<String> experienceRefs,
        List<String> capabilityRefs,
        Classification classification,
        TransactionOrigin origin,
        String originRef,
        String externalRef,
        TransactionEvidence evidence) {

    public ProposeServiceCommand {
        name = TransactionShape.required(name, "A service needs a name: with its domain it is what makes it this "
                + "service.");
        description = TransactionShape.optional(description);
        domainCode = TransactionShape.required(domainCode, "A service needs a governed domain: it names who "
                + "confirms it.").toLowerCase(Locale.ROOT);
        componentRef = componentRef == null || componentRef.isBlank() ? null
                : componentRef.strip().toUpperCase(Locale.ROOT);
        experienceRefs = ProposeTransactionPatternCommand.refs(experienceRefs);
        capabilityRefs = TransactionEvidence.clean(capabilityRefs);
        classification = classification == null ? Classification.INTERNAL : classification;
        originRef = TransactionShape.optional(originRef);
        externalRef = TransactionShape.optional(externalRef);
        evidence = evidence == null ? TransactionEvidence.NONE : evidence;
    }
}
