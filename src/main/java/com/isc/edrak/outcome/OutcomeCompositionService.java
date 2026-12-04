package com.isc.edrak.outcome;

import com.isc.edrak.assembly.AssemblyNotFoundException;
import com.isc.edrak.assembly.AssemblyRepository;
import com.isc.edrak.assembly.AssemblyVersion;
import com.isc.edrak.assembly.AssemblyVersionRepository;
import com.isc.edrak.experience.Experience;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.governance.LifecycleState;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/**
 * Which experiences produce the outcome that this experience requires.
 *
 * <p>The question the outcome register exists for, and the owner's sentence of
 * 24 September made answerable: <em>"some experiences are ingredients for
 * others"</em>. Nobody declares that relation here. An assembly already states
 * what each step requires and what it produces, and the composition falls out
 * of matching those statements across experiences exactly as the step
 * dependency graph falls out of matching them within one — the difference
 * being that the words now point at an identity, so they can match at all.
 *
 * <p>Derived rather than declared, for the reason the EAL validator already
 * demonstrates: a hand-drawn pointer between two experiences drifts from what
 * they actually do, and a computed one cannot. A composition that stops being
 * true stops being reported the moment the assembly changes.
 *
 * <p>What the reading will not do is guess. Every requirement is listed,
 * including the ones no outcome could be found for, with what would settle
 * them; and every link says how it was reached, so a match by spelling is
 * never mistaken for an agreement two people made.
 *
 * <p>It also writes nothing. A composition read here is recomputed from the
 * confirmed assemblies every time it is asked for, so there is no second copy
 * of it to go stale, and no edge in the graph asserting a relation that the
 * next version of an assembly may have ended. Where the enterprise wants to
 * <em>state</em> that one experience is composed of another — because someone
 * decided it, rather than because the outcomes happen to line up today — that
 * is the governed {@code COMPOSED_OF} relationship, proposed and confirmed by
 * a person like any other. This service is the evidence for such a proposal,
 * never a substitute for it.
 */
@Service
public class OutcomeCompositionService {

    private final ExperienceRepository experiences;
    private final AssemblyRepository assemblies;
    private final AssemblyVersionRepository versions;
    private final OutcomeResolver resolver;

    public OutcomeCompositionService(ExperienceRepository experiences,
                                     AssemblyRepository assemblies,
                                     AssemblyVersionRepository versions,
                                     OutcomeResolver resolver) {
        this.experiences = experiences;
        this.assemblies = assemblies;
        this.versions = versions;
        this.resolver = resolver;
    }

    /**
     * An experience that produces an outcome another one needs.
     *
     * @param via                  how the producer's own word was placed, so a
     *                             composition resting on two spelling matches
     *                             is distinguishable from one two people settled
     * @param completesTheirSuccess whether producing it is what the producing
     *                             experience is <em>for</em>, rather than
     *                             something it happens to leave behind on the way
     */
    public record Producer(String experienceCode, String experiencePublicId,
                           String assemblyPublicId, String stepKey, String wordAsWritten,
                           OutcomeResolution.Verdict via, boolean completesTheirSuccess) {
    }

    /**
     * One thing this experience needs and does not make for itself.
     *
     * @param declaredAsPrecondition whether the assembly names it as context it
     *                               assumes, rather than leaving it as a step's
     *                               requirement nothing in the assembly meets
     */
    public record RequiredOutcome(String wordAsWritten, boolean declaredAsPrecondition,
                                  OutcomeResolution resolution, List<Producer> producedBy) {

        public RequiredOutcome {
            producedBy = List.copyOf(producedBy);
        }
    }

