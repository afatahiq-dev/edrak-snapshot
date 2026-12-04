package com.isc.edrak.manufacturing;

import com.isc.edrak.alternative.DesignAlternativeProperties;
import com.isc.edrak.alternative.DesignAlternatives;
import com.isc.edrak.alternative.OutcomePainLinks;
import com.isc.edrak.capabilitycontext.CapabilityStandings;
import com.isc.edrak.constitution.vision.VisionStatementReader;
import com.isc.edrak.experience.Experience;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import com.isc.edrak.suggestion.HelixSuggestionView;
import com.isc.edrak.suggestion.SuggestionKind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * EdrakQi drafts an experience's design alternatives and compares them (V159; ADR-100 part C), as one step of the
 * manufacturing engine's walk ({@link ManufacturingEngine}).
 *
 * <p>The options come from the record: the journey as drawn (the assembly standing for the experience, confirmed else
 * proposed), each confirmed solution (SOL-) for the experience or for a pain behind it, and each alternative
 * explanation Helix offered of such a pain (a SUG- of kind ALTERNATIVE, V154). Each is filed once, by its basis, with a
 * first comparison. When the pain version in force changes (a new wording confirmed), each live alternative is compared
 * again: a new round citing the new version; the earlier round stays.
 *
 * <p>ADR-103 part K (audit C-1, C-4, C-6, C-7, C-9): each option is compared on its own record. A capability is
 * available only when ISC's register holds it confirmed and live ({@link CapabilityStandings}); anything else it needs
 * is a gap, PROMISED (a GAP- a person accepted, or a builder's announcement) or MISSING. The facets a design decides
 * (journey, capabilities, how value moves) are covered only by what the option itself brings; the requirements it
 * touches say which of their expected facets this option leaves open; friction, complexity, uncertainty and the
 * outcome are counted from its own steps, capabilities and links, and are "not assessed" where the record gives no
 * basis. The pain a design answers by default is the one a person ruled core (PCR-), else the first by the old order,
 * labelled "no core ruling".
 *
 * <p>Self-correction, as for the journey: a draft of EdrakQi's own, still PROPOSED, whose basis no longer stands (the
 * assembly version was replaced, the solution is no longer confirmed, the suggestion is gone or declined) is withdrawn
 * with its reason. Nothing a person filed or decided is touched. It chooses nothing: that is a person's act.
 */
@Component
public class AlternativeDrafts {

    private static final Logger log = LoggerFactory.getLogger(AlternativeDrafts.class);

    static final String STALE = "its basis no longer stands on the record (drafted again by the engine)";
    /** The facets a confirmed transaction pattern speaks for (RecordEvidence). */
    static final List<String> PATTERN_FACETS = List.of("business-model", "money-flow", "trust", "dispute",
            "cost-owners");
    /**
     * C-6: the facets a design decides. The experience's own coverage of these is not the option's: an option covers
     * one only by what it brings (its steps, its capabilities, the transaction patterns it runs through). The other
     * facets (the pain, the personas, the law that binds it…) are the experience's, and every option shares them.
     */
    static final Set<String> DESIGN_FACETS = Set.of("journey", "capabilities", "business-model", "money-flow", "trust",
            "dispute", "cost-owners");

    private final JdbcTemplate jdbc;
    private final DesignAlternatives register;
    private final OutcomePainLinks outcomes;
    private final DesignAlternativeProperties properties;
    private final CapabilityStandings standings;
    private final ObjectProvider<HelixSuggestionRegister> suggestions;
    private final ObjectProvider<ConstitutionalRequirements> requirements;
    private final ObjectProvider<VisionStatementReader> vision;

    public AlternativeDrafts(JdbcTemplate jdbc, DesignAlternatives register, OutcomePainLinks outcomes,
                             DesignAlternativeProperties properties, CapabilityStandings standings,
                             ObjectProvider<HelixSuggestionRegister> suggestions,
                             ObjectProvider<ConstitutionalRequirements> requirements,
                             ObjectProvider<VisionStatementReader> vision) {
        this.jdbc = jdbc;
        this.register = register;
        this.outcomes = outcomes;
        this.properties = properties;
        this.standings = standings;
        this.suggestions = suggestions;
        this.requirements = requirements;
        this.vision = vision;
    }

    public boolean on() {
        return properties.draft();
    }

