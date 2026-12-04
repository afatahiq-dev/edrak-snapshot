package com.isc.edrak.transaction;

import com.isc.edrak.common.Classification;
import com.isc.edrak.transaction.TransactionShape.Exchange;
import com.isc.edrak.transaction.TransactionShape.Party;
import com.isc.edrak.transaction.TransactionShape.RiskCarrier;
import com.isc.edrak.transaction.TransactionShape.Step;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * A proposed transaction pattern, or a new wording of one (ADR-070).
 *
 * <p>Identity is the first of {@code domainCodes} plus {@code name} in its
 * normal form: proposing a name the domain already holds finds that pattern
 * instead of minting another.
 *
 * @param name           what the pattern is called (required)
 * @param summary        what is transacted, in one sentence (required)
 * @param domainCodes    governed domains; the first is half of the identity, and every one's confirmer decides
 * @param parties        who takes part
 * @param exchanges      value given by whom to whom, and when
 * @param steps          ordered; an absent {@code order} is the step's position
 * @param moneyFlow      where the money goes, in words
 * @param settlement     how and when it settles
 * @param trustRules     what makes the parties trust each other
 * @param disputeRules   how a dispute ends
 * @param riskCarriers   who carries which risk
 * @param seenIn         where else in the world it is seen
 * @param experienceRefs {@code EXP-} ids, each checked to exist
 * @param serviceRefs    {@code SVC-} ids, each checked to exist
 * @param classification defaults to INTERNAL
 * @param origin         null to follow the caller (PERSON or AGENT); EXTERNAL_AGENT only from enrichment
 * @param originRef      where it was proposed: the session ({@code SES-}), the chat, the review; optional
 * @param externalRef    the {@code ENR-} request, required with EXTERNAL_AGENT and refused otherwise
 * @param evidence       the speaker's verbatim words and the turns they came from
 */
public record ProposeTransactionPatternCommand(
        String name,
        String summary,
        List<String> domainCodes,
        List<Party> parties,
        List<Exchange> exchanges,
        List<Step> steps,
        String moneyFlow,
        String settlement,
        List<String> trustRules,
        List<String> disputeRules,
        List<RiskCarrier> riskCarriers,
        List<String> seenIn,
        List<String> experienceRefs,
        List<String> serviceRefs,
        Classification classification,
        TransactionOrigin origin,
        String originRef,
        String externalRef,
        TransactionEvidence evidence) {

    public ProposeTransactionPatternCommand {
        name = TransactionShape.required(name, "A transaction pattern needs a name: with its domain it is what "
                + "makes it this pattern.");
        summary = TransactionShape.required(summary, "A transaction pattern needs a summary: what is transacted, "
                + "in one sentence.");
        domainCodes = codes(domainCodes);
        if (domainCodes.isEmpty()) {
            throw new IllegalArgumentException(
                    "A transaction pattern needs a governed domain: it names who confirms it.");
        }
        parties = parties == null ? List.of() : List.copyOf(parties);
        exchanges = exchanges == null ? List.of() : List.copyOf(exchanges);
        steps = ordered(steps);
        moneyFlow = TransactionShape.optional(moneyFlow);
        settlement = TransactionShape.optional(settlement);
        trustRules = TransactionEvidence.clean(trustRules);
        disputeRules = TransactionEvidence.clean(disputeRules);
        riskCarriers = riskCarriers == null ? List.of() : List.copyOf(riskCarriers);
        seenIn = TransactionEvidence.clean(seenIn);
        experienceRefs = refs(experienceRefs);
        serviceRefs = refs(serviceRefs);
        classification = classification == null ? Classification.INTERNAL : classification;
        originRef = TransactionShape.optional(originRef);
        externalRef = TransactionShape.optional(externalRef);
        evidence = evidence == null ? TransactionEvidence.NONE : evidence;
    }

    static List<String> codes(List<String> codes) {
        return codes == null ? List.of() : codes.stream().filter(c -> c != null && !c.isBlank())
                .map(c -> c.strip().toLowerCase(Locale.ROOT)).distinct().toList();
    }

    static List<String> refs(List<String> refs) {
        return refs == null ? List.of() : refs.stream().filter(r -> r != null && !r.isBlank())
                .map(r -> r.strip().toUpperCase(Locale.ROOT)).distinct().toList();
    }

    /** Positions fill an absent order; the result is sorted, and two steps never share a place. */
    private static List<Step> ordered(List<Step> steps) {
        if (steps == null || steps.isEmpty()) {
            return List.of();
        }
        var out = new ArrayList<Step>();
        for (var i = 0; i < steps.size(); i++) {
            var s = steps.get(i);
            if (s == null) {
                continue;
            }
            out.add(s.order() == null ? new Step(i + 1, s.actor(), s.action(), s.kind()) : s);
        }
        out.sort(Comparator.comparingInt(Step::order));
        var seen = new HashSet<Integer>();
        for (var s : out) {
            if (s.order() < 1 || !seen.add(s.order())) {
                throw new IllegalArgumentException(
                        "Steps are ordered 1, 2, 3…; order %d is repeated or not positive.".formatted(s.order()));
            }
        }
        return List.copyOf(out);
    }
}
