package com.isc.edrak.suggestion.agent;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.mcp.McpToolService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.SpokenWords;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code edrak.propose_knowledge} with {@code inspiredBy: SUG-…}: a claim a
 * person made, in their own words, after the agent asked openly about one of
 * Helix's KNOWLEDGE suggestions. Until 19 October 2026 the tool had no such
 * field, so a knowledge suggestion could never be affirmed by anyone. The same
 * rule as {@link ExperienceInspiredBy}, held as {@code propose_pain} holds a
 * pain ({@link SpokenWords}): the agent's own session, at least one of the
 * person's words, verbatim, in {@code sourceQuotes}, and the suggestion's own
 * sentence refused (read back, or copied into the claim's title or content).
 * The knowledge is proposed exactly as without it, through
 * {@link McpToolService}, and the suggestion gains AFFIRMED with the
 * {@code KN-} ref in the same transaction; a replayed request records nothing
 * again.
 */
@Component
public class KnowledgeInspiredBy {

    private final McpToolService tools;
    private final SpokenWords spokenWords;
    private final SuggestionAffirmations affirmations;

    public KnowledgeInspiredBy(McpToolService tools, SpokenWords spokenWords, SuggestionAffirmations affirmations) {
        this.tools = tools;
        this.spokenWords = spokenWords;
        this.affirmations = affirmations;
    }

    @Transactional
    public McpToolService.ProposeResult propose(String requestId, String title, String content, List<String> domains,
                                                List<String> concepts, Classification classification,
                                                List<String> sourceFragmentIds, List<String> sourceQuotes,
                                                String answersRequest, String onAuthorityOf, String sessionId,
                                                String inspiredBy, CallerIdentity caller) {
        var session = spokenWords.heldSession(sessionId, "Knowledge inspired by a suggestion", caller);
        var quotes = (sourceQuotes == null ? List.<String>of() : sourceQuotes).stream()
                .filter(q -> q != null && !q.isBlank()).map(String::strip).toList();
        if (quotes.isEmpty()) {
            throw new RefusedException("PERSONS_WORDS_REQUIRED", 422, "Knowledge inspired by " + inspiredBy.strip()
                    + " stands on the person's own words: send at least one of them, verbatim, in sourceQuotes.",
                    "Quote what the person said about it, from your session.");
        }
        spokenWords.requireSpoken(session, quotes);
        var checked = new ArrayList<String>(quotes);
        checked.add(title);
        checked.add(content);
        var suggestion = affirmations.requireCitable(inspiredBy, checked, caller);
        var result = tools.proposeKnowledge(requestId, title, content, domains, concepts, classification,
                sourceFragmentIds == null ? List.of() : sourceFragmentIds, quotes, answersRequest, onAuthorityOf,
                caller);
        if (!result.replayed()) {
            affirmations.affirm(suggestion, session, quotes.getFirst(), null, result.canonicalPublicId(), caller);
        }
        return result;
    }
}