    /**
     * One pain behind the experience, and the version of it in force (confirmed); null version when none is.
     * {@code ruling} is the live PCR- of a person who ruled it core; null when nobody did.
     */
    record PainInForce(String ref, Long version, String statement, String ruling) {

        PainInForce(String ref, Long version, String statement) {
            this(ref, version, statement, null);
        }
    }

    /**
     * One option the record offers, before it is filed: its own facets, the facets it leaves open whatever the
     * experience says, its steps and their deliberate actions (null when the record does not say), and the
     * transaction patterns it runs through.
     */
    record Option(DesignAlternatives.NewAlternative alternative, Set<String> ownFacets, Set<String> openFacets,
                  Integer steps, Integer interactionCost, List<String> patterns) {
    }

    /**
     * Drafts and compares the experience's alternatives; what it did, in words. Never throws: a draft refused is
     * logged and the walk goes on.
     */
    public List<String> draft(Experience experience, ExperienceVersion version,
                              ExperienceJourneyService.Journey journey) {
        var did = new ArrayList<String>();
        // The kill switch and the scoped launch: off, or none of the experience's areas listed, nothing is drafted.
        if (!properties.draftsIn(version.getDomainCodes())) {
            return did;
        }
        var ref = experience.getPublicId();
        List<PainInForce> pains;
        List<Option> options;
        DesignAlternatives.OfExperience filedSoFar;
        Context context;
        var system = ManufacturingEngine.system();
        try {
            pains = pains(experience, version);
            options = options(experience, version, journey, pains);
            var keys = new LinkedHashSet<String>();
            options.forEach(o -> keys.add(o.alternative().basisKey()));
            // Its own drafts whose basis is gone are taken back first.
            for (var alt : register.live(ref)) {
                if (ManufacturingEngine.ACTOR.equals(alt.proposedBy()) && "PROPOSED".equals(alt.state())
                        && !keys.contains(alt.basisKey())) {
                    register.withdrawOwn(alt.ref(), STALE + ": " + alt.basisKey(), system)
                            .ifPresent(w -> did.add("withdrew its own alternative " + w.ref()));
                }
            }
            filedSoFar = register.forExperience(ref, system);
            context = context(experience, version, journey);
        } catch (RuntimeException failed) {
            log.warn("EdrakQi could not draft the design alternatives of {}: {}", ref, failed.getMessage());
            return did;
        }
        var live = new LinkedHashMap<String, DesignAlternatives.Alternative>();
        var setAside = new LinkedHashMap<String, DesignAlternatives.Alternative>();
        for (var a : filedSoFar.alternatives()) {
            if (a.live()) {
                live.put(a.basisKey(), a);
            } else if ("SET_ASIDE".equals(a.state())) {
                setAside.putIfAbsent(a.basisKey(), a);
            }
        }
        // One option at a time: one refused (a concurrent walk filing the same basis first) never skips the rest.
        for (var o : options) {
            try {
                draftOne(ref, o, pains, version, context, live, setAside, system, did);
            } catch (RuntimeException failed) {
                log.warn("EdrakQi could not draft the design alternative {} of {}: {}", o.alternative().basisKey(),
                        ref, failed.getMessage());
            }
        }
        return did;
    }

