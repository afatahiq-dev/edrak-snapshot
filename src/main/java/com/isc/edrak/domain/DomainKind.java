package com.isc.edrak.domain;

/**
 * What kind of knowledge a governed domain holds (ADR-029).
 *
 * <p>A statement about EdrakQi's runtime is not merchant knowledge, and filing
 * it under a business domain makes it reachable by every question asked of
 * that business area, confirmable by the business function that owns the
 * area, and citable to an agent as institutional truth about the business.
 * The kind is what lets the three separations the ADR requires — by domain,
 * by authority, in recall — be enforced from one governed fact rather than
 * three conventions.
 */
public enum DomainKind {
    /** Institutional business knowledge: what the enterprise asserts, decides, requires and does. */
    BUSINESS,
    /**
     * Knowledge about a system — EdrakQi itself included — confirmed by
     * technical authority and returned only to a question that names the
     * domain.
     */
    SYSTEM,
    /**
     * A governed cross-domain <em>authority scope</em> — not a sixth business
     * domain (Architecture Direction v1.0, 1 October 2026, decision 1).
     *
     * <p>Delivery, identity, notification: experiences whose semantics are
     * intentionally reusable across business domains, and whose confirmation
     * authority must therefore be named explicitly rather than inherited from
     * a business area that does not own them. Domain codes exist to decide
     * whose signature confirms a thing, so an experience belonging to no
     * business domain was unconfirmable by construction; this is the scope it
     * is confirmed under.
     *
     * <p>What it is not, and these are the ruling's own prohibitions. It
     * introduces no ontology entity, no semantic relation, no parent/child
     * hierarchy, no inferred membership, no query expansion and no
     * cross-domain semantic reasoning — the frozen ontology is untouched.
     * Semantic applicability and governance authority stay logically distinct
     * even though the registry is reused physically to hold both.
     *
     * <p>And it is <strong>never a fallback</strong>. An object whose domain
     * is unclassified, missing, or failed to resolve does not land here. Nor
     * is it inferred because an experience merely looks useful to more than
     * one business: cross-domain status is always an explicit act.
     */
    CROSS_DOMAIN
}