    /** What an experience needs from the rest of the portfolio, and who has it. */
    public record CompositionReading(String experienceCode, String experiencePublicId,
                                     String assemblyPublicId, long assemblyVersion,
                                     List<RequiredOutcome> requires) {

        public CompositionReading {
            requires = List.copyOf(requires);
        }

        /**
         * The requirements no outcome could be placed against. Read this
         * before the rest: an answer about composition is only as complete as
         * the words it managed to understand.
         */
        public List<RequiredOutcome> unplaced() {
            return requires.stream().filter(required -> !required.resolution().isResolved())
                    .toList();
        }

        /** Requirements that resolved and that nothing in the portfolio produces. */
        public List<RequiredOutcome> unmet() {
            return requires.stream()
                    .filter(required -> required.resolution().isResolved())
                    .filter(required -> required.producedBy().isEmpty())
                    .toList();
        }
    }

    /**
     * What this experience takes from outside itself, and which experiences
     * could supply it.
     *
     * <p>"Outside itself" is computed, not declared: everything the steps
     * require or the document declares as a precondition, less everything the
     * steps produce. That set is precisely what another experience could be an
     * ingredient for.
     */
    /**
     * The same reading, for a caller that is only curious.
     *
     * <p>{@link #readingFor(String)} refuses an experience with no confirmed
     * flow, which is right when someone asked for the composition and wrong
     * when composition is one line of a larger answer: an experience without an
     * assembly is the normal early state, not an error. And an exception thrown
     * inside a transaction is not undone by catching it — the transaction is
     * already marked rollback-only, so a swallowed refusal fails the whole read
     * at commit. This asks without throwing.
     */
    @Transactional(readOnly = true)
    public java.util.Optional<CompositionReading> readingIfAssembled(String reference) {
        var experience = experiences.findByCode(reference)
                .or(() -> experiences.findByPublicId(reference))
                .orElse(null);
        if (experience == null) {
            return java.util.Optional.empty();
        }
        var assembly = assemblies.findByExperienceId(experience.getId()).orElse(null);
        if (assembly == null
                || versions.findByAssemblyIdAndState(assembly.getId(), LifecycleState.CONFIRMED).isEmpty()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(readingFor(reference));
    }

    @Transactional(readOnly = true)
    public CompositionReading readingFor(String reference) {
        var experience = requireExperience(reference);
        var assembly = assemblies.findByExperienceId(experience.getId())
                .orElseThrow(() -> new AssemblyNotFoundException(reference));
        var version = versions.findByAssemblyIdAndState(assembly.getId(), LifecycleState.CONFIRMED)
                .orElseThrow(() -> new AssemblyNotFoundException(reference));

        var register = resolver.read();
        var producedHere = new LinkedHashSet<String>();
        for (var node : version.getNodes()) {
            node.getProducesOutcomes().forEach(word -> producedHere.add(OutcomeWord.normalise(word)));
        }

        // Preconditions first: they are the author's own statement of what
        // this experience assumes somebody else has already done, which is the
        // clearest place a composition begins.
        var needed = new LinkedHashMap<String, String>();
        var preconditions = new LinkedHashSet<String>();
        for (var precondition : version.getPreconditions()) {
            var word = OutcomeWord.normalise(precondition);
            preconditions.add(word);
            needed.putIfAbsent(word, precondition);
        }
        for (var node : version.getNodes()) {
            for (var required : node.getRequiresOutcomes()) {
                var word = OutcomeWord.normalise(required);
                if (!producedHere.contains(word)) {
                    needed.putIfAbsent(word, required);
                }
            }
        }

        var producers = producersByOutcome(assembly.getId(), register);

        var requires = new ArrayList<RequiredOutcome>();
        needed.forEach((word, asWritten) -> {
            var resolution = register.resolve(assembly.getId(), asWritten);
            var supplied = resolution.isResolved()
                    ? producers.getOrDefault(resolution.outcomePublicId(), List.of())
                    : List.<Producer>of();
            requires.add(new RequiredOutcome(asWritten, preconditions.contains(word),
                    resolution, supplied));
        });

        return new CompositionReading(experience.getCode(), experience.getPublicId(),
                assembly.getPublicId(), version.getVersion(), requires);
    }

    /** One experience that needs something this one makes. */
    public record Dependent(String experienceCode, String experiencePublicId, String assemblyPublicId,
                            String wordAsWritten, boolean declaredAsPrecondition) {
    }

    /**
     * Which experiences this one is an ingredient of.
     *
     * <p>The other direction of {@link #readingFor(String)}, and the one that
     * changes what a person decides. Knowing what an experience depends on
     * tells you whether it can run; knowing what depends on *it* tells you what
     * a change to it costs, and whether a friction met inside it is one problem
     * or five. A remedy placed in a shared ingredient is placed once.
     *
     * <p>Derived the same way and stored nowhere: this experience's produced
     * outcomes, resolved to the register, matched against what every other
     * confirmed assembly needs and does not make for itself.
     */
    @Transactional(readOnly = true)
    public List<Dependent> dependentsOf(String reference) {
        var experience = requireExperience(reference);
        var assembly = assemblies.findByExperienceId(experience.getId()).orElse(null);
        if (assembly == null) {
            return List.of();
        }
        var version = versions.findByAssemblyIdAndState(assembly.getId(), LifecycleState.CONFIRMED).orElse(null);
        if (version == null) {
            return List.of();
        }
        var register = resolver.read();
        // What this one makes, as the register knows it.
        var madeHere = new LinkedHashSet<String>();
        for (var node : version.getNodes()) {
            for (var produced : node.getProducesOutcomes()) {
                var resolution = register.resolve(assembly.getId(), produced);
                if (resolution.isResolved()) {
                    madeHere.add(resolution.outcomePublicId());
                }
            }
        }
        if (madeHere.isEmpty()) {
            return List.of();
        }
        var out = new ArrayList<Dependent>();
        for (var other : versions.findByState(LifecycleState.CONFIRMED)) {
            var theirs = other.getAssembly();
            if (theirs.getId().equals(assembly.getId())) {
                continue;
            }
            var them = experiences.findById(theirs.getExperienceId()).orElse(null);
            if (them == null) {
                continue;
            }
            // What they make for themselves is not something they need from us.
            var theyMake = new LinkedHashSet<String>();
            for (var node : other.getNodes()) {
                node.getProducesOutcomes().forEach(word -> theyMake.add(OutcomeWord.normalise(word)));
            }
            var seen = new LinkedHashSet<String>();
            for (var precondition : other.getPreconditions()) {
                noteDependent(register, theirs, them, precondition, true, madeHere, seen, out);
            }
            for (var node : other.getNodes()) {
                for (var required : node.getRequiresOutcomes()) {
                    if (!theyMake.contains(OutcomeWord.normalise(required))) {
                        noteDependent(register, theirs, them, required, false, madeHere, seen, out);
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    private void noteDependent(OutcomeResolver.View register, com.isc.edrak.assembly.Assembly theirs,
                               com.isc.edrak.experience.Experience them, String word, boolean precondition,
                               java.util.Set<String> madeHere, java.util.Set<String> seen, List<Dependent> out) {
        var resolution = register.resolve(theirs.getId(), word);
        if (!resolution.isResolved() || !madeHere.contains(resolution.outcomePublicId())) {
            return;
        }
        // One line per outcome per experience: the same word required by three
        // of their steps is one dependency, not three.
        if (seen.add(resolution.outcomePublicId())) {
            out.add(new Dependent(them.getCode(), them.getPublicId(), theirs.getPublicId(), word, precondition));
        }
    }

    /**
     * Words in confirmed assemblies that no canonical outcome covers, and
     * words that cover more than one.
     *
     * <p>The same shape as {@code CapabilityReferenceService.likelyTwins()},
     * and for the same reason: this reports and never merges. A word used in
     * four assemblies and registered nowhere is strong evidence that the
     * enterprise has an outcome it has never named — and it is still only
     * evidence, because the four may not mean the same thing. What engineering
     * owes is to notice and to say so.
     */
    @Transactional(readOnly = true)
    public List<UnsettledWord> unsettled() {
        var register = resolver.read();
        var byWord = new LinkedHashMap<String, UnsettledDraft>();
        for (var version : versions.findByState(LifecycleState.CONFIRMED)) {
            var assemblyId = version.getAssembly().getId();
            var where = "%s/%s".formatted(experienceCodeOf(version), version.getAssembly().getPublicId());
            for (var word : wordsOf(version)) {
                var resolution = register.resolve(assemblyId, word);
                if (resolution.isResolved()) {
                    continue;
                }
                byWord.computeIfAbsent(OutcomeWord.normalise(word),
                                key -> new UnsettledDraft(word, resolution))
                        .usedBy.add(where);
            }
        }
        return byWord.values().stream()
                .map(draft -> new UnsettledWord(draft.wordAsWritten,
                        draft.resolution.verdict(), List.copyOf(draft.usedBy),
                        draft.resolution.note()))
                .toList();
    }

    /**
     * A word in use that the register cannot place, and everywhere it is used.
     *
     * @param usedBy experience and assembly, so a person settling it can see
     *               whether the uses plausibly mean one thing
     */
    public record UnsettledWord(String wordAsWritten, OutcomeResolution.Verdict verdict,
                                List<String> usedBy, String note) {
    }

    private static final class UnsettledDraft {

        private final String wordAsWritten;
        private final OutcomeResolution resolution;
        private final LinkedHashSet<String> usedBy = new LinkedHashSet<>();

        private UnsettledDraft(String wordAsWritten, OutcomeResolution resolution) {
            this.wordAsWritten = wordAsWritten;
            this.resolution = resolution;
        }
    }

    /**
     * Every confirmed assembly's produced outcomes, indexed by the canonical
     * outcome they resolve to.
     *
     * <p>Read in one pass over the confirmed assemblies rather than a query
     * per requirement: the portfolio is the answer to every requirement at
     * once, and asking about each one separately would resolve the same words
     * repeatedly against a register that must not change midway.
     */
    private LinkedHashMap<String, List<Producer>> producersByOutcome(
            UUID excludingAssemblyId, OutcomeResolver.View register) {
        var byOutcome = new LinkedHashMap<String, List<Producer>>();
        for (var version : versions.findByState(LifecycleState.CONFIRMED)) {
            var assembly = version.getAssembly();
            if (assembly.getId().equals(excludingAssemblyId)) {
                // An experience is not its own ingredient. Its steps feeding
                // each other is the assembly's own dependency graph, which
                // V008 already derives.
                continue;
            }
            var experience = experiences.findById(assembly.getExperienceId()).orElse(null);
            if (experience == null) {
                continue;
            }
            var success = new LinkedHashSet<String>();
            version.getSuccessRequires()
                    .forEach(word -> success.add(OutcomeWord.normalise(word)));

            for (var node : version.getNodes()) {
                for (var produced : node.getProducesOutcomes()) {
                    var resolution = register.resolve(assembly.getId(), produced);
                    if (!resolution.isResolved()) {
                        continue;
                    }
                    byOutcome.computeIfAbsent(resolution.outcomePublicId(),
                                    key -> new ArrayList<>())
                            .add(new Producer(experience.getCode(), experience.getPublicId(),
                                    assembly.getPublicId(), node.getNodeKey(), produced,
                                    resolution.verdict(),
                                    success.contains(OutcomeWord.normalise(produced))));
                }
            }
        }
        return byOutcome;
    }

    private List<String> wordsOf(AssemblyVersion version) {
        var words = new LinkedHashSet<String>(version.getPreconditions());
        for (var node : version.getNodes()) {
            words.addAll(node.getRequiresOutcomes());
            words.addAll(node.getProducesOutcomes());
        }
        words.addAll(version.getSuccessRequires());
        return List.copyOf(words);
    }

    private String experienceCodeOf(AssemblyVersion version) {
        return experiences.findById(version.getAssembly().getExperienceId())
                .map(Experience::getCode)
                .orElse(version.getAssembly().getPublicId());
    }

    private Experience requireExperience(String reference) {
        return experiences.findByCode(reference)
                .or(() -> experiences.findByPublicId(reference))
                .orElseThrow(() -> new ExperienceNotFoundException(reference));
    }
}
