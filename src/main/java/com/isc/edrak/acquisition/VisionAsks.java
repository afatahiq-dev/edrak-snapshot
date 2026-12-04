package com.isc.edrak.acquisition;

import com.isc.edrak.aspectauthority.gate.ConstitutionalEvidence;
import com.isc.edrak.common.Classification;
import com.isc.edrak.constitution.vision.VisionStatementReader;
import com.isc.edrak.constitution.vision.VisionStatementReader.VisionStatement;
import com.isc.edrak.review.ExperienceFacets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What higher management's vision still needs from an experience (vision statements §6): "EdrakQi's agenda gains
 * one move in conversations about an experience: for each applicable statement not yet addressed, it asks the
 * question the statement implies, and an answer the person agrees to record is proposed with {@code vision:<code>}
 * and the expected facets."
 *
 * <p><strong>Which statements.</strong> The CONFIRMED vision statements that apply to the experience's areas, or to
 * every area ({@link VisionStatementReader#confirmedApplyingTo}), that no CONFIRMED evidence bound to the experience
 * addresses — read by {@link ConstitutionalEvidence}, the constitutional gate's own query, so EdrakQi stops asking
 * exactly when check C-3 would count the statement addressed. Evidence tagged {@code vision:<code>} that lacks a facet
 * the statement expects does not address it (§5, condition 3): the statement is still asked, naming the facets
 * missing. Without these asks a confirmed statement would hold
 * every experience at C-3 for ever: nothing else tells an agent the tag exists.
 *
 * <p><strong>What is asked.</strong> The statement's normative test is the question; the exact concept codes to
 * propose with are named ({@code vision:<code>}, {@code experience:<EXP>}, and {@code facet:<f>} for each facet the
 * statement expects), so the evidence lands where the gate reads it. Asking decides nothing: only a person with
 * authority over the area confirms vision evidence — never an agent, a capability, a fallback function, a standing
 * rule or EdrakQi (ADR-068 §3.1).
 */
@Component
public class VisionAsks {

    /** Said instead of a statement's text to a conversation whose clearance is below its classification. */
    public static final String WITHHELD = "withheld";

    private final ObjectProvider<VisionStatementReader> reader;
    private final ConstitutionalEvidence evidence;

    public VisionAsks(ObjectProvider<VisionStatementReader> reader, ConstitutionalEvidence evidence) {
        this.reader = reader;
        this.evidence = evidence;
    }

    /**
     * One applicable statement nothing confirmed addresses yet, and how to address it.
     *
     * @param question      the statement's normative test: what the evidence must show
     * @param tags          the concept codes to propose the answer with, in this order
     * @param missingFacets when confirmed evidence is already tagged for the statement but carries not every expected
     *                      facet, the facets the closest of it lacks; empty otherwise
     */
    public record Ask(String code, int version, String statement, String question, List<String> expectsFacets,
                      List<String> tags, Classification classification, List<String> missingFacets) {

        public Ask {
            expectsFacets = expectsFacets == null ? List.of() : List.copyOf(expectsFacets);
            missingFacets = missingFacets == null ? List.of() : List.copyOf(missingFacets);
            tags = tags == null ? List.of() : List.copyOf(tags);
            classification = classification == null ? Classification.INTERNAL : classification;
        }

        public String tag() {
            return VisionStatement.TAG_PREFIX + code;
        }

        /** The ask as a conversation of this clearance may hear it: the code and tags always, the text within it. */
        public Ask heardAt(Classification clearance) {
            if (clearance != null && clearance.isAtLeastAsSensitiveAs(classification)) {
                return this;
            }
            return new Ask(code, version, WITHHELD, WITHHELD, expectsFacets, tags, classification, missingFacets);
        }

        /** The structured form carried in an intervention's {@code detail}. */
        public Map<String, Object> detail() {
            var out = new LinkedHashMap<String, Object>();
            out.put("code", code);
            out.put("version", version);
            out.put("statement", statement);
            out.put("question", question);
            out.put("expectsFacets", expectsFacets);
            out.put("tags", tags);
            if (!missingFacets.isEmpty()) {
                out.put("missingFacets", missingFacets);
            }
            return out;
        }
    }

    /**
     * The applicable statements nothing confirmed addresses, in the reader's order.
     *
     * @param experienceRef the experience on the record, or null for one not yet proposed (a negotiation's new
     *                      experience): then every applicable statement is unaddressed and the tags name no
     *                      experience until it is proposed
     * @param version       the experience version the gate would read, or null for the latest
     * @param domainCodes   the experience's areas
     */
    public List<Ask> unaddressed(String experienceRef, Long version, Collection<String> domainCodes) {
        var vision = reader.getIfAvailable();
        if (vision == null) {
            return List.of();
        }
        var out = new ArrayList<Ask>();
        for (var s : vision.confirmedApplyingTo(domainCodes == null ? List.of() : domainCodes)) {
            var addressing = experienceRef == null ? null : evidence.addressing(experienceRef, version, s);
            if (addressing != null && addressing.addressed()) {
                continue;
            }
            out.add(new Ask(s.code(), s.version(), s.statement(), s.normativeTest(), s.expectsFacets(),
                    tags(s, experienceRef), s.classification(), addressing == null ? List.of() : addressing.lacks()));
        }
        return List.copyOf(out);
    }

    static List<String> tags(VisionStatement s, String experienceRef) {
        var tags = new ArrayList<String>();
        tags.add(s.tag());
        if (experienceRef != null) {
            tags.add(ExperienceFacets.EXPERIENCE_TAG_PREFIX + experienceRef);
        }
        for (var facet : s.expectsFacets()) {
            tags.add(ExperienceFacets.TAG_PREFIX + facet);
        }
        return tags;
    }
}