    private void draftOne(String ref, Option o, List<PainInForce> pains, ExperienceVersion version, Context context,
                          Map<String, DesignAlternatives.Alternative> live,
                          Map<String, DesignAlternatives.Alternative> setAside,
                          com.isc.edrak.security.CallerIdentity system, List<String> did) {
        var standing = live.get(o.alternative().basisKey());
        var pain = painOf(o.alternative().painRef(), pains);
        if (standing == null) {
            // A basis a person set aside is not proposed again until the pain it answers is worded anew: new
            // evidence may change the design, the same evidence does not reopen a person's decision.
            var decided = setAside.get(o.alternative().basisKey());
            if (decided != null && (decided.latest() == null || Objects.equals(decided.latest().painVersion(),
                    pain == null ? null : pain.version()))) {
                return;
            }
            if (live.size() >= properties.most()) {
                return;
            }
            var a = o.alternative();
            if (decided != null) {
                // Proposed again on new evidence: it says which decision it reopens.
                var causedBy = new ArrayList<>(a.causedBy());
                causedBy.add(decided.ref());
                a = new DesignAlternatives.NewAlternative(a.name(), a.description(), a.basis(), a.basisKey(),
                        a.outcomeRef(), a.outcomeText(), a.painRef(), a.restsOn(), a.capabilities(), causedBy,
                        a.classification());
            }
            var filed = register.file(ref, a, comparison(o, pain, version, context, null), system);
            live.put(filed.basisKey(), filed);
            did.add("drafted the design alternative " + filed.ref() + " (" + filed.name() + ")");
            return;
        }
        var latest = standing.latest();
        var sameVersion = latest != null && Objects.equals(latest.painRef(), pain == null ? null : pain.ref())
                && Objects.equals(latest.painVersion(), pain == null ? null : pain.version());
        if (!sameVersion) {
            register.compare(standing.ref(), comparison(o, pain, version, context, latest), system);
            did.add("compared " + standing.ref() + " again against " + (pain == null ? "no confirmed pain"
                    : pain.ref() + " v" + pain.version()));
            return;
        }
        // ADR-102 A: the gate judges the chosen design's newest round, so that round must say what is true now. The
        // chosen one is compared again when its facts moved (a requirement met or no longer met, a gap filed or gone,
        // a new experience version), not only when the pain is worded anew. The others wait for a new wording.
        if ("CHOSEN".equals(standing.state()) && latest != null) {
            var now = comparison(o, pain, version, context, latest);
            if (latest.experienceVersion() != now.experienceVersion()
                    || !sameRequirements(latest.constitutional(), now.constitutional())
                    || !sameGaps(latest.gaps(), now.gaps())) {
                register.compare(standing.ref(), now, system);
                did.add("compared the chosen design " + standing.ref() + " again: its facts changed");
            }
        }
    }

    /**
     * The gaps of two rounds say the same: the same capabilities, each with the same GAP-, and — when the earlier
     * round said it (V167 on) — the same kind. A round from before V167 is not compared again only for lacking kinds.
     */
    static boolean sameGaps(List<DesignAlternatives.Gap> before, List<DesignAlternatives.Gap> now) {
        var was = before == null ? List.<DesignAlternatives.Gap>of() : before;
        var is = now == null ? List.<DesignAlternatives.Gap>of() : now;
        if (was.size() != is.size()) {
            return false;
        }
        for (var i = 0; i < was.size(); i++) {
            var b = was.get(i);
            var n = is.get(i);
            if (!Objects.equals(b.capability(), n.capability()) || !Objects.equals(b.standing(), n.standing())
                    || (b.kind() != null && !Objects.equals(b.kind(), n.kind()))) {
                return false;
            }
        }
        return true;
    }

    /** The requirements of two rounds say the same: tag and met, in order (what the gate reads). */
    static boolean sameRequirements(List<DesignAlternatives.Requirement> before,
                                    List<DesignAlternatives.Requirement> now) {
        var b = before == null ? List.<String>of() : before.stream().map(r -> r.tag() + "=" + r.met()).toList();
        var n = now == null ? List.<String>of() : now.stream().map(r -> r.tag() + "=" + r.met()).toList();
        return b.equals(n);
    }

    // ── the options ───────────────────────────────────────────────────────

