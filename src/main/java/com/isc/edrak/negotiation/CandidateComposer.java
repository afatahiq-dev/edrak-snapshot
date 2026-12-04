package com.isc.edrak.negotiation;

import com.isc.edrak.capabilitycontext.CapabilityStandings;
import com.isc.edrak.enrichment.EnrichmentDispatcher;
import com.isc.edrak.enrichment.EnrichmentKind;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.pain.PainVersion;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.solution.SolutionRegister;
import com.isc.edrak.solution.SolutionVersion;
import com.isc.edrak.transaction.BusinessServiceVersion;
import com.isc.edrak.transaction.ServiceRegister;
import com.isc.edrak.transaction.TransactionOrigin;
import com.isc.edrak.transaction.TransactionPatternRegister;
import com.isc.edrak.transaction.TransactionPatternVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * EdrakQi composes a candidate experience from a confirmed pain (fix 4,
 * ADR-074): "EdrakQi composes candidate experiences from pains, Helix results,
 * patterns and facets … Facets fill the assembly instead of only gating it.
 * Helix runs to fill gaps rather than only reacting."
 *
 * <p>Deterministic, and from the record alone — no model is called:
 * <ul>
 *   <li><strong>What it is made of.</strong> The solutions proposed against
 *       the pain (CONFIRMED first, PROPOSED after, as the solution register
 *       recalls them), the services and transaction patterns they name and
 *       the experience is linked to, the transaction patterns that name any
 *       of those services (ADR-087: Nawaar's patterns are filed against a
 *       service), and the capabilities the solutions, the
 *       services and the experience rest on. A reference the caller cannot
 *       read, or that is no longer live, is left out: every id in a draft
 *       existed when it was composed.</li>
 *   <li><strong>Each facet filled.</strong> Every ECD-001 facet, in order, gets
 *       the refs that stand behind it and a text composed from them: the pain
 *       from its statement; the outcome from the solutions' expected outcomes;
 *       whom it serves from whom the pain is felt by, whom the solutions are
 *       proposed for and the patterns' parties; the journey from the solutions'
 *       steps (the patterns' steps when no solution has any); capabilities from
 *       their refs, each said with its standing in ISC's register (only a
 *       confirmed one reads as "built on"; a promised one reads as promised,
 *       and keeps the facet PARTIAL: ADR-103 amendment 2, P4); the business model from the patterns' exchanges; money from
 *       their money flow and settlement; trust and disputes from their rules;
 *       who bears each cost from their risk carriers. When an experience is
 *       named, its own readiness (ExperienceJourneyService) adds what covers
 *       each facet there — its assembly, its principles, the knowledge and
 *       decisions filed against a facet — so a facet the review page reads
 *       COVERED is never MISSING here.</li>
 *   <li><strong>Grades.</strong> COVERED when everything that fills it is
 *       confirmed (or the experience's readiness reads it COVERED), PARTIAL when
 *       something proposed fills it, MISSING when nothing does — and then its
 *       text is null and its code is listed in {@code missingFacets}, in
 *       ECD-001's order.</li>
 *   <li><strong>Helix fills the gaps.</strong> For a MISSING facet Helix can
 *       answer (how value changes hands, similar experiences, the practice and
 *       law around it), EdrakQi asks — once per experience version and kind,
 *       under the automatic switch, the ceiling and the hourly allowance — and
 *       records the {@code ENR-} in {@code externalRefs}. Helix is asked about
 *       an experience, so a draft for a pain alone asks nothing. Its answers
 *       arrive as they always do, PROPOSED at 0.5, and a later composition
 *       picks them up as patterns linked to the experience.</li>
 * </ul>
 *
 * <p>Why here and not in {@code assembly/}: an assembly (ASM-, EAL) is the
 * governed flow of one experience — its steps, states and capabilities as a
 * graph — and a draft is the input of a negotiation, composed across
 * registers. The composer reads the assembly (through the experience's
 * readiness) rather than writing one; what the agents agree to becomes a
 * proposed experience version, and its assembly is drawn from there.
 *
 * <p>A draft is a proposal, not a decision (ADR-004, EOC-001): composing
 * writes nothing but an audit row and, when a gap is asked about, Helix's
 * request.
 */
@Service
public class CandidateComposer {

    private static final Logger log = LoggerFactory.getLogger(CandidateComposer.class);

    public static final String COVERED = "COVERED";
    public static final String PARTIAL = "PARTIAL";
    public static final String MISSING = "MISSING";

    static final String OBJECT = "CANDIDATE_DRAFT";
    static final String ACTION_COMPOSED = "CANDIDATE_COMPOSED";

    /** How long a composition waits for the intake actor to decide its gaps; Helix itself is never waited on. */
    static final Duration GAP_PATIENCE = Duration.ofSeconds(3);

    /** What Helix is asked when a facet is missing: the kind that can answer it. */
    static final Map<String, EnrichmentKind> HELIX_ANSWERS = Map.ofEntries(
            Map.entry("outcome", EnrichmentKind.SIMILAR_EXPERIENCES),
            Map.entry("personas", EnrichmentKind.SIMILAR_EXPERIENCES),
            Map.entry("journey", EnrichmentKind.SIMILAR_EXPERIENCES),
            Map.entry("business-model", EnrichmentKind.TRANSACTION_PATTERNS),
            Map.entry("money-flow", EnrichmentKind.TRANSACTION_PATTERNS),
            Map.entry("trust", EnrichmentKind.TRANSACTION_PATTERNS),
            Map.entry("dispute", EnrichmentKind.TRANSACTION_PATTERNS),
            Map.entry("cost-owners", EnrichmentKind.TRANSACTION_PATTERNS),
            Map.entry("data-consent", EnrichmentKind.KNOWLEDGE),
            Map.entry("operations", EnrichmentKind.KNOWLEDGE),
            Map.entry("feedback", EnrichmentKind.KNOWLEDGE),
            Map.entry("boundaries", EnrichmentKind.KNOWLEDGE),
            Map.entry("compliance", EnrichmentKind.KNOWLEDGE));

    /** A Helix request's statuses whose suggestions stand or will: the ones a draft cites. */
    private static final Set<String> ASKED = Set.of("PENDING", "RUNNING", "ANSWERED");

    private static final int TITLE_CHARS = 80;

    private final PainRegister pains;
    private final SolutionRegister solutions;
    private final ServiceRegister services;
    private final TransactionPatternRegister patterns;
    private final ExperienceLifecycleService experiences;
    private final ExperienceVersionRepository experienceVersions;
    private final ExperienceJourneyService journeys;
    private final EnrichmentDispatcher helix;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate detached;

    public CandidateComposer(PainRegister pains, SolutionRegister solutions, ServiceRegister services,
                             TransactionPatternRegister patterns, ExperienceLifecycleService experiences,
                             ExperienceVersionRepository experienceVersions, ExperienceJourneyService journeys,
                             EnrichmentDispatcher helix, AuditService audit, PlatformTransactionManager transactions) {
        this.pains = pains;
        this.solutions = solutions;
        this.services = services;
        this.patterns = patterns;
        this.experiences = experiences;
        this.experienceVersions = experienceVersions;
        this.journeys = journeys;
        this.helix = helix;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
        // Composition reads many registers, each in a transaction of its own, and tolerates a reference that is
        // not readable. Run inside a caller's transaction, one such refusal would mark the caller's transaction
        // rollback-only; run after a commit, the reads would join a transaction that already ended. So the
        // caller's transaction, if any, is suspended while EdrakQi composes.
        this.detached = new TransactionTemplate(transactions);
        this.detached.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    /**
     * Composes the draft for a confirmed pain and, optionally, the experience
     * it remedies or extends. Reads as {@code caller}: what they may not read
     * is not in it.
     *
     * <p>Runs outside the caller's transaction (see the constructor): what it
     * reads is what is committed.
     *
     * @throws RefusedException the pain has no confirmed version ({@code PAIN_NOT_CONFIRMED}, 409)
     */
    public CandidateDraft compose(String painRef, String experienceRef, CallerIdentity caller) {
        return detached.execute(status -> composeNow(painRef, experienceRef, caller));
    }

    private CandidateDraft composeNow(String painRef, String experienceRef, CallerIdentity caller) {
        if (painRef == null || painRef.isBlank()) {
            throw new IllegalArgumentException("A draft is composed from a pain: name its PAIN-.");
        }
        var pain = pains.require(painRef.strip(), caller);
        if (pain.getState() != LifecycleState.CONFIRMED) {
            throw new RefusedException("PAIN_NOT_CONFIRMED", 409, pain.getPain().getPublicId() + " is "
                    + pain.getState().name().toLowerCase() + ": EdrakQi composes only from a pain a person confirmed.",
                    "Confirm the pain first, on \"What needs you\".");
        }
        var experience = experienceRef == null || experienceRef.isBlank() ? null : experienceOf(experienceRef, caller);
        var draft = assemble(pain, experience, caller);
        var gaps = gapsAsked(draft, experience);
        if (!gaps.isEmpty()) {
            var external = new ArrayList<>(draft.externalRefs());
            gaps.stream().filter(r -> !external.contains(r)).forEach(external::add);
            draft = new CandidateDraft(draft.painRef(), draft.experienceRef(), draft.title(), draft.summary(),
                    draft.solutionRefs(), draft.serviceRefs(), draft.transactionPatternRefs(), draft.capabilityRefs(),
                    draft.facets(), draft.missingFacets(), external, draft.evidenceRefs());
        }
        recordComposed(draft, gaps, caller);
        return draft;
    }

    // ── the experience, as its journey reads it ──────────────────────────────

    /** The experience a draft extends: the version its journey reads, and that journey's readiness. */
    record ExperienceRead(String publicId, java.util.UUID experienceId, ExperienceVersion version,
                          ExperienceJourneyService.Readiness readiness) {
    }

    private ExperienceRead experienceOf(String reference, CallerIdentity caller) {
        var journey = journeys.journeyAsRecorded(reference.strip(), caller);
        var e = experiences.require(journey.publicId());
        var version = experienceVersions.findByExperienceIdAndVersion(e.getId(), journey.version())
                .orElseThrow(() -> new com.isc.edrak.experience.ExperienceNotFoundException(reference));
        return new ExperienceRead(journey.publicId(), e.getId(), version, journey.readiness());
    }

    // ── assembling the draft ─────────────────────────────────────────────────

    /** What fills one facet: the refs, the lines of its text, and whether every one is confirmed. */
    private static final class Fill {
        final LinkedHashSet<String> refs = new LinkedHashSet<>();
        final List<String> lines = new ArrayList<>();
        boolean confirmed = true;

        void add(String ref, String line, boolean isConfirmed) {
            if (line == null || line.isBlank()) {
                return;
            }
            if (ref != null) {
                refs.add(ref);
            }
            if (!lines.contains(line.strip())) {
                lines.add(line.strip());
            }
            confirmed &= isConfirmed;
        }

        boolean empty() {
            return lines.isEmpty();
        }
    }

    CandidateDraft assemble(PainVersion pain, ExperienceRead experience, CallerIdentity caller) {
        var painRef = pain.getPain().getPublicId();
        var experienceRef = experience == null ? null : experience.publicId();

        var sols = solutions.recall(new SolutionRegister.Filter(painRef, null, null, null), caller);
        var serviceRefs = new LinkedHashSet<String>();
        var patternRefs = new LinkedHashSet<String>();
        var capabilityRefs = new LinkedHashSet<String>();
        for (var s : sols) {
            serviceRefs.addAll(nz(s.getServiceRefs()));
            patternRefs.addAll(nz(s.getTransactionPatternRefs()));
            capabilityRefs.addAll(nz(s.getCapabilityRefs()));
        }
        if (experience != null) {
            for (var svc : services.recall(new ServiceRegister.Filter(null, experienceRef, null, null, null), caller)) {
                serviceRefs.add(svc.getService().getPublicId());
            }
            for (var txp : patterns.recall(new TransactionPatternRegister.Filter(null, experienceRef, null, null, null),
                    caller)) {
                patternRefs.add(txp.getPattern().getPublicId());
            }
        }
        // ADR-087 (audit finding 10): the patterns Nawaar brings with the experts name a service, not always the
        // experience or a solution. A pattern that names a service the draft is made of is how value changes hands
        // in it.
        for (var serviceRef : List.copyOf(serviceRefs)) {
            for (var txp : patterns.recall(new TransactionPatternRegister.Filter(null, null, serviceRef, null, null),
                    caller)) {
                patternRefs.add(txp.getPattern().getPublicId());
            }
        }
        var svcs = new ArrayList<BusinessServiceVersion>();
        for (var ref : serviceRefs) {
            readable(() -> services.require(ref, caller)).ifPresent(svcs::add);
        }
        var txps = new ArrayList<TransactionPatternVersion>();
        for (var ref : patternRefs) {
            readable(() -> patterns.require(ref, caller)).ifPresent(txps::add);
        }
        svcs.forEach(v -> capabilityRefs.addAll(nz(v.getCapabilityRefs())));
        if (experience != null) {
            capabilityRefs.addAll(nz(experience.version().getCapabilityRefs()));
        }
        // ADR-086: what the draft becomes is confirmed only on references the register holds or declared gaps. A
        // reference in someone's own words is written as its declared gap, gap.<slug>, and its wording kept on the
        // capabilities facet, so an agreed negotiation never yields a version nobody can confirm.
        var rewritten = Map.<String, String>of();
        var standings = capabilityStandings == null ? null : capabilityStandings.getIfAvailable();
        if (standings != null) {
            var resolvable = standings.resolvable(capabilityRefs);
            capabilityRefs.clear();
            capabilityRefs.addAll(resolvable.refs());
            rewritten = resolvable.rewritten();
        }

        var external = new LinkedHashSet<String>();
        for (var t : txps) {
            if (t.getOrigin() == TransactionOrigin.EXTERNAL_AGENT && t.getExternalRef() != null) {
                external.add(t.getExternalRef());
            }
        }
        for (var s : sols) {
            if (s.getExternalRef() != null) {
                external.add(s.getExternalRef());
            }
        }

        var facets = new ArrayList<CandidateDraft.FacetPart>();
        var missing = new ArrayList<String>();
        var evidence = new LinkedHashSet<String>();
        var coverage = new LinkedHashMap<String, ExperienceJourneyService.FacetCoverage>();
        if (experience != null && experience.readiness() != null) {
            experience.readiness().facets().forEach(fc -> coverage.put(fc.code(), fc));
        }
        for (var facet : ExperienceFacets.ALL) {
            var fill = fill(facet, pain, sols, txps, capabilityRefs, experience);
            var covered = coverage.get(facet.code());
            if (covered != null && !facet.structural()) {
                // Knowledge and decisions filed against the facet for this experience.
                for (var item : covered.evidence()) {
                    fill.add(item.id(), item.id() + ": " + item.title(), "CONFIRMED".equals(item.state()));
                    evidence.add(item.id());
                }
            }
            String status;
            if (covered != null && COVERED.equals(covered.status())) {
                status = COVERED;
                covered.evidence().forEach(i -> fill.refs.add(i.id()));
            } else if (!fill.empty()) {
                status = fill.confirmed ? COVERED : PARTIAL;
            } else if (covered != null && !MISSING.equals(covered.status())) {
                status = PARTIAL;
            } else {
                status = MISSING;
            }
            if (COVERED.equals(status) && "capabilities".equals(facet.code()) && standings != null
                    && capabilityRefs.stream().anyMatch(c -> !standings.of(c).status().guaranteed())) {
                // P4: the experience's own readiness may read the facet covered, but the draft also rests on what is
                // only promised or not built; a facet resting on a promise is not covered.
                status = PARTIAL;
            }
            if (covered != null && !COVERED.equals(status) && fill.empty()) {
                covered.evidence().forEach(i -> fill.add(i.id(), i.id() + ": " + i.title(), false));
            }
            if (MISSING.equals(status)) {
                missing.add(facet.code());
                facets.add(new CandidateDraft.FacetPart(facet.code(), MISSING, List.of(), null));
            } else {
                facets.add(new CandidateDraft.FacetPart(facet.code(), status, List.copyOf(fill.refs),
                        fill.lines.isEmpty() ? null : String.join("\n", fill.lines)));
            }
        }
        if (!rewritten.isEmpty()) {
            for (var i = 0; i < facets.size(); i++) {
                var part = facets.get(i);
                if ("capabilities".equals(part.code())) {
                    facets.set(i, new CandidateDraft.FacetPart(part.code(), part.status(), part.refs(),
                            (part.text() == null ? "" : part.text() + "\n") + gapsWritten(rewritten)));
                }
            }
        }
        // Evidence is what is cited beside the objects the draft is made of.
        var madeOf = new LinkedHashSet<String>();
        madeOf.add(painRef);
        if (experienceRef != null) {
            madeOf.add(experienceRef);
        }
        sols.forEach(s -> madeOf.add(s.getSolution().getPublicId()));
        madeOf.addAll(serviceRefs);
        madeOf.addAll(patternRefs);
        madeOf.addAll(capabilityRefs);
        evidence.removeAll(madeOf);
        evidence.removeAll(external);

        var first = sols.isEmpty() ? null : sols.getFirst();
        var title = experience != null ? experience.version().getName()
                : first != null ? first.getTitle()
                : "Removing: " + abbreviate(pain.getStatement());
        var summary = first != null ? first.getSummary()
                : experience != null && experience.version().getIntent() != null ? experience.version().getIntent()
                : pain.getStatement();
        return new CandidateDraft(painRef, experienceRef, title, summary,
                sols.stream().map(s -> s.getSolution().getPublicId()).toList(),
                svcs.stream().map(v -> v.getService().getPublicId()).toList(),
                txps.stream().map(v -> v.getPattern().getPublicId()).toList(),
                List.copyOf(capabilityRefs), facets, missing, List.copyOf(external), List.copyOf(evidence));
    }

    /** ADR-086: how each capability reference stands in ISC's register. Optional, so composing stands without it. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitycontext.CapabilityStandings>
            capabilityStandings;

    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityStandings(
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitycontext.CapabilityStandings> standings) {
        this.capabilityStandings = standings;
    }

    /**
     * The capabilities facet's lines, one per standing, in this order: what the draft is built on (a capability ISC
     * confirmed or a builder block a person confirmed), what is only promised (ISC-proposed, builder-announced), the
     * declared gaps, and what the register does not hold or could not be read. A promised capability never reads as
     * delivered (ADR-103 amendment 2, P4; the owner's memo of 10 November 2026).
     *
     * @param statusOf a reference's standing in ISC's register; null when it cannot be told
     */
    static List<String> capabilityLines(java.util.Collection<String> refs,
                                        java.util.function.Function<String, CapabilityStandings.Status> statusOf) {
        var built = new ArrayList<String>();
        var iscPromised = new ArrayList<String>();
        var builderPromised = new ArrayList<String>();
        var gaps = new ArrayList<String>();
        var unverified = new ArrayList<String>();
        for (var ref : refs) {
            var status = statusOf.apply(ref);
            if (status == null) {
                (CapabilityStandings.isGapRef(ref) ? gaps : unverified).add(ref);
                continue;
            }
            switch (status) {
                case ISC_CONFIRMED, BUILDER_CONFIRMED -> built.add(ref);
                case ISC_PROPOSED -> iscPromised.add(ref);
                case BUILDER_ANNOUNCED -> builderPromised.add(ref);
                case GAP -> gaps.add(ref);
                case RETIRED, UNKNOWN -> unverified.add(ref);
            }
        }
        var lines = new ArrayList<String>();
        if (!built.isEmpty()) {
            lines.add("built on " + String.join(", ", built) + " (confirmed in ISC's register)");
        }
        if (!iscPromised.isEmpty()) {
            lines.add("promised, not delivered: " + String.join(", ", iscPromised)
                    + " (ISC capabilities still proposed; no person of ISC has confirmed them)");
        }
        if (!builderPromised.isEmpty()) {
            lines.add("promised, not delivered: " + String.join(", ", builderPromised)
                    + " (builder blocks announced; no person of ISC has confirmed them)");
        }
        if (!gaps.isEmpty()) {
            lines.add("not built: " + String.join(", ", gaps) + " (declared gaps, for ISC to own)");
        }
        if (!unverified.isEmpty()) {
            lines.add("named, not verified against ISC's register: " + String.join(", ", unverified));
        }
        return List.copyOf(lines);
    }

    /** The original wording of each reference written as a declared gap, said on the capabilities facet. */
    static String gapsWritten(Map<String, String> rewritten) {
        var said = new ArrayList<String>();
        rewritten.forEach((was, gap) -> said.add(gap + " for " + com.isc.edrak.common.QuotedData.json(was, 160)));
        return "not in ISC's register, so written as declared gaps for ISC to own: " + String.join("; ", said);
    }

    /** What the record holds for one facet, from the pain, the solutions, the patterns and the experience. */
    private Fill fill(ExperienceFacets.Facet facet, PainVersion pain, List<SolutionVersion> sols,
                      List<TransactionPatternVersion> txps, Set<String> capabilityRefs, ExperienceRead experience) {
        var f = new Fill();
        var painRef = pain.getPain().getPublicId();
        var painConfirmed = pain.getState() == LifecycleState.CONFIRMED;
        var exp = experience == null ? null : experience.version();
        var expConfirmed = exp != null && exp.getState() == LifecycleState.CONFIRMED;
        switch (facet.code()) {
            case "pain" -> f.add(painRef, pain.getStatement()
                    + (pain.getFeltBy() == null || pain.getFeltBy().isBlank() ? "" : " (felt by " + pain.getFeltBy() + ")"),
                    painConfirmed);
            case "outcome" -> {
                for (var s : sols) {
                    if (s.getExpectedOutcome() != null) {
                        f.add(ref(s), ref(s) + ": " + s.getExpectedOutcome(), confirmed(s));
                    }
                }
                if (exp != null && exp.getDesiredHumanOutcome() != null) {
                    f.add(experience.publicId(), experience.publicId() + ": " + exp.getDesiredHumanOutcome()
                            + (exp.getDesiredBusinessOutcome() == null ? "" : "; for ISC: " + exp.getDesiredBusinessOutcome()),
                            expConfirmed);
                }
            }
            case "personas" -> {
                if (pain.getFeltBy() != null && !pain.getFeltBy().isBlank()) {
                    f.add(painRef, "felt by " + pain.getFeltBy(), painConfirmed);
                }
                if (!nz(pain.getPersonaCodes()).isEmpty()) {
                    f.add(painRef, "personas: " + String.join(", ", pain.getPersonaCodes()), painConfirmed);
                }
                for (var s : sols) {
                    if (s.getProposedFor() != null && !s.getProposedFor().isBlank()) {
                        f.add(ref(s), ref(s) + ": proposed for " + s.getProposedFor(), confirmed(s));
                    }
                }
                for (var t : txps) {
                    if (!t.getParties().isEmpty()) {
                        f.add(ref(t), ref(t) + ": parties " + String.join(", ",
                                t.getParties().stream().map(p -> p.role()).toList()), confirmed(t));
                    }
                }
                if (exp != null && !nz(exp.getPersonaCodes()).isEmpty()) {
                    f.add(experience.publicId(), experience.publicId() + ": personas "
                            + String.join(", ", exp.getPersonaCodes()), expConfirmed);
                }
            }
            case "journey" -> {
                var withSteps = sols.stream().filter(s -> !nz(s.getSteps()).isEmpty()).findFirst();
                if (withSteps.isPresent()) {
                    var s = withSteps.get();
                    var steps = s.getSteps();
                    var line = new StringBuilder(ref(s)).append(':');
                    for (var i = 0; i < steps.size(); i++) {
                        line.append(' ').append(i + 1).append(". ").append(steps.get(i)).append(i + 1 < steps.size() ? ";" : "");
                    }
                    f.add(ref(s), line.toString(), confirmed(s));
                } else {
                    for (var t : txps) {
                        if (!t.getSteps().isEmpty()) {
                            f.add(ref(t), ref(t) + ": " + String.join("; ", t.getSteps().stream()
                                    .map(st -> st.order() + ". " + st.actor() + " " + st.action()).toList()), confirmed(t));
                            break;
                        }
                    }
                }
            }
            case "capabilities" -> {
                if (!capabilityRefs.isEmpty()) {
                    // ADR-103 amendment 2, P4: a promise is not a delivery. Each reference is said with its standing
                    // in ISC's register; only one a person stands behind reads as "built on". The facet stays
                    // PARTIAL: whether each block identified itself is the assembly's check.
                    var standings = capabilityStandings == null ? null : capabilityStandings.getIfAvailable();
                    java.util.function.Function<String, CapabilityStandings.Status> statusOf = standings == null
                            ? r -> null : r -> standings.of(r).status();
                    capabilityLines(capabilityRefs, statusOf).forEach(line -> f.add(null, line, false));
                    f.refs.addAll(capabilityRefs);
                }
            }
            case "principles" -> {
                if (exp != null && !nz(exp.getPrincipleCodes()).isEmpty()) {
                    f.add(experience.publicId(), "answers to " + String.join(", ", exp.getPrincipleCodes()), false);
                }
            }
            case "business-model" -> {
                for (var t : txps) {
                    if (!t.getExchanges().isEmpty()) {
                        f.add(ref(t), ref(t) + ": " + String.join("; ", t.getExchanges().stream()
                                .map(x -> x.from() + " gives " + x.to() + " " + x.what()
                                        + (x.when() == null ? "" : " (" + x.when() + ")")).toList()), confirmed(t));
                    }
                }
            }
            case "money-flow" -> {
                for (var t : txps) {
                    var parts = new ArrayList<String>();
                    if (t.getMoneyFlow() != null) {
                        parts.add(t.getMoneyFlow());
                    }
                    if (t.getSettlement() != null) {
                        parts.add("settlement: " + t.getSettlement());
                    }
                    if (!parts.isEmpty()) {
                        f.add(ref(t), ref(t) + ": " + String.join("; ", parts), confirmed(t));
                    }
                }
            }
            case "trust" -> {
                for (var t : txps) {
                    if (!nz(t.getTrustRules()).isEmpty()) {
                        f.add(ref(t), ref(t) + ": " + String.join("; ", t.getTrustRules()), confirmed(t));
                    }
                }
            }
            case "dispute" -> {
                for (var t : txps) {
                    if (!nz(t.getDisputeRules()).isEmpty()) {
                        f.add(ref(t), ref(t) + ": " + String.join("; ", t.getDisputeRules()), confirmed(t));
                    }
                }
            }
            case "cost-owners" -> {
                for (var t : txps) {
                    if (!t.getRiskCarriers().isEmpty()) {
                        f.add(ref(t), ref(t) + ": " + String.join("; ", t.getRiskCarriers().stream()
                                .map(r -> r.risk() + " — carried by " + r.carriedBy()).toList()), confirmed(t));
                    }
                }
            }
            default -> {
                // Read from the experience's readiness only: knowledge or decisions filed against the facet.
            }
        }
        return f;
    }

    // ── Helix fills the gaps ─────────────────────────────────────────────────

    /** The {@code ENR-}s that stand for the draft's missing facets, asked now or before; empty when none can be. */
    private List<String> gapsAsked(CandidateDraft draft, ExperienceRead experience) {
        if (experience == null || draft.missingFacets().isEmpty() || !helix.automaticOn()) {
            return List.of();
        }
        var kinds = gapKinds(draft.missingFacets());
        if (kinds.isEmpty()) {
            return List.of();
        }
        try {
            return helix.fillGaps(experience.experienceId(), experience.version().getVersion(), kinds, GAP_PATIENCE)
                    .stream().filter(a -> ASKED.contains(a.status())).map(a -> a.publicId()).distinct().toList();
        } catch (RuntimeException failed) {
            // A gap Helix cannot be asked about is still a gap: the draft says MISSING either way.
            log.warn("Helix could not be asked about the gaps of a draft for {}: {}", draft.painRef(), failed.getMessage());
            return List.of();
        }
    }

    /** The kinds Helix is asked, once each, in the order of the facets that need them. */
    static List<EnrichmentKind> gapKinds(List<String> missingFacets) {
        var kinds = new LinkedHashSet<EnrichmentKind>();
        for (var code : missingFacets) {
            var kind = HELIX_ANSWERS.get(code);
            if (kind != null) {
                kinds.add(kind);
            }
        }
        return List.copyOf(kinds);
    }

    private void recordComposed(CandidateDraft draft, List<String> gaps, CallerIdentity caller) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("experience", draft.experienceRef() == null ? "" : draft.experienceRef());
        detail.put("solutions", draft.solutionRefs());
        detail.put("transactionPatterns", draft.transactionPatternRefs());
        detail.put("missingFacets", draft.missingFacets());
        detail.put("helixAsked", gaps);
        tx.executeWithoutResult(status -> audit.recordAllowed(caller, ACTION_COMPOSED, OBJECT, null, draft.painRef(),
                null, detail));
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static <T> java.util.Optional<T> readable(java.util.function.Supplier<T> read) {
        try {
            return java.util.Optional.ofNullable(read.get());
        } catch (RuntimeException notReadable) {
            // Not found, archived or above the caller's clearance: a draft cites only what stands.
            return java.util.Optional.empty();
        }
    }

    private static String ref(SolutionVersion s) {
        return s.getSolution().getPublicId();
    }

    private static String ref(TransactionPatternVersion t) {
        return t.getPattern().getPublicId();
    }

    private static boolean confirmed(SolutionVersion s) {
        return s.getState() == LifecycleState.CONFIRMED;
    }

    private static boolean confirmed(TransactionPatternVersion t) {
        return t.getState() == LifecycleState.CONFIRMED;
    }

    private static String abbreviate(String text) {
        var t = text == null ? "" : text.strip();
        return t.length() <= TITLE_CHARS ? t : t.substring(0, TITLE_CHARS - 1) + "…";
    }

    private static <T> List<T> nz(List<T> list) {
        return list == null ? List.of() : list;
    }
}
