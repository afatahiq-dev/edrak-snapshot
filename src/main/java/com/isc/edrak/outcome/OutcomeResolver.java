package com.isc.edrak.outcome;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * From an assembly's outcome words to the outcomes they name.
 *
 * <p>What this will and will not do is the whole design. It matches spelling —
 * {@code identity_verified}, {@code identity-verified} and
 * {@code identityVerified} are one word — and it reads what people have already
 * settled: the register's codes, the aliases, and the bindings made against
 * this assembly. It never matches meaning. {@code identity_confirmed} does not
 * become {@code identity_verified} because the two read alike to a model, and
 * nothing here writes to the register.
 *
 * <p>The reason is the standing rule this repository already applies to
 * capability twins: a heuristic that quietly rewrites a governed register is a
 * defect, not a feature. Two systems may legitimately use one word for
 * different things, and only a person can say which case this is. So an
 * uncertain word comes back as {@link OutcomeResolution.Verdict#CONTESTED} or
 * {@link OutcomeResolution.Verdict#UNREGISTERED} with a note saying what would
 * settle it, and the composition read shows it rather than dropping it.
 */
@Service
public class OutcomeResolver {

    private final OutcomeStateRepository states;
    private final OutcomeStateAliasRepository aliases;
    private final OutcomeStateBindingRepository bindings;

    public OutcomeResolver(OutcomeStateRepository states, OutcomeStateAliasRepository aliases,
                           OutcomeStateBindingRepository bindings) {
        this.states = states;
        this.aliases = aliases;
        this.bindings = bindings;
    }

    /**
     * One reading of the whole register.
     *
     * <p>Taken in one go rather than a query per word: resolving a portfolio
     * asks about every word of every confirmed assembly, and the register is
     * small enough that reading it once is both faster and easier to reason
     * about than a query whose answer could change halfway through the loop.
     */
    @Transactional(readOnly = true)
    public View read() {
        var byId = new LinkedHashMap<UUID, OutcomeState>();
        var byWord = new LinkedHashMap<String, OutcomeState>();
        for (var state : states.findAll()) {
            byId.put(state.getId(), state);
            if (inUse(state)) {
                byWord.put(state.word(), state);
            }
        }

        var byAlias = new LinkedHashMap<String, OutcomeState>();
        for (var alias : aliases.findAll()) {
            var target = byId.get(alias.getOutcomeStateId());
            if (target != null && inUse(target)) {
                byAlias.put(OutcomeWord.normalise(alias.getAlias()), target);
            }
        }

        var live = new LinkedHashMap<UUID, Map<String, OutcomeStateBinding>>();
        var precedent = new LinkedHashMap<String, LinkedHashSet<OutcomeState>>();
        for (var binding : bindings.findByStateIn(
                List.of(LifecycleState.PROPOSED, LifecycleState.CONFIRMED))) {
            var word = OutcomeWord.normalise(binding.getOutcome());
            live.computeIfAbsent(binding.getAssemblyId(), key -> new LinkedHashMap<>())
                    .put(word, binding);
            // Only confirmed bindings count as precedent. A proposal is
            // EdrakQi's opinion, and one opinion is not evidence that two
            // teams disagree.
            var target = byId.get(binding.getOutcomeStateId());
            if (binding.getState() == LifecycleState.CONFIRMED && target != null) {
                precedent.computeIfAbsent(word, key -> new LinkedHashSet<>()).add(target);
            }
        }

        return new View(byId, byWord, byAlias, live, precedent);
    }

    /** Resolves one word, for a caller that has only one to ask about. */
    @Transactional(readOnly = true)
    public OutcomeResolution resolve(UUID assemblyId, String word) {
        return read().resolve(assemblyId, word);
    }

    /**
     * A rejected or archived outcome is not a word the enterprise uses.
     * Resolving to one would revive a decision somebody took.
     */
    private static boolean inUse(OutcomeState state) {
        return state.getState() == LifecycleState.PROPOSED
                || state.getState() == LifecycleState.CONFIRMED;
    }

    /**
     * The register as it stood when it was read, and the rules for reading a
     * word against it.
     */
    public static final class View {

        private final Map<UUID, OutcomeState> byId;
        private final Map<String, OutcomeState> byWord;
        private final Map<String, OutcomeState> byAlias;
        private final Map<UUID, Map<String, OutcomeStateBinding>> live;
        private final Map<String, LinkedHashSet<OutcomeState>> precedent;

        private View(Map<UUID, OutcomeState> byId, Map<String, OutcomeState> byWord,
                     Map<String, OutcomeState> byAlias,
                     Map<UUID, Map<String, OutcomeStateBinding>> live,
                     Map<String, LinkedHashSet<OutcomeState>> precedent) {
            this.byId = byId;
            this.byWord = byWord;
            this.byAlias = byAlias;
            this.live = live;
            this.precedent = precedent;
        }

        /**
         * What this assembly's word means.
         *
         * <p>A binding wins outright, because it is the answer to this exact
         * question and somebody wrote it deliberately. Otherwise the word is
         * matched against the register's codes and aliases, and against what
         * other assemblies have confirmed the same word to mean — and where
         * those disagree, the word is contested and nothing is resolved.
         */
        public OutcomeResolution resolve(UUID assemblyId, String wordAsWritten) {
            var word = OutcomeWord.normalise(wordAsWritten);
            var binding = live.getOrDefault(assemblyId, Map.of()).get(word);
            if (binding != null) {
                var bound = byId.get(binding.getOutcomeStateId());
                var settled = binding.getState() == LifecycleState.CONFIRMED;
                return OutcomeResolution.of(wordAsWritten,
                        settled ? OutcomeResolution.Verdict.SETTLED
                                : OutcomeResolution.Verdict.BINDING_PROPOSED,
                        bound,
                        settled
                                ? "Bound in this assembly by %s (%s)."
                                        .formatted(binding.getValidatedBy(),
                                                binding.getBasis().name().toLowerCase())
                                : "Proposed for this assembly by %s; nobody has confirmed it."
                                        .formatted(binding.getCreatedBy()));
            }

            var byCode = byWord.get(word);
            var byAliasMatch = byAlias.get(word);
            var elsewhere = precedent.getOrDefault(word, new LinkedHashSet<>());

            var candidates = new LinkedHashSet<OutcomeState>();
            if (byCode != null) {
                candidates.add(byCode);
            }
            if (byAliasMatch != null) {
                candidates.add(byAliasMatch);
            }
            candidates.addAll(elsewhere);

            if (candidates.size() > 1) {
                // The case this whole design exists for: one word, two
                // outcomes, both asserted by somebody. Deciding it here would
                // make one team's vocabulary silently govern another's.
                return OutcomeResolution.nothing(wordAsWritten,
                        OutcomeResolution.Verdict.CONTESTED,
                        candidates.stream()
                                .map(state -> "%s (%s)".formatted(state.getPublicId(),
                                        state.getCode()))
                                .toList(),
                        "'%s' already names more than one outcome. Bind it in this assembly "
                                .formatted(wordAsWritten)
                                + "to the one meant here, or give the two words that differ.");
            }

            if (byCode != null) {
                return OutcomeResolution.of(wordAsWritten, OutcomeResolution.Verdict.BY_CODE,
                        byCode, "The register writes this outcome the same way.");
            }
            if (byAliasMatch != null) {
                return OutcomeResolution.of(wordAsWritten, OutcomeResolution.Verdict.BY_ALIAS,
                        byAliasMatch, "'%s' was settled as another word for %s."
                                .formatted(wordAsWritten, byAliasMatch.getCode()));
            }
            if (elsewhere.size() == 1) {
                // Somebody settled this word in another assembly. That is
                // worth saying and not worth acting on: the same word meaning
                // the same thing twice is exactly what cannot be assumed.
                var only = elsewhere.iterator().next();
                return OutcomeResolution.nothing(wordAsWritten,
                        OutcomeResolution.Verdict.UNREGISTERED,
                        List.of("%s (%s)".formatted(only.getPublicId(), only.getCode())),
                        ("Another assembly binds '%s' to %s. If this assembly means the same "
                                + "outcome, bind it here and say so.")
                                .formatted(wordAsWritten, only.getPublicId()));
            }

            return OutcomeResolution.nothing(wordAsWritten,
                    OutcomeResolution.Verdict.UNREGISTERED, List.of(),
                    ("No outcome is written '%s'. Register it, or bind this word to an "
                            + "outcome that already exists.").formatted(wordAsWritten));
        }
    }
}