    private List<Option> options(Experience experience, ExperienceVersion version,
                                 ExperienceJourneyService.Journey journey, List<PainInForce> pains) {
        var out = new ArrayList<Option>();
        // C-9: the pain ruled core first (pains() orders it so), else the old order.
        var primary = pains.isEmpty() ? null : pains.getFirst();
        var confirmedPatterns = journey.readiness() == null ? List.<String>of()
                : journey.readiness().transactionPatterns().stream().filter(p -> "CONFIRMED".equals(p.state()))
                .map(ExperienceJourneyService.PatternBehind::ref).toList();

        // 1. The journey as drawn.
        var assembly = jdbc.queryForList("SELECT a.public_id, v.id AS version_id, v.version, v.intent, v.classification "
                + "FROM assembly a JOIN assembly_version v ON v.assembly_id = a.id WHERE a.experience_id = ? "
                + "AND v.state IN ('PROPOSED', 'CONFIRMED') ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 ELSE 1 END, "
                + "v.version DESC LIMIT 1", experience.getId());
        if (!assembly.isEmpty()) {
            var a = assembly.getFirst();
            var asm = String.valueOf(a.get("public_id"));
            var restsOn = new ArrayList<String>();
            restsOn.add(asm);
            restsOn.addAll(confirmedPatterns);
            var own = new LinkedHashSet<String>(List.of("journey"));
            if (!confirmedPatterns.isEmpty()) {
                own.addAll(PATTERN_FACETS);
            }
            // C-6: its capabilities are its own steps', not the experience's list.
            var nodes = jdbc.queryForList("SELECT capability_ref, interaction_cost FROM assembly_node "
                    + "WHERE assembly_version_id = ? ORDER BY ordinal", a.get("version_id"));
            var caps = new ArrayList<String>();
            Integer cost = nodes.isEmpty() ? null : 0;
            for (var n : nodes) {
                if (n.get("capability_ref") != null && !caps.contains(String.valueOf(n.get("capability_ref")))) {
                    caps.add(String.valueOf(n.get("capability_ref")));
                }
                if (n.get("interaction_cost") instanceof Number c) {
                    cost += c.intValue();
                }
            }
            out.add(new Option(new DesignAlternatives.NewAlternative(version.getName() + " — the journey as drawn",
                    "The journey " + asm + " v" + a.get("version") + (a.get("intent") == null ? ""
                            : " (" + a.get("intent") + ")") + (confirmedPatterns.isEmpty() ? ""
                            : ", running through " + String.join(", ", confirmedPatterns)) + ".",
                    "ASSEMBLY", asm + " v" + a.get("version"), outcomeOf(primary), null,
                    primary == null ? null : primary.ref(), restsOn,
                    needs(nodes.isEmpty() ? version.getCapabilityRefs() : caps), causes(primary),
                    level(a.get("classification"))), own, Set.of(), nodes.isEmpty() ? null : nodes.size(), cost,
                    confirmedPatterns));
        }

        // 2. Each confirmed solution for the experience or one of its pains.
        var painRefs = pains.stream().map(PainInForce::ref).toArray(String[]::new);
        // Its title, summary and how it removes the pain become the alternative's words: their classification goes too.
        for (var s : jdbc.queryForList("SELECT DISTINCT ON (s.public_id) s.public_id, sv.title, sv.summary, "
                + "sv.classification, "
                + "sv.how_it_removes_the_pain, sv.pain_ref, sv.steps, sv.capability_refs, sv.transaction_pattern_refs, "
                + "sv.expected_outcome, sv.proposed_for FROM solution s JOIN solution_version sv ON sv.solution_id = s.id "
                + "WHERE sv.state = 'CONFIRMED' AND s.archived_at IS NULL AND (sv.experience_ref = ? OR sv.pain_ref = ANY(?)) "
                + "ORDER BY s.public_id, sv.version DESC", experience.getPublicId(), painRefs)) {
            var sol = String.valueOf(s.get("public_id"));
            var patterns = array(s.get("transaction_pattern_refs"));
            var restsOn = new ArrayList<String>();
            restsOn.add(sol);
            restsOn.addAll(patterns);
            var own = new LinkedHashSet<String>();
            var steps = array(s.get("steps"));
            if (!steps.isEmpty()) {
                own.add("journey");
            }
            if (s.get("proposed_for") != null) {
                own.add("personas");
            }
            if (patterns.stream().anyMatch(confirmedPatterns::contains) || confirmed(patterns)) {
                own.addAll(PATTERN_FACETS);
            }
            var painRef = String.valueOf(s.get("pain_ref"));
            var pain = painOf(painRef, pains);
            out.add(new Option(new DesignAlternatives.NewAlternative(String.valueOf(s.get("title")),
                    s.get("summary") + " " + s.get("how_it_removes_the_pain"), "SOLUTION", sol, outcomeOf(pain),
                    s.get("expected_outcome") == null ? null : String.valueOf(s.get("expected_outcome")), painRef,
                    restsOn, needs(array(s.get("capability_refs"))), causes(pain), level(s.get("classification"))), own,
                    Set.of(), steps.isEmpty() ? null : steps.size(), null, patterns));
        }

        // 3. Each alternative explanation Helix offered of a pain behind it (V154): a design that answers it.
        var register = suggestions.getIfAvailable();
        if (register != null) {
            var seen = new LinkedHashMap<String, HelixSuggestionView>();
            register.list(new HelixSuggestionRegister.Filter(null, experience.getPublicId(), SuggestionKind.ALTERNATIVE,
                    null, 50), ManufacturingEngine.system()).forEach(s -> seen.putIfAbsent(s.ref(), s));
            for (var area : version.getDomainCodes()) {
                register.list(new HelixSuggestionRegister.Filter(area, null, SuggestionKind.ALTERNATIVE, null, 50),
                        ManufacturingEngine.system()).forEach(s -> seen.putIfAbsent(s.ref(), s));
            }
            for (var s : seen.values()) {
                var about = s.detail().get("aboutPain") == null ? null : String.valueOf(s.detail().get("aboutPain"));
                var forThis = experience.getPublicId().equals(s.experienceRef())
                        || (about != null && pains.stream().anyMatch(p -> p.ref().equals(about)));
                if (!forThis || s.declinedBy() > s.affirmedBy()) {
                    continue;
                }
                var pain = painOf(about, pains);
                var causedBy = new ArrayList<String>();
                causedBy.add(s.ref());
                causedBy.addAll(causes(pain));
                out.add(new Option(new DesignAlternatives.NewAlternative("Answer another explanation: "
                        + clip(s.text(), 120), "Helix (an outside agent, its view at 0.5) offers another explanation of "
                        + (about == null ? "the pain" : about) + ": " + s.text() + " A design that answers it would "
                        + "rest on that explanation, which is not on the record in anyone's words yet.",
                        "HELIX_ALTERNATIVE", s.ref(), outcomeOf(pain), null,
                        about == null && primary != null ? primary.ref() : about, List.of(s.ref()), List.of(),
                        causedBy, s.classification()), Set.of(), Set.of("pain"), null, null, List.of()));
            }
        }
        return out;
    }

