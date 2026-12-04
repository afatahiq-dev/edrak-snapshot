package com.isc.edrak.experience;

import java.util.List;

/**
 * What to look for when recalling similar experiences (section 12, MCP
 * {@code edrak.find_similar_experiences}).
 *
 * <p>Every field is optional except that something must be given: a question,
 * a reference experience, or a set of capabilities being composed. An agent
 * partway through a design has different fragments available at different
 * moments, and requiring the fragment it does not have yet would make the tool
 * useless exactly when it is most needed.
 *
 * @param question       free text describing the outcome being designed for
 * @param referenceCode  an existing experience to find precedents like
 * @param capabilityRefs registry ids being composed from
 * @param personaCodes   who this is for
 * @param principleCodes Constitution principles in scope
 * @param domainCodes    narrows the candidate set; empty searches everything
 * @param limit          how many to return, best first
 * @param includeProposed also search working memory — experiences proposed
 *                       and not yet confirmed (ADR-033). Off by default: what
 *                       the enterprise has built never includes drafts. It is
 *                       an explicit act, and one the caller must be entitled
 *                       to; every such result says PROPOSED and carries no
 *                       institutional authority
 */
public record SimilarExperienceQuery(
        String question,
        String referenceCode,
        List<String> capabilityRefs,
        List<String> personaCodes,
        List<String> principleCodes,
        List<String> domainCodes,
        int limit,
        boolean includeProposed) {

    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 50;

    /** The shape every caller used before working memory existed: confirmed only. */
    public SimilarExperienceQuery(String question, String referenceCode,
                                  List<String> capabilityRefs, List<String> personaCodes,
                                  List<String> principleCodes, List<String> domainCodes,
                                  int limit) {
        this(question, referenceCode, capabilityRefs, personaCodes, principleCodes, domainCodes,
                limit, false);
    }

    /** The same question, asked of working memory as well. */
    public SimilarExperienceQuery includingProposed() {
        return includeProposed ? this
                : new SimilarExperienceQuery(question, referenceCode, capabilityRefs, personaCodes,
                        principleCodes, domainCodes, limit, true);
    }

    public SimilarExperienceQuery {
        capabilityRefs = capabilityRefs == null ? List.of() : List.copyOf(capabilityRefs);
        personaCodes = personaCodes == null ? List.of() : List.copyOf(personaCodes);
        principleCodes = principleCodes == null ? List.of() : List.copyOf(principleCodes);
        domainCodes = domainCodes == null ? List.of() : List.copyOf(domainCodes);
        limit = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);

        var hasQuestion = question != null && !question.isBlank();
        var hasReference = referenceCode != null && !referenceCode.isBlank();
        if (!hasQuestion && !hasReference && capabilityRefs.isEmpty()) {
            throw new IllegalArgumentException(
                    "Give a question, a reference experience, or the capabilities being "
                            + "composed; there is nothing to be similar to otherwise.");
        }
    }
}
