package com.isc.edrak.chain;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * What a chain is about, worked out once before any contributor runs (ADR-100 part D): the experience, and the records
 * the record ties to it. Every list is sorted and holds each ref once.
 *
 * @param experience   EXP-…
 * @param experienceId its id
 * @param areas        the areas of every version of it
 * @param pains        PAIN- refs linked to it (FELT_IN and the other pain relationships, proposed or confirmed), or
 *                     heard in a session as felt in it
 * @param enrichments  ENR- refs: Helix asked about it or about one of its pains
 * @param suggestions  SUG- refs: from one of those asks, about it, or about one of its pains
 * @param sessions     SES- refs: conversations the record ties to it — a pain of it heard or proposed there, Helix asked
 *                     from there, a suggestion put to the person there, or an agenda there moved on one of the refs
 *                     above. Not every conversation in its areas: one that never touched it is not in its chain.
 *                     Test runs are left out.
 */
public record ChainSubject(String experience, UUID experienceId, List<String> areas, List<String> pains,
                           List<String> enrichments, List<String> suggestions, List<String> sessions) {

    public ChainSubject {
        areas = List.copyOf(areas == null ? List.of() : areas);
        pains = List.copyOf(pains == null ? List.of() : pains);
        enrichments = List.copyOf(enrichments == null ? List.of() : enrichments);
        suggestions = List.copyOf(suggestions == null ? List.of() : suggestions);
        sessions = List.copyOf(sessions == null ? List.of() : sessions);
    }

    /** The experience, its pains, its Helix asks and suggestions: what makes a move or a retirement part of the chain. */
    public Set<String> relevant() {
        var out = new LinkedHashSet<String>();
        out.add(experience);
        out.addAll(pains);
        out.addAll(enrichments);
        out.addAll(suggestions);
        return out;
    }
}
