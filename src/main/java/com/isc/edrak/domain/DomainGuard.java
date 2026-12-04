package com.isc.edrak.domain;

import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Refuses a write that names a domain the enterprise has not governed.
 *
 * <p>One component rather than the same three lines in knowledge, experience
 * and decision, because this is a single rule about authority routing and a
 * rule enforced in three places drifts in two of them.
 *
 * <p>It asks the strict question — is there a <em>confirmed</em> definition —
 * rather than the lenient one persona asks. A domain somebody is still defining
 * has no agreed list of confirmation authorities, so an object routed to it
 * would be an object whose approver is undefined, and the whole reason domain
 * became governed is that "who may approve this" must always have an answer.
 */
@Component
public class DomainGuard {

    private final DomainRegistryService registry;

    public DomainGuard(DomainRegistryService registry) {
        this.registry = registry;
    }

    /**
     * @param codes the domains a proposal names. An empty list passes: whether
     *              an object may name no domain at all is a completeness
     *              question, and completeness is confirmation's business
     */
    public void requireGoverned(List<String> codes) {
        var ungoverned = registry.ungovernedCodes(codes);
        if (!ungoverned.isEmpty()) {
            throw new UngovernedDomainException(ungoverned, registry.proposedDomainCodes());
        }
        requireOneKind(codes);
    }

    /**
     * ADR-029: an object is about the business or about a system, never both.
     * A statement filed under {@code merchant} and {@code platform} at once
     * would be confirmable by the business function and returned to business
     * questions — exactly the leak the separation exists to prevent.
     */
    void requireOneKind(List<String> codes) {
        if (codes == null || codes.size() < 2) {
            return;
        }
        var system = registry.systemCodesAmong(codes);
        if (!system.isEmpty() && system.size() < codes.size()) {
            throw new MixedDomainKindException(system,
                    codes.stream().filter(code -> !system.contains(code)).toList());
        }
        // The same category error, one scope along: an experience filed under
        // merchant and a cross-domain scope at once leaves two answers to
        // "whose signature confirms this?", which is the one question domain
        // codes exist to settle. Cross-domain status is explicit and whole
        // (Architecture Direction v1.0, decision 1).
        var cross = registry.crossDomainCodesAmong(codes);
        if (!cross.isEmpty() && cross.size() < codes.size()) {
            throw new MixedDomainKindException(cross,
                    codes.stream().filter(code -> !cross.contains(code)).toList());
        }
    }
}