    // ── the comparison ────────────────────────────────────────────────────

    /** A GAP- of the experience for a capability: its state, and whether it was resolved on a capability still live. */
    record FiledGap(String ref, String state, boolean resolvedLive) {
    }

    /** A constitutional requirement of the experience, with the facets it expects (a vision statement's). */
    record Touched(String tag, boolean met, List<String> expects) {
    }

    /** What every option of the experience shares: the facets the experience covers, the requirements, the GAP-s. */
    record Context(Set<String> covered, List<Touched> constitutional, Map<String, FiledGap> gaps) {
    }

    private Context context(Experience experience, ExperienceVersion version,
                            ExperienceJourneyService.Journey journey) {
        var covered = new LinkedHashSet<String>();
        if (journey.readiness() != null) {
            journey.readiness().facets().stream().filter(f -> "COVERED".equals(f.status()))
                    .forEach(f -> covered.add(f.code()));
        }
        var unmet = new LinkedHashSet<String>();
        var needs = requirements.getIfAvailable();
        if (needs != null) {
            needs.unmet(experience.getPublicId(), version).forEach(u -> unmet.add(String.valueOf(
                    u.requirement().get("tag"))));
        }
        var touched = new ArrayList<Touched>();
        for (var code : version.getPrincipleCodes() == null ? List.<String>of() : version.getPrincipleCodes()) {
            var tag = "principle:" + code;
            touched.add(new Touched(tag, !unmet.contains(tag), List.of()));
        }
        var reader = vision.getIfAvailable();
        if (reader != null) {
            for (var s : reader.confirmedApplyingTo(version.getDomainCodes())) {
                touched.add(new Touched(s.tag(), !unmet.contains(s.tag()),
                        s.expectsFacets() == null ? List.of() : List.copyOf(s.expectsFacets())));
            }
        }
        // C-1: each GAP- of the experience by capability, the most settled first: resolved, accepted, open.
        var gaps = new LinkedHashMap<String, FiledGap>();
        jdbc.query("SELECT g.capability_ref, g.public_id, g.state, (g.state = 'RESOLVED' AND c.state IS NOT NULL "
                        + "AND c.state <> 'RETIRED') AS resolved_live FROM capability_gap g "
                        + "LEFT JOIN capability_reference c ON c.id = g.resolved_capability_id WHERE g.experience_id = ? "
                        + "AND g.state IN ('OPEN', 'ACCEPTED', 'RESOLVED') ORDER BY CASE g.state WHEN 'RESOLVED' THEN 0 "
                        + "WHEN 'ACCEPTED' THEN 1 ELSE 2 END, g.public_id",
                rs -> {
                    gaps.putIfAbsent(rs.getString(1), new FiledGap(rs.getString(2), rs.getString(3),
                            rs.getBoolean(4)));
                }, experience.getId());
        return new Context(covered, touched, gaps);
    }

