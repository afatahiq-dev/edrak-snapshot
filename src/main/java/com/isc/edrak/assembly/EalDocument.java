package com.isc.edrak.assembly;

import java.util.List;

/**
 * A parsed Experience Assembly Language document (specification section 14).
 *
 * <p>Section 14 says what EAL is and, just as usefully, what it is not: "It
 * expresses what capabilities participate and what semantic outcomes connect
 * them. Runtime URLs/classes/topics do not define experience semantics." So
 * there is nowhere here to put a queue name or an endpoint. An assembly
 * describes what must be true for the experience to succeed, and survives every
 * rewrite of the services that happen to implement it.
 *
 * <p>The shape follows section 14's example exactly:
 *
 * <pre>
 * experience: merchant-onboarding
 * version: 4
 * intent: enable-eligible-merchant-to-accept-payments
 * constitution:
 *   - identity-first
 *   - shortest-path
 * assembly:
 *   - id: identity
 *     capability: cap.verify-identity
 *     produces: [identity_verified]
 *   - id: business
 *     capability: cap.verify-business
 *     requires: [identity_verified]
 *     produces: [business_verified]
 * success:
 *   requires: [merchant_registered]
 * </pre>
 *
 * <p>Three additions the specification implies rather than shows.
 * {@code preconditions} carries section 14.1's "precondition, or external
 * context" — outcomes the assembly may assume it already has, which without a
 * home would force an author to invent a fake first step to produce them. A
 * step may declare {@code gap: true}, which is section 14.1's "explicitly
 * marked as a Capability Gap". And a step may declare an {@code interaction}:
 *
 * <pre>
 *   - id: identity
 *     capability: cap.verify-identity
 *     interaction:
 *       cost: 2
 *       justification: consent
 *     produces: [identity_verified]
 * </pre>
 *
 * <p>That last one exists because the Constitution demands it. Section 12
 * records an interaction budget on the experience, and the normative test for
 * "Every Click Must Earn Its Existence" reads: "Every interaction in the
 * assembly maps to a state change, a consent, or a disambiguation; the
 * interaction budget is not exceeded." Neither half of that sentence can be
 * checked unless an assembly says what it asks of the person and why.
 *
 * @param experience   the experience code this composes
 * @param version      the experience version it was written against
 * @param intent       the outcome, restated in the assembly's own terms
 * @param constitution principle codes the composition claims to honour
 * @param preconditions outcomes available from context before any step runs
 * @param steps        the composition, in document order
 * @param successRequires what must hold for the experience to have succeeded
 */
public record EalDocument(
        String experience,
        long version,
        String intent,
        List<String> constitution,
        List<String> preconditions,
        List<Step> steps,
        List<String> successRequires) {

    public EalDocument {
        constitution = constitution == null ? List.of() : List.copyOf(constitution);
        preconditions = preconditions == null ? List.of() : List.copyOf(preconditions);
        steps = steps == null ? List.of() : List.copyOf(steps);
        successRequires = successRequires == null ? List.of() : List.copyOf(successRequires);
    }

    /**
     * One participating capability.
     *
     * @param id         the step's name inside this document
     * @param capability the capability registry id
     * @param gap        section 14.1: this capability does not exist yet, and
     *                   the author is saying so rather than inventing an id
     * @param requires    outcomes that must already hold
     * @param produces    outcomes this step makes true
     * @param interaction what this step asks of the person, or null when it
     *                    asks nothing — which is different from asking nothing
     *                    and not saying so (see {@link Interaction})
     */
    public record Step(
            String id,
            String capability,
            boolean gap,
            List<String> requires,
            List<String> produces,
            Interaction interaction,
            List<String> removes,
            String removesHow) {

        public Step {
            requires = requires == null ? List.of() : List.copyOf(requires);
            produces = produces == null ? List.of() : List.copyOf(produces);
            removes = removes == null ? List.of() : List.copyOf(removes);
            removesHow = removesHow == null || removesHow.isBlank() ? null : removesHow.strip();
        }

        /** A step naming the pains it removes without saying how (the P5 form; the parser refuses it from V174). */
        public Step(String id, String capability, boolean gap, List<String> requires, List<String> produces,
                    Interaction interaction, List<String> removes) {
            this(id, capability, gap, requires, produces, interaction, removes, null);
        }

        /** A step that cites no pain it removes (before ADR-103 amendment 2, P5, every step). */
        public Step(String id, String capability, boolean gap, List<String> requires, List<String> produces,
                    Interaction interaction) {
            this(id, capability, gap, requires, produces, interaction, List.of(), null);
        }
    }

    /**
     * What a step costs the person, and why that cost is justified.
     *
     * <p>Section 13: "A deliberate action must change state, express
     * intent/consent or resolve ambiguity." Those three are the whole list, and
     * the justification is an enumeration rather than free text: a prose
     * justification would let an assembly satisfy the principle by asserting
     * compliance, which is the failure the principle exists to prevent.
     *
     * <p>A justification is required exactly when the cost is greater than
     * zero, and refused when it is zero (CC-6, ADR-020). The rule is the
     * principle restated: a justification says what a deliberate action earns
     * its existence by doing, and a step that asks for no deliberate action has
     * nothing to earn. Requiring one anyway — which this language did until
     * CC-6 — forced an author to write "consent" about a step that asks for no
     * consent, and stored that claim in {@code assembly_node} where a reader,
     * an auditor or a later critique would take it at face value.
     *
     * <p>The invariant is enforced here rather than only in the parser, because
     * the record is also constructed by tests and by any future reader of a
     * stored assembly, and an interaction that misdescribes itself is worth
     * refusing wherever it is built.
     *
     * @param cost deliberate actions asked of the person, in the units section
     *             12's interaction budget is expressed in
     * @param justification why those actions are permitted, or null when there
     *                      are none
     */
    public record Interaction(int cost, Justification justification) {

        public Interaction {
            if (cost < 0) {
                throw new IllegalArgumentException("An interaction cost cannot be negative.");
            }
            if (cost > 0 && justification == null) {
                throw new IllegalArgumentException(
                        "An interaction that asks something of the person needs a "
                                + "justification.");
            }
            if (cost == 0 && justification != null) {
                throw new IllegalArgumentException(
                        "An interaction of no cost cannot carry a justification: there is no "
                                + "deliberate action for it to justify.");
            }
        }
    }

    /** The three things section 13 says a deliberate action may do. */
    public enum Justification {
        STATE_CHANGE,
        CONSENT,
        DISAMBIGUATION
    }
}
