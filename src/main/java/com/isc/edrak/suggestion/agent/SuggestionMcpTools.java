package com.isc.edrak.suggestion.agent;

import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.OriginSession;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * Helix's suggestions over MCP (owner, 18 October 2026): read them, and say
 * what came of one put to a person. A thin adapter: every rule is
 * {@link SuggestionsForAgents}'s. AFFIRMED has no door here; it is
 * {@code edrak.propose_pain}, {@code edrak.propose_experience},
 * {@code edrak.propose_transaction_pattern} or {@code edrak.propose_knowledge} with
 * {@code inspiredBy}, in the person's own words.
 */
@Component
public class SuggestionMcpTools {

    public static final String TOOL_RECALL_SUGGESTIONS = "edrak.recall_suggestions";
    public static final String TOOL_SUGGESTION_OUTCOME = "edrak.suggestion_outcome";

    private final SuggestionsForAgents suggestions;
    private final CallerIdentityResolver callerResolver;

    public SuggestionMcpTools(SuggestionsForAgents suggestions, CallerIdentityResolver callerResolver) {
        this.suggestions = suggestions;
        this.callerResolver = callerResolver;
    }

    @McpTool(name = TOOL_RECALL_SUGGESTIONS,
            description = """
                    Read Helix's suggestions: pains people might have, experiences worth developing, knowledge and \
                    transaction patterns (how value changes hands), \
                    as an outside agent offered them from its surveys and sources. They are nobody's words and not \
                    ISC's knowledge, and they are never on the owner's list. Use them to guide a conversation: a \
                    person who does not know which pain to name, an area an expert may have missed. Ask openly; \
                    never offer one as fact or read it out as something the person said. Each comes with its SUG- \
                    reference, its text, where Helix says it saw it (seenIn), the ENR- request it came from, and \
                    how people answered it so far (affirmedBy, declinedBy, notHeardBy) with the PAIN-/EXP-/TXP-/KN- refs \
                    proposed from their words. By area: the domain named, else your session's areas, else all.""")
    public SuggestionsForAgents.SuggestionRecall recallSuggestions(
            @McpToolParam(description = "Your session id: its areas are read when no domain is named.",
                    required = false)
            String sessionId,
            @McpToolParam(description = "The governed area (domain code).", required = false)
            String domain,
            @McpToolParam(description = "Only suggestions about this experience (EXP- id).", required = false)
            String experienceRef,
            @McpToolParam(description = "PAIN, EXPERIENCE, KNOWLEDGE or TRANSACTION_PATTERN.", required = false)
            String kind,
            @McpToolParam(description = "Words the suggestion should share.", required = false)
            String text,
            @McpToolParam(description = "At most this many; default 10, at most 50.", required = false)
            Integer limit) {

        return suggestions.recall(sessionId, domain, experienceRef, kind, text, limit, callerResolver.current());
    }

    @McpTool(name = TOOL_SUGGESTION_OUTCOME,
            description = """
                    Say what came of a Helix suggestion you asked a person about, from your own session: DECLINED \
                    when they did not recognise it, NOT_HEARD when you raised it and nobody answered to it. Counted \
                    once per person. Agreement is not recorded here: when the person tells you, in their own \
                    words, what the suggestion was about, bring those words with edrak.propose_pain, \
                    edrak.propose_experience, edrak.propose_transaction_pattern or edrak.propose_knowledge and \
                    inspiredBy: SUG-…, and their affirmation is recorded with them.""")
    public SuggestionsForAgents.OutcomeRecorded suggestionOutcome(
            @McpToolParam(description = "The session id edrak.relationship_open gave you: the conversation the "
                    + "suggestion was raised in.", required = true)
            String sessionId,
            @McpToolParam(description = "The suggestion's SUG- reference.", required = true)
            String suggestionRef,
            @McpToolParam(description = "DECLINED or NOT_HEARD.", required = true)
            String outcome,
            @McpToolParam(description = "The person's turn that answered, when there is one.", required = false)
            String turnRef) {

        return OriginSession.in(sessionId, () -> suggestions.outcome(sessionId, suggestionRef, outcome, turnRef,
                callerResolver.current()));
    }
}