    private DesignAlternatives.NewComparison comparison(Option o, PainInForce pain, ExperienceVersion version,
                                                        Context context, DesignAlternatives.Comparison before) {
        var basis = o.alternative().basis();
        var assessed = DesignAlternatives.capabilitiesAssessed(basis);
        var caps = o.alternative().capabilities() == null ? List.<DesignAlternatives.Capability>of()
                : o.alternative().capabilities();

        // C-1: what it needs that is not available is a gap, a promise or missing; never counted as available.
        var gaps = new ArrayList<DesignAlternatives.Gap>();
        var promises = new ArrayList<String>();
        var allSettled = true;
        for (var c : caps) {
            if (c.registered()) {
                continue;
            }
            var filed = context.gaps().get(c.ref());
            if (filed != null && filed.resolvedLive()) {
                continue; // a person resolved its GAP- with a capability that stands
            }
            var accepted = filed != null && "ACCEPTED".equals(filed.state());
            var announced = CapabilityStandings.Status.BUILDER_ANNOUNCED.name().equals(c.status());
            var kind = accepted || announced ? DesignAlternatives.PROMISED : DesignAlternatives.MISSING;
            gaps.add(new DesignAlternatives.Gap(c.ref(), filed == null ? null : filed.ref(), kind, c.status()));
            if (accepted) {
                promises.add(filed.ref() + " (" + c.ref() + ")");
            } else {
                allSettled = false;
                if (announced) {
                    promises.add(c.ref() + " (announced by a builder, no GAP- accepted)");
                }
            }
        }

        // C-6: the facets a design decides are covered only by what this option brings.
        var covered = new LinkedHashSet<String>();
        context.covered().stream().filter(f -> !DESIGN_FACETS.contains(f)).forEach(covered::add);
        covered.addAll(o.ownFacets());
        if (assessed && !caps.isEmpty() && allSettled) {
            covered.add("capabilities");
        }
        covered.removeAll(o.openFacets());
        var open = new ArrayList<String>();
        var coveredInOrder = new ArrayList<String>();
        for (var f : ExperienceFacets.ALL) {
            if (covered.contains(f.code())) {
                coveredInOrder.add(f.code());
            } else {
                open.add(f.code());
            }
        }
        var requirementsTouched = context.constitutional().stream()
                .map(t -> new DesignAlternatives.Requirement(t.tag(), t.met(),
                        t.expects().stream().filter(open::contains).toList()))
                .toList();

        var link = pain == null || pain.version() == null ? null : outcomes.confirmedFor(pain.ref(), pain.version());
        var dimensions = new DesignAlternatives.Dimensions(friction(o), new DesignAlternatives.Complexity(
                assessed ? caps.size() : null, assessed ? gaps.size() : null, assessed ? promises.size() : null,
                assessed ? null : DesignAlternatives.NOT_ASSESSED + ": it names no capability (a Helix alternative "
                        + "is an explanation of the pain, not yet a design)"),
                new DesignAlternatives.Uncertainty(open.size(), promises.size(), List.copyOf(promises),
                        assessed ? null : "what it would need is " + DesignAlternatives.NOT_ASSESSED),
                link == null ? new DesignAlternatives.OutcomeFit(null, null, DesignAlternatives.NOT_ASSESSED + ": "
                        + (pain == null || pain.version() == null ? "it answers no confirmed pain version"
                        : "no confirmed outcome is linked to " + pain.ref() + "@" + pain.version()))
                        : new DesignAlternatives.OutcomeFit(link.outcomeRef(), link.ref(), null),
                pain == null ? null : new DesignAlternatives.PrimaryPain(pain.ref(), pain.version(),
                        pain.ruling() == null ? DesignAlternatives.NO_CORE_RULING : DesignAlternatives.CORE_RULING,
                        pain.ruling()));

        var summary = new StringBuilder();
        summary.append(pain == null || pain.version() == null ? "Answers no confirmed pain version"
                : "Answers " + pain.ref() + " v" + pain.version());
        if (pain != null) {
            summary.append(pain.ruling() == null ? " (no core ruling)" : " (ruled core, " + pain.ruling() + ")");
        }
        if (before != null && before.painVersion() != null && pain != null && pain.version() != null
                && !Objects.equals(before.painVersion(), pain.version())) {
            summary.append(" (compared before against v").append(before.painVersion()).append(")");
        }
        summary.append("; covers ").append(coveredInOrder.size()).append(" of ").append(ExperienceFacets.ALL.size())
                .append(" facets").append(open.isEmpty() ? "" : ", leaves open " + String.join(", ", open));
        if (!assessed) {
            summary.append("; its capabilities are not yet assessed");
        } else {
            var missing = gaps.stream().filter(g -> DesignAlternatives.MISSING.equals(g.kind())).count();
            summary.append("; ").append(gaps.isEmpty() ? "creates no capability gap"
                    : "would need " + gaps.size() + " capability gap(s)" + " (" + (gaps.size() - missing)
                    + " promised, " + missing + " missing)");
            if (!promises.isEmpty()) {
                summary.append("; rests on promise(s), not available capabilities: ")
                        .append(String.join(", ", promises));
            }
        }
        var unmet = requirementsTouched.stream().filter(r -> !r.met()).count();
        var leftOpen = requirementsTouched.stream().filter(r -> !r.leavesOpen().isEmpty()).count();
        summary.append("; touches ").append(requirementsTouched.size()).append(" constitutional requirement(s)")
                .append(unmet == 0 ? "" : ", " + unmet + " without confirmed evidence")
                .append(leftOpen == 0 ? "" : ", " + leftOpen + " whose expected facets it leaves open").append('.');
        var causedBy = new ArrayList<>(o.alternative().causedBy());
        if (pain != null && !causedBy.contains(pain.ref())) {
            causedBy.add(pain.ref());
        }
        if (pain != null && pain.ruling() != null && !causedBy.contains(pain.ruling())) {
            causedBy.add(pain.ruling());
        }
        return new DesignAlternatives.NewComparison(pain == null ? null : pain.ref(),
                pain == null ? null : pain.version(), version.getVersion(), List.copyOf(coveredInOrder), open, gaps,
                requirementsTouched, summary.toString(), causedBy, assessed, dimensions);
    }

