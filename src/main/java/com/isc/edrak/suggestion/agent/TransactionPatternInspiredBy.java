package com.isc.edrak.suggestion.agent;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.SpokenWords;
import com.isc.edrak.transaction.ProposeTransactionPatternCommand;
import com.isc.edrak.transaction.TransactionPatternRegister;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code edrak.propose_transaction_pattern} with {@code inspiredBy: SUG-…}
 * (owner, 18 October 2026: Helix's transaction-pattern ideas are suggestions
 * too). The same rule as {@link ExperienceInspiredBy}: the agent's own
 * session, the person's words verbatim in {@code sourceQuotes}, the
 * suggestion's own sentence refused (read back, or copied into the pattern's
 * name or summary), and AFFIRMED recorded with the {@code TXP-} ref in the
 * same transaction. A proposal that returned the pattern already standing
 * (nothing created, no new version) records the affirmation all the same: the
 * person said it; the register counts each person once.
 */
@Component
public class TransactionPatternInspiredBy {

    private final TransactionPatternRegister patterns;
    private final SpokenWords spokenWords;
    private final SuggestionAffirmations affirmations;

    public TransactionPatternInspiredBy(TransactionPatternRegister patterns, SpokenWords spokenWords,
                                        SuggestionAffirmations affirmations) {
        this.patterns = patterns;
        this.spokenWords = spokenWords;
        this.affirmations = affirmations;
    }

    @Transactional
    public TransactionPatternRegister.Proposed propose(ProposeTransactionPatternCommand command,
                                                       List<String> sourceQuotes, String sessionId,
                                                       String inspiredBy, CallerIdentity caller) {
        var session = spokenWords.heldSession(sessionId, "A transaction pattern inspired by a suggestion", caller);
        var quotes = (sourceQuotes == null ? List.<String>of() : sourceQuotes).stream()
                .filter(q -> q != null && !q.isBlank()).map(String::strip).toList();
        if (quotes.isEmpty()) {
            throw new RefusedException("PERSONS_WORDS_REQUIRED", 422, "A transaction pattern inspired by "
                    + inspiredBy.strip() + " stands on the person's own words: send at least one of them, verbatim, "
                    + "in sourceQuotes.", "Quote what the person said about it, from your session.");
        }
        spokenWords.requireSpoken(session, quotes);
        var checked = new ArrayList<String>(quotes);
        checked.add(command.name());
        checked.add(command.summary());
        var suggestion = affirmations.requireCitable(inspiredBy, checked, caller);
        var proposed = patterns.propose(command, caller);
        affirmations.affirm(suggestion, session, quotes.getFirst(), null, proposed.ref(), caller);
        return proposed;
    }
}
