package com.isc.edrak.domain;

import java.util.List;

/**
 * A proposal names a domain the enterprise has not governed.
 *
 * <p>A conflict rather than a bad request, for the reason
 * {@code UnresolvedPersonaException} gives: the submission is well formed and
 * the claim may be perfectly sensible. What is wrong is the state of the world
 * it refers to.
 *
 * <p>Refused at proposal rather than at confirmation, and that is the one place
 * domain deliberately parts company with persona. A proposed persona may sit in
 * an unfinished experience because confirmation can still reject it. A domain
 * decides <em>who does the confirming</em>, so an object routed to an
 * ungoverned domain has no answer to "who may approve this" — and an object
 * whose approver is undefined is one anyone might approve.
 */
public class UngovernedDomainException extends RuntimeException {

    private final List<String> codes;

    public UngovernedDomainException(List<String> codes) {
        this(codes, List.of());
    }

    /** @param proposed codes of domains that exist as proposals and await confirmation - named so the caller knows what is already in motion */
    public UngovernedDomainException(List<String> codes, List<String> proposed) {
        super(message(codes) + waiting(proposed));
        this.codes = List.copyOf(codes);
    }

    private static String waiting(List<String> proposed) {
        var who = " Areas are recognised by the Knowledge Office, on the EdrakQi console (a person's act; no agent "
                + "may define one) - ask the person you act for, or the Knowledge Office.";
        if (proposed == null || proposed.isEmpty()) {
            return who;
        }
        return who + " Proposed and awaiting confirmation right now: " + String.join(", ", proposed) + ".";
    }

    /** The codes that failed to resolve. */
    public List<String> getCodes() {
        return codes;
    }

    private static String message(List<String> codes) {
        return ("No governed domain answers to %s. A domain decides which function may confirm "
                + "an object, so it cannot be a free-form string: an object in a domain nobody "
                + "has defined has no answer to who is allowed to approve it. Ask "
                + "get_definitions for kind DOMAIN to see the governed vocabulary, then correct "
                + "the code — or have the domain defined and confirmed first if this really is "
                + "new institutional ground.")
                .formatted(String.join(", ", codes));
    }
}
