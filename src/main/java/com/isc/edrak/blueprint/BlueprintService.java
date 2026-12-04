package com.isc.edrak.blueprint;

import com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts;
import com.isc.edrak.aspectauthority.gate.GateVerdict;
import com.isc.edrak.assembly.AssemblyNode;
import com.isc.edrak.assembly.AssemblyRepository;
import com.isc.edrak.assembly.AssemblyVersion;
import com.isc.edrak.assembly.AssemblyVersionRepository;
import com.isc.edrak.capabilitygap.CapabilityGuarantee;
import com.isc.edrak.chain.ChainLink;
import com.isc.edrak.chain.ManufacturingChain;
import com.isc.edrak.constitution.ConstitutionInForce;
import com.isc.edrak.constitution.vision.VisionStatementReader;
import com.isc.edrak.decision.DecisionRecordRepository;
import com.isc.edrak.experience.Experience;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.pain.PainContests;
import com.isc.edrak.pain.PainHelixWeights;
import com.isc.edrak.review.BuildRequestStore;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The Experience Blueprint (V149; Architecture's implementation audit, 2 November 2026, item 4 part A): what an
 * experience is handed to the builder as, versioned, with a SHA-256 over its canonical content.
 *
 * <p>Until now the role was played by the build request's package, a snapshot with no hash, no gate verdict on the
 * person's path, no alternatives, no open risks and no explicit link from the pain to the outcome. The blueprint is
 * written beside the package, never instead of it: the builder still reads the package, and the package cites the
 * blueprint ({@code blueprint: {ref, version, sha256}}).
 *
 * <p>What it holds, read from the record as it stands, never inferred and never a copy of anyone's words — references
 * and short codes only:
 * <ul>
 *   <li><b>experience</b>: its ref, version, code, areas, content hash and the refs its statements rest on;</li>
 *   <li><b>painToOutcome</b>: each pain on the record for it (PAIN- and version, confirmed or not, open contests PCT-,
 *       a person's core ruling PCR-, Helix's latest weighing ENR-) to the metrics of its areas (OUT-; the record binds
 *       metrics to areas, not to pains or steps, and {@code linkedBy} says so) and the journey's steps that bring its
 *       success about;</li>
 *   <li><b>composition</b>: the assembly (ASM- and version), each step's capability or the gap standing for it, and
 *       the alternatives the record holds — those written into the experience's confirmed decisions, and the assembly
 *       versions rejected or superseded. When none is recorded the list is empty and {@code alternativesRecorded}
 *       says so;</li>
 *   <li><b>constraints</b>: the principles it names that are in force, the confirmed vision statements of its areas,
 *       and the facets that must be covered (ECD-001's sixteen, and those a principle or a statement expects);</li>
 *   <li><b>evidence</b>: each facet's status with the refs that cover it, the confirmed transaction patterns, the
 *       personas;</li>
 *   <li><b>approvals</b>: who confirmed the experience, the assembly, each persona, each transaction pattern and each
 *       decision, as the record holds it;</li>
 *   <li><b>openRisks</b>: gaps open or accepted and not yet closed (a capability ISC builds or acquires and has not
 *       yet is a PROMISED_CAPABILITY), open pain contests, the critic's violations, the gate's failed checks, an
 *       assembly drawn for another version of the experience (STALE_ASSEMBLY), and an open contradiction on a facet's
 *       covering evidence (CONTRADICTED_FACET, ADR-093 amendment 2);</li>
 *   <li><b>readiness</b>: the inputs of the BUILD_READY verdict, check by check;</li>
 *   <li><b>provenance</b> (content format 2, ADR-100 part D): the conversations that contributed (SES-), Helix's asks
 *       and answers (ENR-) and its suggestions (SUG-, the challenges, alternatives and experiments among them, with
 *       what came of each), every contest of its pains and every core ruling — the history, decided ones included —
 *       and the links the chain's contributors give of the kinds {@link ChainLink#PROVENANCE_KINDS} (challenge
 *       assessments, pain reaffirmations, design alternatives) when there are any;</li>
 *   <li><b>changedBecause</b> (format 2): against the version before it, which sections differ and the refs that
 *       appeared in them or went from them ({@code PAIN-…@2}, {@code PCR-…}, {@code DAL-…}); on a first version,
 *       {@code previous} null and nothing to compare.</li>
 * </ul>
 *
 * <p>{@code contentFormat} says which shape the content has: absent (format 1) before ADR-100 part D, 2 since.
 *
 * <p>Nothing in it changes when nothing on the record does: no timestamp of the issue, no critique id (the hand-off
 * runs the critic afresh), no build request. Issuing the same content again reuses the latest version.
 */
@Service
public class BlueprintService {

    /** The shape of the content: 2 since ADR-100 part D added provenance and changedBecause (format 1 had no key). */
    public static final int CONTENT_FORMAT = 2;
    public static final String CHANGED_BECAUSE = "changedBecause";

    public static final String ACTION_ISSUED = "BLUEPRINT_ISSUED";
    public static final String ACTION_READ = "BLUEPRINT_READ";
    public static final String ACTION_LIST_READ = "BLUEPRINTS_READ";

    public static final String PROMISED_CAPABILITY = "PROMISED_CAPABILITY";
    public static final String OPEN_GAP = "OPEN_GAP";
    public static final String OPEN_CONTEST = "OPEN_CONTEST";
    public static final String CRITIC_VIOLATION = "CRITIC_VIOLATION";
    public static final String GATE_CHECK_FAILED = "GATE_CHECK_FAILED";
    public static final String STALE_ASSEMBLY = "STALE_ASSEMBLY";
    /** ADR-093 amendment 2: an open contradiction on the evidence that covers a facet. */
    public static final String CONTRADICTED_FACET = "CONTRADICTED_FACET";

    /** What an issue gave: the version, and whether it was an earlier one with the same content. */
    public record Issued(BlueprintStore.Version version, boolean reused) {

        public BuildRequestStore.Blueprint citation() {
            return new BuildRequestStore.Blueprint(version.blueprint(), version.version(), version.sha256());
        }
    }

    /** One version as the API serves it. */
    public record BlueprintView(String blueprint, long version, String experience, long experienceVersion, String assembly,
                       Long assemblyVersion, String sha256, String gateVerdict, Boolean gatePassed, String createdBy,
                       String createdAt, String buildRequest, Map<String, Object> content) {
    }

    /** One version in an experience's list, with the build request that cites it, if one does. */
    public record BlueprintListed(String blueprint, long version, long experienceVersion, String sha256, Boolean gatePassed,
                         String createdAt, String createdBy, String buildRequest) {
    }

    private static final Pattern REF = Pattern.compile("^[A-Z]{2,5}-[0-9]{8}");

    private final BlueprintStore store;
    private final ExperienceJourneyService journeys;
    private final ExperienceLifecycleService experiences;
    private final ExperienceVersionRepository versions;
    private final AssemblyRepository assemblies;
    private final AssemblyVersionRepository assemblyVersions;
    private final DecisionRecordRepository decisions;
    private final ConstitutionInForce constitution;
    private final AuthorityService authority;
    private final AuditService audit;
    private final BuildRequestStore buildRequests;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<VisionStatementReader> vision;
    private final ObjectProvider<ConstitutionalGateVerdicts> gateVerdicts;
    private final ObjectProvider<CapabilityGuarantee> guarantee;
    private final ObjectProvider<PainContests> contests;
    private final ObjectProvider<PainHelixWeights> helix;
    private final ObjectProvider<ManufacturingChain> chain;
    /** ADR-100 part C: the design alternative a person chose, named in the composition. Optional. */
    private com.isc.edrak.alternative.DesignAlternatives designs;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDesignAlternatives(com.isc.edrak.alternative.DesignAlternatives designs) {
        this.designs = designs;
    }

    /**
     * ADR-102 A, ADR-103 G: whether the gate verdict on the version issued still matches the record and completes
     * manufacturing — its full standing (the inputs read again, dry run, the chosen design's approval). Optional:
     * without it nothing completes.
     */
    private com.isc.edrak.aspectauthority.gate.GateStandings gateStandings;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setGateStandings(com.isc.edrak.aspectauthority.gate.GateStandings gateStandings) {
        this.gateStandings = gateStandings;
    }

    public BlueprintService(BlueprintStore store, ExperienceJourneyService journeys,
                            ExperienceLifecycleService experiences, ExperienceVersionRepository versions,
                            AssemblyRepository assemblies, AssemblyVersionRepository assemblyVersions,
                            DecisionRecordRepository decisions, ConstitutionInForce constitution,
                            AuthorityService authority, AuditService audit, BuildRequestStore buildRequests,
                            JdbcTemplate jdbc, ObjectProvider<VisionStatementReader> vision,
                            ObjectProvider<ConstitutionalGateVerdicts> gateVerdicts,
                            ObjectProvider<CapabilityGuarantee> guarantee, ObjectProvider<PainContests> contests,
                            ObjectProvider<PainHelixWeights> helix, ObjectProvider<ManufacturingChain> chain) {
        this.store = store;
        this.journeys = journeys;
        this.experiences = experiences;
        this.versions = versions;
        this.assemblies = assemblies;
        this.assemblyVersions = assemblyVersions;
        this.decisions = decisions;
        this.constitution = constitution;
        this.authority = authority;
        this.audit = audit;
        this.buildRequests = buildRequests;
        this.jdbc = jdbc;
        this.vision = vision;
        this.gateVerdicts = gateVerdicts;
        this.guarantee = guarantee;
        this.contests = contests;
        this.helix = helix;
        this.chain = chain;
    }

    // ── issuing ───────────────────────────────────────────────────────────

    /**
     * A person issues the blueprint of the confirmed version, to review before the hand-off. Only a person with
     * confirmation authority over the experience's areas; never an agent.
     *
     * @param version the confirmed version; null for whichever is confirmed
     */
    @Transactional
    public Issued issue(String reference, Long version, CallerIdentity caller) {
        if (caller.isAgent()) {
            throw new NotAuthorizedException("Issuing an experience's blueprint is a person's act, as the hand-off is.");
        }
        var e = experiences.require(reference);
        var v = confirmed(e);
        if (version != null && version != v.getVersion()) {
            throw new RefusedException("NOT_THE_CONFIRMED_VERSION", 409, e.getPublicId() + " v" + version
                    + " is not its confirmed version; v" + v.getVersion() + " is.",
                    "IssueBlueprint the blueprint of v" + v.getVersion() + ", or confirm v" + version + " first.");
        }
        if (!authority.canValidate(caller, v.getDomainCodes())) {
            throw new NotAuthorizedException("Only a function with confirmation authority over "
                    + String.join(", ", v.getDomainCodes()) + " may issue this experience's blueprint; "
                    + caller.function() + " holds none.");
        }
        return issue(journeys.journey(e.getPublicId(), atCeiling(v)), caller);
    }

    /**
     * Who the blueprint's content is read as (ADR-103 G, audit D-6): EdrakQi, which sees proposals, cleared exactly to
     * the classification of the experience version the blueprint is of — the blueprint's own ceiling — never the
     * issuer. Two people of different clearance issuing on an unchanged record get the same content and hash; and
     * nothing above the version's classification enters a blueprint readable by whoever may read that version, so
     * there is nothing to filter when it is read.
     */
    static CallerIdentity atCeiling(ExperienceVersion v) {
        var system = CallerIdentity.system("edrakqi");
        return new CallerIdentity(system.subject(), system.actorType(), null, system.function(),
                v.getClassification() == null ? com.isc.edrak.common.Classification.INTERNAL : v.getClassification(),
                system.scopes());
    }

    /**
     * The blueprint of the confirmed version the journey is of, issued: a new version when the content changed, else
     * the latest. The hand-off calls this with the journey it decided on, just before the build request is written;
     * the caller was checked there. The content is read again at the blueprint's own ceiling ({@link #atCeiling}),
     * whoever read {@code journey} (audit D-6).
     */
    @Transactional
    public Issued issue(ExperienceJourneyService.Journey decidedOn, CallerIdentity caller) {
        var e = experiences.require(decidedOn.publicId());
        var v = versions.findByExperienceIdAndVersion(e.getId(), decidedOn.version())
                .orElseThrow(() -> new ExperienceNotFoundException(decidedOn.publicId() + " v" + decidedOn.version()));
        if (v.getState() != LifecycleState.CONFIRMED) {
            throw new IllegalStateException(e.getPublicId() + " v" + v.getVersion() + " is not confirmed; only what "
                    + "the business approved has a blueprint.");
        }
        var journey = journeys.journey(e.getPublicId(), atCeiling(v));
        if (journey.version() != v.getVersion()) {
            throw new IllegalStateException(e.getPublicId() + " v" + journey.version() + " is read now, not v"
                    + v.getVersion() + "; the blueprint is of the version decided on.");
        }
        var asm = assemblyOf(e, journey);
        var verdict = gateVerdictOn(e, v);
        var content = content(e, v, journey, asm, verdict);

        var blueprint = store.lockFor(e.getId(), e.getPublicId());
        var latest = store.latest(blueprint);
        // The same content is the same version: compared without what each version says of the one before it.
        Issued issued;
        if (latest.isPresent() && CanonicalJson.canonical(withoutChange(latest.get().content()))
                .equals(CanonicalJson.canonical(content))) {
            issued = new Issued(latest.get(), true);
        } else {
            content.put(CHANGED_BECAUSE, changedBecause(latest.map(BlueprintStore.Version::version).orElse(null),
                    latest.map(BlueprintStore.Version::content).orElse(null), content));
            var sha = CanonicalJson.sha256(content);
            issued = new Issued(store.append(blueprint, v.getVersion(),
                    asm == null ? null : asm.getAssembly().getPublicId(), asm == null ? null : asm.getVersion(),
                    content, sha, verdict == null ? null : verdict.id(), verdict == null ? null : verdict.passed(),
                    caller.subject()), false);
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("blueprint", issued.version().blueprint());
        detail.put("version", issued.version().version());
        detail.put("sha256", issued.version().sha256());
        detail.put("reused", issued.reused());
        audit.recordAllowed(caller, ACTION_ISSUED, AuditService.OBJECT_EXPERIENCE_VERSION, v.getId(), e.getPublicId(),
                v.getVersion(), detail);
        return issued;
    }

    // ── reading ───────────────────────────────────────────────────────────

    /** Every version of the experience's blueprint the caller may read, newest first. */
    @Transactional(readOnly = true)
    public List<BlueprintListed> list(String reference, CallerIdentity caller) {
        var e = experiences.require(reference);
        var out = new ArrayList<BlueprintListed>();
        for (var b : store.forExperience(e.getId())) {
            if (!readable(e, b.experienceVersion(), caller)) {
                continue;
            }
            out.add(new BlueprintListed(b.blueprint(), b.version(), b.experienceVersion(), b.sha256(), b.gatePassed(),
                    b.createdAt(), b.createdBy(), buildRequests.citing(b.blueprint(), b.version())
                    .map(BuildRequestStore.Row::publicId).orElse(null)));
        }
        audit.recordRead(caller, ACTION_LIST_READ, AuditService.OBJECT_EXPERIENCE_VERSION, null, e.getPublicId(), null,
                Map.of("blueprints", out.size()));
        return out;
    }

    /** One version whole, with its content and hash, read as the experience version it is of may be read. */
    @Transactional(readOnly = true)
    public BlueprintView read(String blueprint, long version, CallerIdentity caller) {
        var b = store.find(blueprint, version).orElseThrow(() -> new ExperienceNotFoundException(blueprint + " v" + version));
        var e = experiences.require(b.experience());
        var v = versions.findByExperienceIdAndVersion(e.getId(), b.experienceVersion()).orElse(null);
        if (v == null || !readable(e, b.experienceVersion(), caller)) {
            // As an experience version the caller may not read: not there.
            throw new ExperienceNotFoundException(blueprint + " v" + version);
        }
        audit.recordRead(caller, ACTION_READ, AuditService.OBJECT_EXPERIENCE_VERSION, v.getId(), e.getPublicId(),
                v.getVersion(), Map.of("blueprint", blueprint, "version", version));
        return view(b);
    }

    /** A version as the API serves it, with the build request citing it, if one does. */
    public BlueprintView view(BlueprintStore.Version b) {
        return new BlueprintView(b.blueprint(), b.version(), b.experience(), b.experienceVersion(), b.assembly(),
                b.assemblyVersion(), b.sha256(), b.gateVerdict(), b.gatePassed(), b.createdBy(), b.createdAt(),
                buildRequests.citing(b.blueprint(), b.version()).map(BuildRequestStore.Row::publicId).orElse(null),
                b.content());
    }

    private boolean readable(Experience e, long experienceVersion, CallerIdentity caller) {
        var v = versions.findByExperienceIdAndVersion(e.getId(), experienceVersion).orElse(null);
        return v != null && caller.mayRead(v.getClassification())
                && (v.getState() != LifecycleState.PROPOSED || caller.mayReadProposals());
    }

    // ── the content ───────────────────────────────────────────────────────

    /** The blueprint's content for one confirmed version, as the journey read it. Deterministic. */
    Map<String, Object> content(Experience e, ExperienceVersion v, ExperienceJourneyService.Journey journey,
                                AssemblyVersion asm, GateVerdict verdict) {
        var readiness = journey.readiness();
        var steps = asm == null ? List.<AssemblyNode>of() : asm.getNodes().stream()
                .sorted(Comparator.comparingInt(AssemblyNode::getOrdinal).thenComparing(AssemblyNode::getNodeKey))
                .toList();
        var stepKeys = steps.stream().map(AssemblyNode::getNodeKey).toList();
        var gaps = gaps(e, asm == null ? null : stepKeys);
        var painRefs = painRefs(journey);
        // The blueprint being issued cites this verdict, so the blueprint before it does not make it stale.
        var standing = verdict == null || gateStandings == null ? null : gateStandings.standing(verdict, true);
        // Review-1 H2: the standing is read at EdrakQi's clearance; what the blueprint keeps of it — for good, V168 — is
        // only what a reader at the blueprint's own ceiling may see.
        if (standing != null) {
            standing = gateStandings.forReader(verdict.withStanding(standing), atCeiling(v)).standing();
        }

        var content = new LinkedHashMap<String, Object>();
        content.put("contentFormat", CONTENT_FORMAT);
        content.put("experience", experience(e, v));
        content.put("painToOutcome", painToOutcome(v, painRefs, steps, asm));
        content.put("composition", composition(e, asm, steps, gaps, verdict, standing));
        content.put("constraints", constraints(v));
        content.put("evidence", evidence(readiness, v));
        content.put("approvals", approvals(e, v, asm, readiness));
        content.put("openRisks", openRisks(e, v, asm, gaps, painRefs, journey, verdict));
        content.put("readiness", readiness(readiness));
        content.put("provenance", provenance(e));
        content.put("assumptions", assumptions());
        content.put("manufacturing", manufacturing(v, verdict, standing));
        return content;
    }

    /**
     * Goal §7 item 14 (ADR-103 G): the assumptions the design rests on. No record holds stated assumptions yet —
     * neither a design alternative (V159) nor a gate verdict (V088, V162) records any — so the list is empty and says
     * where it would come from, rather than inferring any.
     */
    static Map<String, Object> assumptions() {
        var m = new LinkedHashMap<String, Object>();
        m.put("stated", List.of());
        m.put("source", "none recorded: neither the chosen design alternative nor the constitutional gate's verdict "
                + "records stated assumptions");
        return m;
    }

    /**
     * Goal §7 item 18 (ADR-103 G): whether manufacturing is complete — always present, whether or not a design is
     * chosen. Complete only when the gate's verdict on this version completes on its full standing: a CURRENT PASS,
     * not in dry run, on the chosen design judged on the round a person chose, whose decision a second person
     * confirmed.
     */
    private static Map<String, Object> manufacturing(ExperienceVersion v, GateVerdict verdict,
                                                     GateVerdict.BindingStanding standing) {
        var m = new LinkedHashMap<String, Object>();
        m.put("complete", standing != null && standing.completes());
        m.put("verdict", verdict == null ? null : verdict.id());
        m.put("outcome", verdict == null ? null : verdict.verdict().name());
        m.put("standing", standing == null ? null : standing.state().name());
        m.put("why", verdict == null ? List.of("the constitutional gate has not judged v" + v.getVersion())
                : standing == null ? List.of("the verdict's standing could not be read")
                : standing.why() == null ? List.of() : List.copyOf(standing.why()));
        return m;
    }

    // ── provenance and what changed (ADR-100 part D) ──────────────────────

    /**
     * Where the design came from, by reference: the conversations, Helix's asks, answers and suggestions, every contest
     * and core ruling of its pains (the history), and the contributed links of the provenance kinds. Every list sorted,
     * no timestamp and no one's words, so the same record gives the same provenance.
     */
    Map<String, Object> provenance(Experience e) {
        var m = new LinkedHashMap<String, Object>();
        var chains = chain.getIfAvailable();
        var p = chains == null ? null : chains.provenanceOf(e);
        var subject = p == null ? null : p.subject();
        m.put("sessions", subject == null ? List.of() : subject.sessions());
        var asks = new ArrayList<Map<String, Object>>();
        var suggestions = new ArrayList<Map<String, Object>>();
        if (subject != null && !subject.enrichments().isEmpty()) {
            for (var r : jdbc.queryForList("SELECT public_id, kind, status, input ->> 'painRef' AS pain "
                    + "FROM enrichment_request WHERE public_id = ANY(?) ORDER BY public_id",
                    (Object) subject.enrichments().toArray(String[]::new))) {
                var a = new LinkedHashMap<String, Object>();
                a.put("ref", r.get("public_id"));
                a.put("kind", r.get("kind"));
                a.put("status", r.get("status"));
                a.put("about", r.get("pain") == null ? e.getPublicId() : r.get("pain"));
                asks.add(a);
            }
        }
        if (subject != null && !subject.suggestions().isEmpty()) {
            for (var r : jdbc.queryForList("SELECT s.public_id, s.kind, s.enrichment_ref, s.detail ->> 'aboutPain' AS about, "
                            + "(SELECT o.outcome FROM helix_suggestion_outcome o WHERE o.suggestion_id = s.id "
                            + "ORDER BY o.recorded_at DESC, o.id LIMIT 1) AS outcome "
                            + "FROM helix_suggestion s WHERE s.public_id = ANY(?) ORDER BY s.public_id",
                    (Object) subject.suggestions().toArray(String[]::new))) {
                var a = new LinkedHashMap<String, Object>();
                a.put("ref", r.get("public_id"));
                a.put("kind", r.get("kind"));
                a.put("enrichment", r.get("enrichment_ref"));
                a.put("aboutPain", r.get("about"));
                a.put("outcome", r.get("outcome"));
                suggestions.add(a);
            }
        }
        var helixPart = new LinkedHashMap<String, Object>();
        helixPart.put("asks", asks);
        helixPart.put("suggestions", suggestions);
        m.put("helix", helixPart);
        var contestsOut = new ArrayList<Map<String, Object>>();
        var rulingsOut = new ArrayList<Map<String, Object>>();
        if (subject != null && !subject.pains().isEmpty()) {
            var pains = subject.pains().toArray(String[]::new);
            for (var r : jdbc.queryForList("SELECT public_id, pain_public_id, pain_version, source, state, position, "
                    + "decided_without_response FROM pain_contest WHERE pain_public_id = ANY(?) ORDER BY public_id",
                    (Object) pains)) {
                var c = new LinkedHashMap<String, Object>();
                var state = String.valueOf(r.get("state"));
                c.put("ref", r.get("public_id"));
                c.put("pain", r.get("pain_public_id"));
                c.put("painVersion", ((Number) r.get("pain_version")).longValue());
                c.put("source", r.get("source"));
                c.put("state", state);
                c.put("expertPosition", r.get("position"));
                c.put("decided", !"OPEN".equals(state) && !"RESPONDED".equals(state));
                c.put("withoutResponse", Boolean.TRUE.equals(r.get("decided_without_response")));
                contestsOut.add(c);
            }
            for (var r : jdbc.queryForList("SELECT public_id, pain_public_id, pain_version, core, superseded_by "
                    + "FROM pain_core_ruling WHERE pain_public_id = ANY(?) ORDER BY public_id", (Object) pains)) {
                var c = new LinkedHashMap<String, Object>();
                c.put("ref", r.get("public_id"));
                c.put("pain", r.get("pain_public_id"));
                c.put("painVersion", ((Number) r.get("pain_version")).longValue());
                c.put("core", r.get("core"));
                c.put("live", r.get("superseded_by") == null);
                c.put("supersededBy", r.get("superseded_by"));
                rulingsOut.add(c);
            }
        }
        m.put("contests", contestsOut);
        m.put("coreRulings", rulingsOut);
        var contributed = new ArrayList<Map<String, Object>>();
        if (p != null) {
            for (var l : p.contributed()) {
                var c = new LinkedHashMap<String, Object>();
                c.put("kind", l.kind());
                c.put("ref", l.ref());
                c.put("version", l.version());
                c.put("causedBy", l.causedBy().stream().sorted().toList());
                contributed.add(c);
            }
        }
        contributed.sort(Comparator.comparing((Map<String, Object> c) -> String.valueOf(c.get("kind")))
                .thenComparing(c -> String.valueOf(c.get("ref")))
                .thenComparing(c -> c.get("version") == null ? 0L : (Long) c.get("version")));
        m.put("contributed", contributed);
        return m;
    }

    /** The content without what it says of the version before it: what a version is known by. */
    static Map<String, Object> withoutChange(Map<String, Object> content) {
        if (content == null || !content.containsKey(CHANGED_BECAUSE)) {
            return content;
        }
        var copy = new LinkedHashMap<>(content);
        copy.remove(CHANGED_BECAUSE);
        return copy;
    }

    /**
     * What changed from the version before: the top-level sections whose canonical text differs, and the references
     * (pinned to a version where the content pins one) that appeared in them or went from them. Deterministic.
     */
    static Map<String, Object> changedBecause(Long previousVersion, Map<String, Object> previous,
                                              Map<String, Object> next) {
        var m = new LinkedHashMap<String, Object>();
        m.put("previous", previousVersion);
        if (previous == null) {
            m.put("sections", List.of());
            m.put("refs", List.of());
            m.put("removed", List.of());
            return m;
        }
        var before = withoutChange(previous);
        var keys = new TreeSet<String>();
        keys.addAll(before.keySet());
        keys.addAll(next.keySet());
        keys.remove(CHANGED_BECAUSE);
        var sections = new ArrayList<String>();
        var added = new TreeSet<String>();
        var removed = new TreeSet<String>();
        for (var k : keys) {
            var a = before.get(k);
            var b = next.get(k);
            if (Objects.equals(a == null ? null : CanonicalJson.canonical(a), b == null ? null : CanonicalJson.canonical(b))) {
                continue;
            }
            sections.add(k);
            var was = refTokens(a);
            var now = refTokens(b);
            now.stream().filter(x -> !was.contains(x)).forEach(added::add);
            was.stream().filter(x -> !now.contains(x)).forEach(removed::add);
        }
        // A ref pinned to a new version says more than the bare ref beside it.
        var pinned = List.copyOf(added);
        added.removeIf(x -> !x.contains("@") && pinned.stream().anyMatch(y -> y.startsWith(x + "@")));
        m.put("sections", sections);
        m.put("refs", List.copyOf(added));
        m.put("removed", List.copyOf(removed));
        return m;
    }

    private static final List<String> VERSION_KEYS = List.of("version", "painVersion", "assemblyVersion",
            "outcomeVersion", "experienceVersion");
    private static final List<String> REF_KEYS = List.of("ref", "pain", "outcome", "assembly");

    /** Every public id in a section, and each one a map pins to a version beside it, as {@code REF@n}. */
    static TreeSet<String> refTokens(Object value) {
        var out = new TreeSet<String>();
        collect(value, out);
        return out;
    }

    private static void collect(Object value, TreeSet<String> out) {
        if (value instanceof Map<?, ?> map) {
            String pinnedRef = null;
            Long version = null;
            for (var k : REF_KEYS) {
                if (map.get(k) instanceof String s && s.equals(ref(s))) {
                    pinnedRef = s;
                    break;
                }
            }
            for (var k : VERSION_KEYS) {
                if (map.get(k) instanceof Number n) {
                    version = n.longValue();
                    break;
                }
            }
            if (pinnedRef != null && version != null) {
                out.add(pinnedRef + "@" + version);
            }
            map.values().forEach(v -> collect(v, out));
        } else if (value instanceof java.util.Collection<?> list) {
            list.forEach(v -> collect(v, out));
        } else if (value instanceof String s) {
            out.addAll(ChainLink.refsIn(s));
        }
    }

    private static Map<String, Object> experience(Experience e, ExperienceVersion v) {
        var m = new LinkedHashMap<String, Object>();
        m.put("ref", e.getPublicId());
        m.put("version", v.getVersion());
        m.put("code", e.getCode());
        m.put("areas", sorted(v.getDomainCodes()));
        m.put("personas", sorted(v.getPersonaCodes()));
        m.put("ownerFunction", v.getOwnerFunction());
        m.put("contentHash", v.getContentHash());
        var statements = new LinkedHashMap<String, Object>();
        statements.put("knowledge", sorted(v.getKnowledgeRefs()));
        statements.put("records", sorted(v.getRecordRefs()));
        statements.put("personas", sorted(v.getPersonaCodes()));
        statements.put("principles", sorted(v.getPrincipleCodes()));
        statements.put("capabilities", sorted(v.getCapabilityRefs()));
        statements.put("patterns", sorted(v.getPatternCodes()));
        m.put("statements", statements);
        return m;
    }

    /** The pains on the record for the experience, as the journey's pain stage lists them: PAIN- refs. */
    private static List<String> painRefs(ExperienceJourneyService.Journey journey) {
        var refs = new TreeSet<String>();
        journey.stages().stream().filter(s -> "pain".equals(s.key())).forEach(s -> s.items().stream()
                .filter(i -> "pain".equals(i.note()) && i.id() != null && i.id().startsWith("PAIN-"))
                .forEach(i -> refs.add(i.id())));
        return List.copyOf(refs);
    }

    /** ADR-103 K (audit C-5): the outcomes confirmed to relieve a pain as worded now. Optional. */
    private com.isc.edrak.alternative.OutcomePainLinks painLinks;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOutcomePainLinks(com.isc.edrak.alternative.OutcomePainLinks painLinks) {
        this.painLinks = painLinks;
    }

    /**
     * Audit C-5: a pain's outcomes, those a person confirmed relieve it as worded now first ({@code linkedBy:
     * PAIN_VERSION}, with the OPL-), then the area's others as before ({@code linkedBy: AREA}). A stale link is not listed.
     */
    private static List<Map<String, Object>> outcomesFor(List<com.isc.edrak.alternative.OutcomePainLinks.Link> links,
                                                         List<Map<String, Object>> byArea, List<String> serving) {
        if (links == null || links.isEmpty()) {
            return byArea;
        }
        var out = new ArrayList<Map<String, Object>>();
        var seen = new java.util.HashSet<String>();
        for (var l : links) {
            if (!seen.add(l.outcomeRef())) {
                continue;
            }
            var o = new LinkedHashMap<String, Object>();
            o.put("outcome", l.outcomeRef());
            o.put("state", "CONFIRMED");
            o.put("metric", l.outcomeCode());
            o.put("linkedBy", "PAIN_VERSION");
            o.put("link", l.ref());
            o.put("painVersion", l.painVersion());
            o.put("steps", serving);
            out.add(o);
        }
        byArea.stream().filter(o -> !seen.contains(String.valueOf(o.get("outcome")))).forEach(out::add);
        return out;
    }

    private List<Map<String, Object>> painToOutcome(ExperienceVersion v, List<String> painRefs,
                                                    List<AssemblyNode> steps, AssemblyVersion asm) {
        var serving = servingSuccess(steps, asm);
        var linked = painLinks == null ? Map.<String, List<com.isc.edrak.alternative.OutcomePainLinks.Link>>of()
                : painLinks.confirmedAndCurrent(painRefs);
        var outcomes = new ArrayList<Map<String, Object>>();
        for (var m : jdbc.queryForList("SELECT DISTINCT ON (o.public_id) o.public_id, o.code, v.version, v.state "
                        + "FROM outcome_definition o JOIN outcome_definition_version v ON v.outcome_id = o.id "
                        + "WHERE v.state IN ('CONFIRMED','PROPOSED') AND v.domain_codes && ?::text[] "
                        + "ORDER BY o.public_id, CASE v.state WHEN 'CONFIRMED' THEN 0 ELSE 1 END, v.version DESC",
                (Object) nz(v.getDomainCodes()).toArray(String[]::new))) {
            var o = new LinkedHashMap<String, Object>();
            o.put("outcome", String.valueOf(m.get("public_id")));
            o.put("outcomeVersion", ((Number) m.get("version")).longValue());
            o.put("state", String.valueOf(m.get("state")));
            o.put("metric", String.valueOf(m.get("code")));
            o.put("linkedBy", "AREA");
            o.put("steps", serving);
            outcomes.add(o);
        }
        var contestService = contests.getIfAvailable();
        var open = contestService == null ? Map.<String, List<String>>of() : contestService.openOf(painRefs);
        var rulings = contestService == null ? Map.<String, PainContests.CoreRuling>of() : contestService.rulingsOf(painRefs);
        var weighings = helix.getIfAvailable() == null ? Map.<String, PainHelixWeights.Helix>of()
                : helix.getIfAvailable().of(painRefs);
        var out = new ArrayList<Map<String, Object>>();
        for (var ref : painRefs) {
            var p = new LinkedHashMap<String, Object>();
            var row = jdbc.queryForList("SELECT pv.version, pv.state FROM pain p JOIN pain_version pv ON pv.pain_id = p.id "
                    + "WHERE p.public_id = ? AND pv.state IN ('CONFIRMED','PROPOSED') "
                    + "ORDER BY CASE pv.state WHEN 'CONFIRMED' THEN 0 ELSE 1 END, pv.version DESC LIMIT 1", ref);
            p.put("pain", ref);
            p.put("painVersion", row.isEmpty() ? null : ((Number) row.getFirst().get("version")).longValue());
            p.put("state", row.isEmpty() ? "UNKNOWN" : String.valueOf(row.getFirst().get("state")));
            var openContests = contestService == null || !open.containsKey(ref) ? List.<Map<String, Object>>of()
                    : contestService.contestsOf(ref).stream().filter(PainContests.Contest::open)
                    .sorted(Comparator.comparing(PainContests.Contest::ref)).map(c -> {
                        var cm = new LinkedHashMap<String, Object>();
                        cm.put("ref", c.ref());
                        cm.put("source", c.source());
                        cm.put("state", c.state());
                        return (Map<String, Object>) cm;
                    }).toList();
            p.put("contested", !openContests.isEmpty());
            p.put("contests", openContests);
            var ruling = rulings.get(ref);
            if (ruling == null) {
                p.put("coreRuling", null);
            } else {
                var rm = new LinkedHashMap<String, Object>();
                rm.put("ref", ruling.ref());
                rm.put("core", ruling.core());
                rm.put("by", ruling.ruledBy());
                rm.put("function", ruling.ruledByFunction());
                rm.put("at", ruling.ruledAt() == null ? null : ruling.ruledAt().toString());
                p.put("coreRuling", rm);
            }
            var weighed = weighings.get(ref);
            p.put("helixWeighing", weighed == null ? null : weighed.enrichmentRef());
            p.put("outcomes", outcomesFor(linked.get(ref), outcomes, serving));
            out.add(p);
        }
        return out;
    }

    /**
     * The steps that bring the success about: those producing what the assembly's success requires, and, walking
     * back, those producing what such a step requires. In journey order.
     */
    static List<String> servingSuccess(List<AssemblyNode> steps, AssemblyVersion asm) {
        if (asm == null || steps.isEmpty()) {
            return List.of();
        }
        var needed = new LinkedHashSet<String>(snakes(asm.getSuccessRequires()));
        var serving = new LinkedHashSet<String>();
        var changed = true;
        while (changed) {
            changed = false;
            for (var n : steps) {
                if (!serving.contains(n.getNodeKey()) && snakes(n.getProducesOutcomes()).stream().anyMatch(needed::contains)) {
                    serving.add(n.getNodeKey());
                    needed.addAll(snakes(n.getRequiresOutcomes()));
                    changed = true;
                }
            }
        }
        return steps.stream().map(AssemblyNode::getNodeKey).filter(serving::contains).toList();
    }

    private Map<String, Object> composition(Experience e, AssemblyVersion asm, List<AssemblyNode> steps,
                                            List<Map<String, Object>> gaps, GateVerdict verdict,
                                            GateVerdict.BindingStanding standing) {
        var gapByStep = new TreeMap<String, String>();
        gaps.forEach(g -> gapByStep.putIfAbsent(String.valueOf(g.get("step")), String.valueOf(g.get("gap"))));
        var m = new LinkedHashMap<String, Object>();
        m.put("assembly", asm == null ? null : asm.getAssembly().getPublicId());
        m.put("assemblyVersion", asm == null ? null : asm.getVersion());
        m.put("assemblyState", asm == null ? null : asm.getState().name());
        m.put("steps", steps.stream().map(n -> {
            var s = new LinkedHashMap<String, Object>();
            s.put("id", n.getNodeKey());
            s.put("capability", n.getCapabilityRef());
            s.put("gap", gapByStep.get(n.getNodeKey()));
            return (Map<String, Object>) s;
        }).toList());
        m.put("chosenDesign", chosenDesign(e, verdict, standing));
        var alternatives = alternatives(e, asm);
        m.put("alternatives", alternatives);
        m.put("alternativesRecorded", !alternatives.isEmpty());
        if (alternatives.isEmpty()) {
            m.put("alternativesNote", "none recorded: no confirmed decision about the experience names an "
                    + "alternative, and no assembly version was rejected or superseded");
        }
        return m;
    }

    /**
     * ADR-100: the design alternative a person CHOSE for the experience, with the comparison round it was chosen on
     * and the pain version that round answered; null when none is chosen (or part C is not wired).
     *
     * <p>ADR-102 A: with the gate verdict on the version issued — {@code gate: {verdict, outcome, judged, standing, current, completes}}
     * — and whether its binding matches the record as this blueprint is issued on it. Only a current PASS bound to this
     * design completes manufacturing. Null {@code gate} when the gate has not judged this version.
     */
    private Map<String, Object> chosenDesign(Experience e, GateVerdict verdict, GateVerdict.BindingStanding standing) {
        if (designs == null) {
            return null;
        }
        return designs.live(e.getPublicId()).stream().filter(a -> "CHOSEN".equals(a.state())).findFirst().map(a -> {
            var c = new LinkedHashMap<String, Object>();
            c.put("ref", a.ref());
            c.put("name", a.name());
            // The round the person chose on, not the newest: the engine keeps comparing a chosen design as the pain is
            // worded anew, and nobody chose on those later rounds.
            var on = a.decidedOn();
            c.put("round", on == null ? null : on.round());
            c.put("answers", on == null || on.painRef() == null ? null
                    : on.painRef() + (on.painVersion() == null ? "" : "@" + on.painVersion()));
            c.put("decision", a.decisionRef());
            c.put("decidedAt", a.decidedAt() == null ? null : a.decidedAt().toString());
            c.put("gate", boundVerdict(verdict, standing));
            return (Map<String, Object>) c;
        }).orElse(null);
    }

    /**
     * The gate verdict on the version issued, as the chosen design carries it (ADR-102 A), with its full standing
     * (ADR-103 G); null when none.
     */
    private static Map<String, Object> boundVerdict(GateVerdict verdict, GateVerdict.BindingStanding standing) {
        if (verdict == null) {
            return null;
        }
        var g = new LinkedHashMap<String, Object>();
        g.put("verdict", verdict.id());
        g.put("outcome", verdict.verdict().name());
        var b = verdict.binding();
        g.put("judged", b == null ? null : b.designAt());
        g.put("standing", standing == null ? null : standing.state().name());
        g.put("current", standing != null
                && standing.state() == com.isc.edrak.aspectauthority.gate.GateVerdict.BindingState.CURRENT);
        g.put("completes", standing != null && standing.completes());
        return g;
    }

    /** What the record says was considered and not chosen. Never invented. */
    private List<Map<String, Object>> alternatives(Experience e, AssemblyVersion asm) {
        var out = new ArrayList<Map<String, Object>>();
        var confirmed = decisions.findConfirmedForExperience(e.getId()).stream()
                .sorted(Comparator.comparing(com.isc.edrak.decision.DecisionRecord::getPublicId)).toList();
        for (var d : confirmed) {
            var alts = d.getAlternatives() == null ? List.<Map<String, Object>>of() : d.getAlternatives();
            for (var i = 0; i < alts.size(); i++) {
                var a = alts.get(i);
                var m = new LinkedHashMap<String, Object>();
                m.put("ref", d.getPublicId() + "#" + (i + 1));
                m.put("option", first(a, "option", "name", "title", "alternative"));
                m.put("why", first(a, "reason", "rejectedBecause", "why", "whyNot"));
                out.add(m);
            }
        }
        if (asm != null) {
            for (var other : assemblyVersions.findByAssemblyIdOrderByVersionAsc(asm.getAssembly().getId())) {
                if (other.getState() == LifecycleState.REJECTED || other.getState() == LifecycleState.SUPERSEDED) {
                    var m = new LinkedHashMap<String, Object>();
                    m.put("ref", other.getAssembly().getPublicId() + "@" + other.getVersion());
                    m.put("option", null);
                    m.put("why", other.getState().name());
                    out.add(m);
                }
            }
        }
        return out;
    }

    private Map<String, Object> constraints(ExperienceVersion v) {
        var m = new LinkedHashMap<String, Object>();
        var principles = constitution.experienceByCodes(nz(v.getPrincipleCodes()));
        var mandatory = new TreeMap<String, TreeSet<String>>();
        ExperienceFacets.ALL.forEach(f -> mandatory.computeIfAbsent(f.code(), k -> new TreeSet<>()).add("ECD-001"));
        m.put("principles", principles.stream().map(p -> {
            nz(p.getExpectsFacets()).forEach(f -> mandatory.computeIfAbsent(f, k -> new TreeSet<>())
                    .add(p.getPrinciple().getCode()));
            var pm = new LinkedHashMap<String, Object>();
            pm.put("ref", p.getPrinciple().getPublicId());
            pm.put("code", p.getPrinciple().getCode());
            pm.put("version", p.getVersion());
            pm.put("title", p.getTitle());
            return (Map<String, Object>) pm;
        }).toList());
        var named = new TreeSet<>(nz(v.getPrincipleCodes()));
        principles.forEach(p -> named.remove(p.getPrinciple().getCode()));
        m.put("principlesNotInForce", named.stream().map(c -> (Map<String, Object>)
                new LinkedHashMap<String, Object>(Map.of("ref", c, "code", c))).toList());
        var reader = vision.getIfAvailable();
        var statements = reader == null ? List.<VisionStatementReader.VisionStatement>of()
                : reader.confirmedApplyingTo(nz(v.getDomainCodes())).stream()
                .sorted(Comparator.comparing(VisionStatementReader.VisionStatement::code)).toList();
        // A statement's text stays out (it is read only within its classification); its principle's ref and code are in.
        m.put("vision", statements.stream().map(s -> {
            s.expectsFacets().forEach(f -> mandatory.computeIfAbsent(f, k -> new TreeSet<>()).add(s.tag()));
            var vm = new LinkedHashMap<String, Object>();
            vm.put("ref", constitution.ofCode(s.code()).map(x -> x.getPrinciple().getPublicId()).orElse(s.tag()));
            vm.put("code", s.code());
            vm.put("version", s.version());
            return (Map<String, Object>) vm;
        }).toList());
        m.put("mandatoryFacets", mandatory.entrySet().stream().map(x -> {
            var fm = new LinkedHashMap<String, Object>();
            var facet = ExperienceFacets.byCode(x.getKey());
            fm.put("ref", x.getKey());
            fm.put("code", x.getKey());
            fm.put("title", facet == null ? null : facet.title());
            fm.put("requiredBy", List.copyOf(x.getValue()));
            return (Map<String, Object>) fm;
        }).toList());
        return m;
    }

    private Map<String, Object> evidence(ExperienceJourneyService.Readiness r, ExperienceVersion v) {
        var m = new LinkedHashMap<String, Object>();
        m.put("facets", r.facets().stream().map(f -> {
            var refs = new TreeSet<String>();
            var patterns = new TreeSet<String>();
            for (var i : f.evidence()) {
                var ref = ref(i.id());
                if (ref == null) {
                    continue;
                }
                (ref.startsWith("TXP-") ? patterns : refs).add(ref);
            }
            var fm = new LinkedHashMap<String, Object>();
            fm.put("facet", f.code());
            fm.put("status", f.status());
            fm.put("evidence", List.copyOf(refs));
            fm.put("transactionPatterns", List.copyOf(patterns));
            return (Map<String, Object>) fm;
        }).toList());
        m.put("transactionPatterns", r.transactionPatterns().stream()
                .sorted(Comparator.comparing(ExperienceJourneyService.PatternBehind::ref)).map(p -> {
                    var pm = new LinkedHashMap<String, Object>();
                    pm.put("ref", p.ref());
                    pm.put("version", p.version());
                    pm.put("state", p.state());
                    return (Map<String, Object>) pm;
                }).toList());
        m.put("personas", personas(v).stream().map(p -> {
            var pm = new LinkedHashMap<String, Object>();
            pm.put("persona", p.get("code"));
            pm.put("ref", p.get("public_id"));
            pm.put("version", p.get("version") == null ? null : ((Number) p.get("version")).longValue());
            pm.put("state", p.get("state"));
            return (Map<String, Object>) pm;
        }).toList());
        return m;
    }

    private List<Map<String, Object>> approvals(Experience e, ExperienceVersion v, AssemblyVersion asm,
                                                ExperienceJourneyService.Readiness r) {
        var out = new ArrayList<Map<String, Object>>();
        out.add(approval("EXPERIENCE", e.getPublicId(), v.getVersion(), v.getValidatedBy(), v.getOwnerFunction(),
                v.getValidatedAt()));
        if (asm != null && asm.getState() == LifecycleState.CONFIRMED) {
            out.add(approval("ASSEMBLY", asm.getAssembly().getPublicId(), asm.getVersion(), asm.getValidatedBy(),
                    asm.getOwnerFunction(), asm.getValidatedAt()));
        }
        for (var p : personas(v)) {
            if ("CONFIRMED".equals(p.get("state"))) {
                out.add(approval("PERSONA", String.valueOf(p.get("public_id")), ((Number) p.get("version")).longValue(),
                        (String) p.get("validated_by"), (String) p.get("owner_function"), instant(p.get("validated_at"))));
            }
        }
        for (var t : r.transactionPatterns()) {
            if (!"CONFIRMED".equals(t.state())) {
                continue;
            }
            var at = jdbc.queryForList("SELECT tv.validated_at FROM transaction_pattern t JOIN transaction_pattern_version tv "
                    + "ON tv.pattern_id = t.id WHERE t.public_id = ? AND tv.version = ?", t.ref(), t.version());
            out.add(approval("TRANSACTION_PATTERN", t.ref(), t.version(), t.confirmedBy(), null,
                    at.isEmpty() ? null : instant(at.getFirst().get("validated_at"))));
        }
        for (var d : decisions.findConfirmedForExperience(e.getId())) {
            out.add(approval("DECISION", d.getPublicId(), null, d.getValidatedBy(), d.getOwnerFunction(),
                    d.getValidatedAt()));
        }
        out.sort(Comparator.comparing((Map<String, Object> a) -> String.valueOf(a.get("what")))
                .thenComparing(a -> String.valueOf(a.get("ref"))));
        return out;
    }

    private static Map<String, Object> approval(String what, String ref, Long version, String by, String function,
                                                Instant at) {
        var m = new LinkedHashMap<String, Object>();
        m.put("what", what);
        m.put("ref", ref);
        m.put("version", version);
        m.put("by", by);
        m.put("function", function);
        m.put("at", at == null ? null : at.toString());
        return m;
    }

    private List<Map<String, Object>> openRisks(Experience e, ExperienceVersion v, AssemblyVersion asm,
                                                List<Map<String, Object>> gaps, List<String> painRefs,
                                                ExperienceJourneyService.Journey journey, GateVerdict verdict) {
        var out = new ArrayList<Map<String, Object>>();
        for (var g : gaps) {
            var state = String.valueOf(g.get("state"));
            var route = String.valueOf(g.get("route"));
            var at = "step " + g.get("step") + ", " + g.get("capability");
            if ("OPEN".equals(state)) {
                out.add(risk(OPEN_GAP, String.valueOf(g.get("gap")), at + ": OPEN, no owner yet"));
            } else if ("ACCEPTED".equals(state)) {
                var owner = ", owner " + g.get("ownerFunction");
                out.add("ISC_BUILDS".equals(route) || "ISC_ACQUIRES".equals(route)
                        ? risk(PROMISED_CAPABILITY, String.valueOf(g.get("gap")), at + ": " + route + owner
                        + ", not yet resolved")
                        : risk(OPEN_GAP, String.valueOf(g.get("gap")), at + ": ACCEPTED, " + route + owner));
            }
        }
        var contestService = contests.getIfAvailable();
        if (contestService != null) {
            contestService.openOf(painRefs).forEach((pain, refs) -> refs.forEach(pct ->
                    out.add(risk(OPEN_CONTEST, pct, pain))));
        }
        // ADR-093 amendment 2: a facet whose covering evidence an open contradiction disputes.
        if (journey.readiness() != null) {
            for (var f : journey.readiness().facets()) {
                for (var c : f.contradictions()) {
                    out.add(risk(CONTRADICTED_FACET, c.relationship(), f.code() + ": " + c.covering() + " against "
                            + (c.withheld() ? "a record not cleared for the reader" : c.other())));
                }
            }
        }
        if (journey.critique() != null) {
            for (var f : journey.critique().findings()) {
                if ("VIOLATION".equalsIgnoreCase(f.severity())) {
                    out.add(risk(CRITIC_VIOLATION, f.principleCode(), f.code() + (f.step() == null ? "" : " at " + f.step())));
                }
            }
        }
        if (verdict != null && !verdict.passed()) {
            var failed = new TreeSet<String>();
            nz(verdict.checks()).stream().filter(c -> !c.ok()).forEach(c -> failed.add(c.key()));
            failed.addAll(nz(verdict.reasons()));
            failed.forEach(k -> out.add(risk(GATE_CHECK_FAILED, verdict.id(), k)));
        }
        if (asm != null && asm.getExperienceVersion() != v.getVersion()) {
            out.add(risk(STALE_ASSEMBLY, asm.getAssembly().getPublicId() + "@" + asm.getVersion(),
                    "drawn for " + e.getPublicId() + " v" + asm.getExperienceVersion() + ", handed over as v"
                            + v.getVersion()));
        }
        out.sort(Comparator.comparing((Map<String, Object> r) -> String.valueOf(r.get("kind")))
                .thenComparing(r -> String.valueOf(r.get("ref"))).thenComparing(r -> String.valueOf(r.get("detail"))));
        return out;
    }

    private static Map<String, Object> risk(String kind, String ref, String detail) {
        var m = new LinkedHashMap<String, Object>();
        m.put("kind", kind);
        m.put("ref", ref);
        m.put("detail", detail);
        return m;
    }

    private static Map<String, Object> readiness(ExperienceJourneyService.Readiness r) {
        var m = new LinkedHashMap<String, Object>();
        var approvalPass = r.approval().checks().stream().allMatch(ExperienceJourneyService.Check::ok);
        var feasibilityPass = r.feasibility().checks().stream().allMatch(ExperienceJourneyService.Check::ok);
        // The verdict on the record as it stands, not whether it was already handed over: the blueprint of a
        // handed-over experience is the same blueprint.
        m.put("ready", approvalPass && feasibilityPass);
        m.put("state", approvalPass && feasibilityPass ? "BUILD_READY" : "NOT_READY");
        var checks = new ArrayList<Map<String, Object>>(checks(r.approval()));
        checks.addAll(checks(r.feasibility()));
        m.put("checks", checks);
        m.put("facetsCovered", r.covered());
        m.put("facetsOf", r.of());
        // ADR-086 amendment 1 decision 3: the version records what its readiness rests on, as the journey read it —
        // readyOn and promisedCapabilities in the journey's shape. Only when it rests on a promise, so the content (and
        // hash) of a blueprint resting on capabilities that stand is unchanged.
        var promised = r.promisedCapabilities();
        if (promised != null && promised.count() > 0) {
            m.put("readyOn", r.readyOn());
            m.put("promisedCapabilities", promisedCapabilities(promised));
        }
        return m;
    }

    private static Map<String, Object> promisedCapabilities(ExperienceJourneyService.PromisedCapabilities p) {
        var m = new LinkedHashMap<String, Object>();
        m.put("count", p.count());
        m.put("iscPromised", p.iscPromised());
        m.put("gaps", p.gaps().stream().map(g -> {
            var gm = new LinkedHashMap<String, Object>();
            gm.put("gap", g.gap());
            gm.put("route", g.route());
            gm.put("state", g.state());
            if (g.capability() != null) {
                gm.put("capability", g.capability());
            }
            if (g.owner() != null) {
                gm.put("owner", g.owner());
            }
            return (Map<String, Object>) gm;
        }).toList());
        return m;
    }

    private static List<Map<String, Object>> checks(ExperienceJourneyService.Gate gate) {
        return gate.checks().stream().map(c -> {
            var cm = new LinkedHashMap<String, Object>();
            cm.put("name", gate.key() + "." + c.key());
            cm.put("passed", c.ok());
            if (Boolean.TRUE.equals(c.promised())) {
                cm.put("promised", true); // audit item 8: passes on promised capabilities, not on capabilities that stand
            }
            cm.put("detail", c.detail());
            return (Map<String, Object>) cm;
        }).toList();
    }

    // ── what the record holds ─────────────────────────────────────────────

    private static ExperienceVersion confirmedOf(List<ExperienceVersion> all) {
        return all.stream().filter(x -> x.getState() == LifecycleState.CONFIRMED).reduce((a, b) -> b).orElse(null);
    }

    private ExperienceVersion confirmed(Experience e) {
        var v = confirmedOf(versions.findByExperienceIdOrderByVersionAsc(e.getId()));
        if (v == null) {
            throw new IllegalStateException("The experience is not confirmed; nothing approved has a blueprint.");
        }
        return v;
    }

    /** The assembly the hand-off names: the confirmed one, else the latest proposal, when the journey is drawn from it. */
    private AssemblyVersion assemblyOf(Experience e, ExperienceJourneyService.Journey journey) {
        if (journey.graph() != null && !"ASSEMBLY".equals(journey.graph().source())) {
            return null;
        }
        return assemblies.findByExperienceId(e.getId()).flatMap(a -> {
            var all = assemblyVersions.findByAssemblyIdOrderByVersionAsc(a.getId());
            return all.stream().filter(x -> x.getState() == LifecycleState.CONFIRMED).reduce((x, y) -> y)
                    .or(() -> all.stream().filter(x -> x.getState() == LifecycleState.PROPOSED).reduce((x, y) -> y));
        }).orElse(null);
    }

    /** The latest constitutional-gate verdict when it is on this very version; else none. */
    private GateVerdict gateVerdictOn(Experience e, ExperienceVersion v) {
        var store = gateVerdicts.getIfAvailable();
        return store == null ? null : store.latest(e.getPublicId())
                .filter(x -> x.experienceVersion() == v.getVersion() && x.id() != null).orElse(null);
    }

    private List<Map<String, Object>> gaps(Experience e, List<String> stepKeys) {
        var g = guarantee.getIfAvailable();
        if (g == null) {
            return List.of();
        }
        var out = new ArrayList<>(g.forPackage(e.getId(), stepKeys));
        out.sort(Comparator.comparing(m -> String.valueOf(m.get("gap"))));
        return out;
    }

    private List<Map<String, Object>> personas(ExperienceVersion v) {
        var codes = nz(v.getPersonaCodes()).toArray(String[]::new);
        if (codes.length == 0) {
            return List.of();
        }
        return jdbc.queryForList("SELECT DISTINCT ON (p.code) p.public_id, p.code, pv.version, pv.state, "
                + "pv.validated_by, pv.owner_function, pv.validated_at FROM persona p "
                + "JOIN persona_version pv ON pv.persona_id = p.id "
                + "WHERE (p.code = ANY(?) OR p.public_id = ANY(?)) AND pv.state IN ('CONFIRMED','PROPOSED') "
                + "ORDER BY p.code, CASE pv.state WHEN 'CONFIRMED' THEN 0 ELSE 1 END, pv.version DESC", codes, codes);
    }

    // ── small things ──────────────────────────────────────────────────────

    /** The reference an item id starts with ({@code KN-00000012}, {@code TXP-00000003}), or null for a field name. */
    static String ref(String id) {
        if (id == null) {
            return null;
        }
        var m = REF.matcher(id.strip());
        return m.find() ? m.group() : null;
    }

    private static Object first(Map<String, Object> m, String... keys) {
        for (var k : keys) {
            if (m.get(k) != null) {
                return String.valueOf(m.get(k));
            }
        }
        return null;
    }

    private static Instant instant(Object value) {
        if (value instanceof java.sql.Timestamp t) {
            return t.toInstant();
        }
        if (value instanceof java.time.OffsetDateTime o) {
            return o.toInstant();
        }
        return value instanceof Instant i ? i : null;
    }

    private static List<String> snakes(List<String> in) {
        return nz(in).stream().filter(Objects::nonNull).map(s -> s.strip().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "")).filter(s -> !s.isEmpty()).toList();
    }

    private static List<String> sorted(List<String> in) {
        return nz(in).stream().filter(Objects::nonNull).distinct().sorted().toList();
    }

    private static <T> List<T> nz(List<T> in) {
        return in == null ? List.of() : in;
    }
}