    /** C-7: steps, parties and deliberate actions, each from the option's own record or "not assessed". */
    private DesignAlternatives.Friction friction(Option o) {
        var parties = parties(o.patterns());
        var notes = new ArrayList<String>();
        if (o.steps() == null) {
            notes.add("steps " + DesignAlternatives.NOT_ASSESSED + ": its record names none");
        }
        if (parties == null) {
            notes.add("parties " + DesignAlternatives.NOT_ASSESSED + ": no confirmed transaction pattern names them");
        }
        if (o.interactionCost() == null) {
            notes.add("deliberate actions " + DesignAlternatives.NOT_ASSESSED + ": no journey step carries a cost");
        }
        return new DesignAlternatives.Friction(o.steps(), parties, o.interactionCost(),
                notes.isEmpty() ? null : String.join("; ", notes));
    }

    /** The distinct parties of the option's confirmed transaction patterns; null when none is confirmed. */
    private Integer parties(List<String> patterns) {
        if (patterns == null || patterns.isEmpty()) {
            return null;
        }
        var n = jdbc.queryForObject("SELECT count(DISTINCT lower(p->>'role')) FROM transaction_pattern t "
                + "JOIN transaction_pattern_version tv ON tv.pattern_id = t.id "
                + "CROSS JOIN LATERAL jsonb_array_elements(tv.parties) p WHERE tv.state = 'CONFIRMED' "
                + "AND t.public_id = ANY(?)", Long.class, (Object) patterns.toArray(String[]::new));
        return n == null || n == 0 ? null : n.intValue();
    }

    // ── the record ────────────────────────────────────────────────────────

