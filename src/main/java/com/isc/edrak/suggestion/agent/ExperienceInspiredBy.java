package com.isc.edrak.suggestion.agent;

import com.isc.edrak.experience.ProposeExperienceCommand;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.mcp.McpToolService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.SpokenWords;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code edrak.propose_experience} with {@code inspiredBy: SUG-…}: an
 * experience a person described, in their own words, after the agent asked
 * openly about one of Helix's suggestions. Held to what {@code propose_pain}
 * holds a pain to ({@link SpokenWords}): the agent's own session, and at least
 * one of the person's words, verbatim, in {@code sourceQuotes}. The
 * suggestion's own sentence — read back by the person, or copied into the
 * experience's name or intent — is refused. The proposal is made exactly as
 * without it, and the suggestion gains AFFIRMED with the {@code EXP-} ref, in
 * the same transaction; a replayed request records nothing again.
 */
@Component
public class ExperienceInspiredBy {

    private final McpToolService tools;
    private final SpokenWords spokenWords;
    private final SuggestionAffirmations affirmations;

    public ExperienceInspiredBy(McpToolService tools, SpokenWords spokenWords, SuggestionAffirmations affirmations) {
        this.tools = tools;
        this.spokenWords = spokenWords;
        this.affirmations = affirmations;
    }

    @Transactional
    public McpToolService.ProposeResult propose(String requestId, ProposeExperienceCommand command,
                                                List<String> sourceFragmentIds, List<String> sourceQuotes,
                                                String sessionId, String inspiredBy, CallerIdentity caller) {
        var session = spokenWords.heldSession(sessionId, "An experience inspired by a suggestion", caller);
        var quotes = (sourceQuotes == null ? List.<String>of() : sourceQuotes).stream()
                .filter(q -> q != null && !q.isBlank()).map(String::strip).toList();
        if (quotes.isEmpty()) {
            throw new RefusedException("PERSONS_WORDS_REQUIRED", 422, "An experience inspired by " + inspiredBy.strip()
                    + " stands on the person's own words: send at least one of them, verbatim, in sourceQuotes.",
                    "Quote what the person said about it, from your session.");
        }
        spokenWords.requireSpoken(session, quotes);
        var checked = new ArrayList<String>(quotes);
        checked.add(command.name());
        checked.add(command.intent());
        var suggestion = affirmations.requireCitable(inspiredBy, checked, caller);
        var result = tools.proposeExperience(requestId, command, sourceFragmentIds == null ? List.of()
                : sourceFragmentIds, quotes, caller);
        if (!result.replayed()) {
            affirmations.affirm(suggestion, session, quotes.getFirst(), null, result.canonicalPublicId(), caller);
        }
        return result;
    }
}