    /**
     * The pains behind the experience — those its version was composed from, and those confirmed to be felt in it or
     * removed by it — each with the version in force; C-9: the one a person ruled core (a live PCR-, core) first,
     * then the ones with a confirmed version, then by id.
     */
    List<PainInForce> pains(Experience experience, ExperienceVersion version) {
        var carried = version.getRecordRefs().toArray(String[]::new);
        return jdbc.query("SELECT * FROM (SELECT p.public_id, (SELECT pv.version FROM pain_version pv WHERE pv.pain_id = p.id "
                        + "AND pv.state = 'CONFIRMED' ORDER BY pv.version DESC LIMIT 1) AS version, "
                        + "(SELECT pv.statement FROM pain_version pv WHERE pv.pain_id = p.id "
                        + "ORDER BY CASE pv.state WHEN 'CONFIRMED' THEN 0 ELSE 1 END, pv.version DESC LIMIT 1) AS statement, "
                        + "(SELECT r.public_id FROM pain_core_ruling r WHERE r.pain_id = p.id AND r.superseded_at IS NULL "
                        + "AND r.core LIMIT 1) AS ruling "
                        + "FROM pain p WHERE p.archived_at IS NULL AND p.merged_into IS NULL AND (p.public_id = ANY(?) "
                        + "OR EXISTS (SELECT 1 FROM pain_relationship r WHERE r.pain_id = p.id AND r.experience_id = ? "
                        + "AND r.state = 'CONFIRMED'))) x ORDER BY x.ruling IS NULL, x.version IS NULL, x.public_id",
                (rs, i) -> new PainInForce(rs.getString(1), rs.getObject(2) == null ? null : rs.getLong(2),
                        rs.getString(3), rs.getString(4)), carried, experience.getId());
    }

    private static PainInForce painOf(String ref, List<PainInForce> pains) {
        if (ref == null) {
            return pains.isEmpty() ? null : pains.getFirst();
        }
        return pains.stream().filter(p -> p.ref().equals(ref)).findFirst()
                .orElse(new PainInForce(ref, null, null));
    }

    /** A pain's version in force is cited as the pain's id: the comparison row carries the version itself. */
    private List<String> causes(PainInForce pain) {
        var out = new ArrayList<String>();
        if (pain != null && pain.version() != null) {
            out.add(pain.ref());
            var link = outcomes.confirmedFor(pain.ref(), pain.version());
            if (link != null) {
                out.add(link.outcomeRef());
            }
        }
        return out;
    }

    /** C-5: the outcome a confirmed link says relieves the pain as worded now; null when none is confirmed. */
    private String outcomeOf(PainInForce pain) {
        if (pain == null || pain.version() == null) {
            return null;
        }
        var link = outcomes.confirmedFor(pain.ref(), pain.version());
        return link == null ? null : link.outcomeRef();
    }

    /**
     * C-1: each capability with how ISC's register stands on it. Available ({@code registered}) only when a person of
     * ISC confirmed it and it is not retired; a row only proposed or announced, a retired row, a declared gap or an
     * unknown reference is not, whatever the register holds. Aliases resolve as everywhere else.
     */
    private List<DesignAlternatives.Capability> needs(List<String> refs) {
        var out = new ArrayList<DesignAlternatives.Capability>();
        for (var r : refs == null ? List.<String>of() : refs) {
            if (r != null && !r.isBlank()) {
                var status = standings.of(r.strip()).status();
                out.add(new DesignAlternatives.Capability(r, status.guaranteed(), status.name()));
            }
        }
        return out;
    }

    private boolean confirmed(List<String> patterns) {
        if (patterns.isEmpty()) {
            return false;
        }
        var n = jdbc.queryForObject("SELECT count(DISTINCT t.public_id) FROM transaction_pattern t "
                + "JOIN transaction_pattern_version tv ON tv.pattern_id = t.id WHERE tv.state = 'CONFIRMED' "
                + "AND t.public_id = ANY(?)", Long.class, (Object) patterns.toArray(String[]::new));
        return n != null && n > 0;
    }

    private static List<String> array(Object value) {
        try {
            if (value instanceof Array a) {
                var out = new ArrayList<String>();
                for (var o : (Object[]) a.getArray()) {
                    if (o != null && !String.valueOf(o).isBlank()) {
                        out.add(String.valueOf(o));
                    }
                }
                return out;
            }
        } catch (SQLException unreadable) {
            return List.of();
        }
        return List.of();
    }

    /** A source's classification as the row holds it; null when it holds none. */
    private static com.isc.edrak.common.Classification level(Object value) {
        return value == null ? null : com.isc.edrak.common.Classification.valueOf(String.valueOf(value));
    }

    private static String clip(String s, int most) {
        if (s == null) {
            return "";
        }
        var flat = s.strip().replaceAll("\\s+", " ");
        return flat.length() <= most ? flat : flat.substring(0, most - 1) + "…";
    }
}
