package com.isc.edrak.enrichment;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.domain.DomainGuard;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.knowledge.KnowledgeEntryRepository;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.pain.PainNotFoundException;
import com.isc.edrak.pain.PainRepository;
import com.isc.edrak.pain.PainVersionRepository;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.transaction.TransactionPatternRepository;
import com.isc.edrak.transaction.TransactionPatternVersionRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Asks an external advisor about ISC's experiences — similar experiences
 * around the world, related knowledge, a draft of a person's rough idea — and
 * never makes anyone wait for the answer (the owner's decisions of 13 and
 * 14 October 2026; ADR-053 and its amendment 1).
 *
 * <p>Every entry point here does local work only and returns: it checks who
 * is asking, whether Helix is configured (409), whether the experience may
 * leave (the ceiling, 422, kept as REFUSED), and whether the queue has room
 * (a FAILED "queue full" request otherwise); then it records the request
 * PENDING, commits, {@code tell}s the actors, and answers. Helix is asked
 * later, on the actors' own threads, by {@link EnrichmentWorker}; what it says
 * is filed then as Helix's suggestions ({@code SUG-}), or — a person's draft,
 * transaction patterns — proposed at 0.5, from EXTERNAL_AGENT, in the asker's
 * name. The
 * caller reads how it went by polling {@link #get}.
 */
@Service
public class EnrichmentService {

    public static final String ACTION_REQUESTED = "ENRICHMENT_REQUESTED";
    public static final String ACTION_READ = "ENRICHMENTS_READ";
    public static final String OBJECT_ENRICHMENT = "ENRICHMENT_REQUEST";
    static final int NAME_CHARS = 200;
    static final int INTENT_CHARS = 2000;
    static final int NOTES_CHARS = 4000;
    public static final int LIST_DEFAULT = 50;
    public static final int LIST_MAX = 200;

    private final ExternalAdvisor advisor;
    private final EnrichmentProperties properties;
    private final EnrichmentDispatcher dispatcher;
    private final ExperienceLifecycleService experiences;
    private final ExperienceRepository experienceRepository;
    private final ExperienceVersionRepository experienceVersions;
    private final PainRepository painRepository;
    private final PainVersionRepository painVersions;
    private final KnowledgeEntryRepository knowledgeEntries;
    private final KnowledgeVersionRepository knowledgeVersions;
    private final TransactionPatternRepository patternRepository;
    private final TransactionPatternVersionRepository patternVersions;
    private final EnrichmentRequestRepository requests;
    private final EnrichmentSuggestionRepository suggestions;
    private final DomainGuard domainGuard;
    private final PublicIdSequence publicIds;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final TransactionTemplate readOnly;
    private final Clock clock;
    /** Reads the words of the suggestions a request filed (V099); null in unit tests that read none. */
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public EnrichmentService(ExternalAdvisor advisor, EnrichmentProperties properties, EnrichmentDispatcher dispatcher,
                             ExperienceLifecycleService experiences, ExperienceRepository experienceRepository,
                             ExperienceVersionRepository experienceVersions, PainRepository painRepository,
                             PainVersionRepository painVersions, KnowledgeEntryRepository knowledgeEntries,
                             KnowledgeVersionRepository knowledgeVersions,
                             TransactionPatternRepository patternRepository,
                             TransactionPatternVersionRepository patternVersions, EnrichmentRequestRepository requests,
                             EnrichmentSuggestionRepository suggestions, DomainGuard domainGuard,
                             PublicIdSequence publicIds, AuditService audit, PlatformTransactionManager transactions,
                             Clock clock, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.patternRepository = patternRepository;
        this.patternVersions = patternVersions;
        this.advisor = advisor;
        this.properties = properties;
        this.dispatcher = dispatcher;
        this.experiences = experiences;
        this.experienceRepository = experienceRepository;
        this.experienceVersions = experienceVersions;
        this.painRepository = painRepository;
        this.painVersions = painVersions;
        this.knowledgeEntries = knowledgeEntries;
        this.knowledgeVersions = knowledgeVersions;
        this.requests = requests;
        this.suggestions = suggestions;
        this.domainGuard = domainGuard;
        this.publicIds = publicIds;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
        this.clock = clock;
    }

    /**
     * Whether enrichment can be asked from here (and if not, which variable is
     * missing), whether EdrakQi asks on its own, how much it may ask in an
     * hour, and how many requests wait and run now.
     *
     * @param autoPerHour       experiences, drafts' gaps and conversations, an hour
     * @param painWeightPerHour pains weighed, an hour, apart from {@code autoPerHour}
     * @param helixPerHour      the most Helix is asked automatically in an hour: the two together
     */
    public record Status(boolean configured, String endpoint, String tool, String reason, boolean auto,
                         int autoPerHour, int queued, int running, int painWeightPerHour, int helixPerHour) {

        public Status(boolean configured, String endpoint, String tool, String reason, boolean auto, int autoPerHour,
                      int queued, int running) {
            this(configured, endpoint, tool, reason, auto, autoPerHour, queued, running, 0, autoPerHour);
        }
    }

    /** Where the advisor says a suggestion is found: its words, shown as plain text. */
    public record Place(String organisation, String country) {
    }

    public record ProposedExperience(String ref, String code, String name, long version, List<Place> seenIn) {

        public ProposedExperience(String ref, String code, String name, long version) {
            this(ref, code, name, version, List.of());
        }
    }

    public record ProposedPain(String ref, String statement, long version, List<Place> seenIn) {

        public ProposedPain(String ref, String statement, long version) {
            this(ref, statement, version, List.of());
        }
    }

    public record ProposedKnowledge(String ref, String title, long version, List<Place> seenIn) {
    }

    /** A transaction pattern an outside agent suggested (ADR-053 amendment 2), linked to the experience asked about. */
    public record ProposedTransactionPattern(String ref, String name, long version, List<Place> seenIn) {
    }

    /**
     * What an outside agent said of a pain not on the list (ADR-053 amendment
     * 2): its judgements, each null when it made none, and that the weighing
     * is PROPOSED at 0.5 — a suggestion on the pain, never its confirmation.
     * The pain's own state is unchanged by it.
     *
     * @param importance HIGH, MEDIUM or LOW
     */
    public record PainWeight(String painRef, long painVersion, String statement, Boolean reportedWorldwide,
                             String importance, Boolean real, Boolean core, List<String> similarPains,
                             String reasoning, String state, BigDecimal confidence, List<Place> seenIn) {
    }

    /** A person's rough idea of an experience, for Helix to draft. */
    public record Idea(String name, String intent, String areaCode, String notes) {
    }

    /**
     * One of Helix's suggestions a request filed (V099): never a proposal, never confirmable. It reaches the record
     * only when a person says it in their own words and an agent proposes those words citing it.
     *
     * @param kind PAIN, EXPERIENCE or KNOWLEDGE
     */
    public record Suggested(String ref, String kind, String text, List<Place> seenIn) {
    }

    /** One request as a reader sees it, with what it proposed and what it suggested. */
    public record Result(String publicId, String kind, String trigger, String experienceRef, String areaCode,
                         String endpoint, String tool, String status, String failure, String requestedBy,
                         Instant requestedAt, Instant startedAt, Instant finishedAt, String externalThreadId,
                         List<ProposedExperience> proposedExperiences, List<ProposedPain> proposedPains,
                         List<ProposedKnowledge> proposedKnowledge, int skipped, String painRef,
                         List<ProposedTransactionPattern> proposedTransactionPatterns, List<PainWeight> painWeights,
                         List<Suggested> suggestions) {

        public Result(String publicId, String kind, String trigger, String experienceRef, String areaCode,
                      String endpoint, String tool, String status, String failure, String requestedBy,
                      Instant requestedAt, Instant startedAt, Instant finishedAt, String externalThreadId,
                      List<ProposedExperience> proposedExperiences, List<ProposedPain> proposedPains,
                      List<ProposedKnowledge> proposedKnowledge, int skipped, String painRef,
                      List<ProposedTransactionPattern> proposedTransactionPatterns, List<PainWeight> painWeights) {
            this(publicId, kind, trigger, experienceRef, areaCode, endpoint, tool, status, failure, requestedBy,
                    requestedAt, startedAt, finishedAt, externalThreadId, proposedExperiences, proposedPains,
                    proposedKnowledge, skipped, painRef, proposedTransactionPatterns, painWeights, List.of());
        }

        public Result(String publicId, String kind, String trigger, String experienceRef, String areaCode,
                      String endpoint, String tool, String status, String failure, String requestedBy,
                      Instant requestedAt, Instant startedAt, Instant finishedAt, String externalThreadId,
                      List<ProposedExperience> proposedExperiences, List<ProposedPain> proposedPains,
                      List<ProposedKnowledge> proposedKnowledge, int skipped) {
            this(publicId, kind, trigger, experienceRef, areaCode, endpoint, tool, status, failure, requestedBy,
                    requestedAt, startedAt, finishedAt, externalThreadId, proposedExperiences, proposedPains,
                    proposedKnowledge, skipped, null, List.of(), List.of());
        }
    }

    public Status status() {
        var readiness = advisor.readiness();
        return new Status(readiness.configured(), advisor.name(), advisor.channel(),
                readiness.configured() ? null : readiness.reason(), properties.auto() && readiness.configured(),
                properties.autoPerHour(), dispatcher.queued(), dispatcher.running(), properties.painWeightPerHour(),
                properties.helixPerHour());
    }

    // ---- asking ------------------------------------------------------------------

    /**
     * A person asks about one experience: SIMILAR_EXPERIENCES, KNOWLEDGE or TRANSACTION_PATTERNS.
     * Returns the request as recorded — PENDING, or FAILED when the queue had
     * no room — without waiting for the advisor.
     */
    public Result request(String experienceRef, EnrichmentKind kind, CallerIdentity caller) {
        var asked = kind == null ? EnrichmentKind.SIMILAR_EXPERIENCES : kind;
        if (asked == EnrichmentKind.MANUFACTURE) {
            throw new IllegalArgumentException("A draft is asked for with an idea, not about an experience on the "
                    + "record: POST /api/v1/enrichments/manufacture.");
        }
        if (asked == EnrichmentKind.PAIN_WEIGHT) {
            throw new IllegalArgumentException("A weight is asked about a pain not on the list, and EdrakQi asks it "
                    + "itself when one is brought; it is not asked about an experience.");
        }
        if (asked == EnrichmentKind.PAIN_RANK) {
            throw new IllegalArgumentException("A ranking is of confirmed pains competing with each other, and "
                    + "EdrakQi asks it itself once a pain is weighed (ADR-090); it is not asked about an experience.");
        }
        if (asked == EnrichmentKind.PAIN_LINK) {
            throw new IllegalArgumentException("Whether a pain is felt in an experience is asked about the link, and "
                    + "EdrakQi asks it itself (owner, 3 December 2026); it is not asked about an experience.");
        }
        if (asked == EnrichmentKind.DOMAIN_DEFINITION) {
            throw new IllegalArgumentException("Whether a proposed domain is a real area of business is asked about the "
                    + "domain, and EdrakQi asks it itself (owner, 28 November 2026); it is not asked about an experience.");
        }
        if (asked == EnrichmentKind.PERSONA_DEFINITION) {
            throw new IllegalArgumentException("A persona's definition is asked about a persona a held pain names, "
                    + "and EdrakQi asks it itself (owner, 9 November 2026); it is not asked about an experience.");
        }
        if (asked == EnrichmentKind.FACETS) {
            throw new IllegalArgumentException("EdrakQi asks about an experience's missing facets itself, in the "
                    + "background of the conversation that presses for them; ask for KNOWLEDGE instead.");
        }
        if (asked == EnrichmentKind.FACET_DRAFT) {
            throw new IllegalArgumentException("EdrakQi asks Helix to draft a confirmed experience's missing facets "
                    + "itself, when its manufacturing engine finds them (ADR-093); ask for KNOWLEDGE instead.");
        }
        requireProposeScope(caller, Map.of("experience", String.valueOf(experienceRef)));
        requireConfigured();
        var source = readOnly.execute(status -> source(experienceRef, caller));
        var now = clock.instant();
        if (!properties.admits(source.classification())) {
            var why = aboveCeiling(source, properties);
            var refused = tx.execute(status -> requests.save(personRow(asked, source, null, null, caller, now,
                    EnrichmentStatus.REFUSED, why)));
            audit.recordDenied(caller, ACTION_REQUESTED, OBJECT_ENRICHMENT, refused.getId(), refused.getPublicId(),
                    null, Map.of("reason", "above the enrichment ceiling", "experience", source.experienceRef(),
                            "kind", asked.name(), "classification", String.valueOf(source.classification()),
                            "ceiling", properties.ceiling().name()));
            throw new EnrichmentRefusedException(bare(refused, source.experienceRef()));
        }
        return admit(personRow(asked, source, null, null, caller, now, EnrichmentStatus.PENDING, null),
                source.experienceRef());
    }

    /**
     * A person asks Helix to draft an experience from their rough idea. The
     * area must be one ISC governs; the words are theirs, sent fenced as
     * quoted data. Returns PENDING (or FAILED, queue full) at once.
     */
    /** No experience without a pain (11 December 2026); absent only where no context wires it. */
    private com.isc.edrak.experience.PainFirst painFirst;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPainFirst(com.isc.edrak.experience.PainFirst painFirst) {
        this.painFirst = painFirst;
    }

    public Result manufacture(Idea idea, CallerIdentity caller) {
        if (idea == null) {
            throw new IllegalArgumentException("A draft needs at least a name and an area.");
        }
        requireProposeScope(caller, Map.of("area", String.valueOf(idea.areaCode())));
        // An idea is not a pain: EdrakQi manufactures no experience before its pain is on the record (the owner's
        // rule, 11 December 2026). Never used on production; held shut while the rule holds.
        if (painFirst != null && painFirst.required()) {
            throw new com.isc.edrak.experience.PainFirst.PainRequiredException(null, null);
        }
        var name = required(idea.name(), "name", NAME_CHARS);
        var area = required(idea.areaCode(), "areaCode", 64);
        var intent = optional(idea.intent(), "intent", INTENT_CHARS);
        var notes = optional(idea.notes(), "notes", NOTES_CHARS);
        requireConfigured();
        domainGuard.requireGoverned(List.of(area));
        var input = new LinkedHashMap<String, Object>();
        input.put("name", name);
        if (intent != null) {
            input.put("intent", intent);
        }
        input.put("areaCode", area);
        if (notes != null) {
            input.put("notes", notes);
        }
        return admit(personRow(EnrichmentKind.MANUFACTURE, null, area, input, caller, clock.instant(),
                EnrichmentStatus.PENDING, null), null);
    }

    /** Article 11 as it stands, when the constitution is wired; null in narrow tests: every statement may go. */
    private com.isc.edrak.pain.AdvisorDisclosure disclosure;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDisclosure(com.isc.edrak.pain.AdvisorDisclosure disclosure) {
        this.disclosure = disclosure;
    }

    /** The fewest characters a focus may be: a question, not a word. */
    static final int FOCUS_MIN_CHARS = 20;

    /**
     * A person with authority asks Helix how experiences elsewhere that failed the same way as this pain were repaired,
     * with a focus of ISC's own (the owner, 13 November 2026: "send the three Helix repair requests"; the EXP-97 design
     * review needed cases the automatic question, asked once per pain version, could not ask for). Asked about the
     * pain's latest live version, under the same Article 11 and ceiling as the automatic ask; not under its hourly
     * allowance, and not once only: a person decides each one. The focus is ISC's question and is sent as quoted data
     * after the pain's fence, never inside it; a person must not put the expert's words in it (Article 11).
     */
    public Result repairs(String painRef, String focus, CallerIdentity caller) {
        var ref = painRef == null ? "" : painRef.strip().toUpperCase(java.util.Locale.ROOT);
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            audit.recordDenied(caller, ACTION_REQUESTED, OBJECT_ENRICHMENT, null, null, null,
                    Map.of("pain", ref, "kind", EnrichmentKind.REPAIRED_EXPERIENCES.name(),
                            "reason", "a focused repair question is asked by a person holding "
                                    + CallerIdentity.SCOPE_VALIDATE));
            throw new NotAuthorizedException("A focused repair question is asked by a person holding the %s scope."
                    .formatted(CallerIdentity.SCOPE_VALIDATE));
        }
        var asked = optional(focus, "focus", EnrichmentPrompt.FOCUS_CHARS);
        if (asked == null || asked.codePointCount(0, asked.length()) < FOCUS_MIN_CHARS) {
            throw new IllegalArgumentException("A focused repair question needs a focus of at least %d characters: "
                    .formatted(FOCUS_MIN_CHARS) + "ISC's own question, never the expert's words.");
        }
        requireConfigured();
        var version = readOnly.execute(status -> {
            var pain = painRepository.findByPublicId(ref)
                    .filter(p -> p.getArchivedAt() == null && p.getMergedInto() == null)
                    .orElseThrow(() -> new PainNotFoundException(painRef));
            return painVersions.findByPainIdOrderByVersionDesc(pain.getId()).stream()
                    .filter(v -> v.getState() == LifecycleState.PROPOSED || v.getState() == LifecycleState.CONFIRMED)
                    .filter(v -> visible(caller, v.getClassification(), v.getState()))
                    .findFirst().orElseThrow(() -> new PainNotFoundException(painRef));
        });
        var confirmed = version.getState() == LifecycleState.CONFIRMED;
        if (disclosure != null && !disclosure.mayBeWeighed(ref, confirmed)) {
            audit.recordDenied(caller, ACTION_REQUESTED, OBJECT_ENRICHMENT, null, null, null,
                    Map.of("pain", ref, "kind", EnrichmentKind.REPAIRED_EXPERIENCES.name(),
                            "reason", "the Article 11 in force does not let its statement go"));
            throw new IllegalStateException(ref + " is not asked about: the Article 11 in force does not let its "
                    + "statement go to the external advisor.");
        }
        if (!properties.admits(version.getClassification())) {
            audit.recordDenied(caller, ACTION_REQUESTED, OBJECT_ENRICHMENT, null, null, null,
                    Map.of("pain", ref, "kind", EnrichmentKind.REPAIRED_EXPERIENCES.name(),
                            "reason", "above the enrichment ceiling"));
            throw new IllegalStateException("%s v%d is %s; EdrakQi describes nothing above %s to an outside agent."
                    .formatted(ref, version.getVersion(), version.getClassification(), properties.ceiling()));
        }
        var input = new LinkedHashMap<String, Object>();
        input.put("painRef", ref);
        input.put("painVersion", version.getVersion());
        input.put("focus", asked);
        input.put("promptRevision", EnrichmentPrompt.PROMPT_REVISION);
        return admit(personRow(EnrichmentKind.REPAIRED_EXPERIENCES, null, version.getAreaCode(), input, caller,
                clock.instant(), EnrichmentStatus.PENDING, null), null);
    }

    /**
     * Records the request and hands it over: FAILED at once when the queue is
     * full, otherwise PENDING, committed, then told to the actors.
     */
    private Result admit(EnrichmentRequest row, String experienceRef) {
        if (dispatcher.full()) {
            row.failed(com.isc.edrak.enrichment.actor.EnrichmentSupervisor.QUEUE_FULL, null, null, clock.instant());
            var failed = tx.execute(status -> {
                var saved = requests.save(row);
                audit.recordFailed(EnrichmentWorker.callerOf(saved.getRequester(), saved.getRequestedBy()),
                        ACTION_REQUESTED, OBJECT_ENRICHMENT, saved.getId(), saved.getPublicId(), null,
                        Map.of("kind", saved.getKind().name(), "failure", saved.getFailure()));
                return saved;
            });
            return bare(failed, experienceRef);
        }
        var saved = tx.execute(status -> requests.save(row));
        // Committed: only now may an actor look for it.
        dispatcher.enqueue(saved.getId());
        return bare(saved, experienceRef);
    }

    private EnrichmentRequest personRow(EnrichmentKind kind, EnrichmentWorker.Source source, String area,
                                        Map<String, Object> input, CallerIdentity caller, Instant at,
                                        EnrichmentStatus status, String failure) {
        return new EnrichmentRequest(publicIds.nextEnrichmentPublicId(), kind, EnrichmentTrigger.PERSON,
                source == null ? null : source.experienceId(), source == null ? null : source.version(), area,
                input, EnrichmentWorker.requesterOf(caller), null, advisor.name(), advisor.channel(),
                caller.subject(), at, status, failure);
    }

    static String aboveCeiling(EnrichmentWorker.Source source, EnrichmentProperties properties) {
        return ("%s v%d is %s; EdrakQi describes nothing above %s to an outside agent "
                + "(edrak.enrichment.ceiling).").formatted(source.experienceRef(), source.version(),
                source.classification(), properties.ceiling());
    }

    // ---- reading -----------------------------------------------------------------

    /** One request, for polling. Not audited per poll: it holds no knowledge, only how a request went. */
    public Result get(String publicId, CallerIdentity caller) {
        return readOnly.execute(status -> {
            var row = requests.findByPublicId(publicId)
                    .orElseThrow(() -> new EnrichmentNotFoundException(publicId));
            var experienceRef = visibleSubject(row, caller)
                    .orElseThrow(() -> new EnrichmentNotFoundException(publicId));
            return result(row, experienceRef.orElse(null), caller);
        });
    }

    /** Every request made about this experience, newest first, with what each proposed. */
    public List<Result> history(String experienceRef, CallerIdentity caller) {
        var out = readOnly.execute(status -> {
            var experience = experiences.require(experienceRef);
            requireVisible(experience.getId(), experienceRef, caller);
            return requests.findByExperienceIdOrderByRequestedAtDesc(experience.getId()).stream()
                    .map(row -> result(row, experience.getPublicId(), caller)).toList();
        });
        audit.recordRead(caller, ACTION_READ, OBJECT_ENRICHMENT, null, null, null,
                Map.of("experience", experienceRef, "returned", out.size()));
        return out;
    }

    /**
     * Every weighing asked about this pain (PAIN_WEIGHT), newest first, with
     * what each said — a suggestion on the pain, never its confirmation.
     */
    public List<Result> painHistory(String painRef, CallerIdentity caller) {
        var out = readOnly.execute(status -> {
            var ref = painRef == null ? "" : painRef.strip().toUpperCase(java.util.Locale.ROOT);
            var pain = painRepository.findByPublicId(ref).orElseThrow(() -> new PainNotFoundException(painRef));
            var visible = painVersions.findByPainIdOrderByVersionDesc(pain.getId()).stream()
                    .anyMatch(v -> caller.mayRead(v.getClassification()));
            if (!visible) {
                throw new PainNotFoundException(painRef);
            }
            return requests.findPainWeights(pain.getPublicId()).stream()
                    .filter(row -> visibleSubject(row, caller).isPresent())
                    .map(row -> result(row, null, caller)).toList();
        });
        audit.recordRead(caller, ACTION_READ, OBJECT_ENRICHMENT, null, null, null,
                Map.of("pain", String.valueOf(painRef), "returned", out.size()));
        return out;
    }

    /**
     * The most recent requests, for an administrator: validators only. A
     * request about an experience the reader may not see is left out.
     */
    public List<Result> recent(EnrichmentStatus status, EnrichmentTrigger trigger, Integer limit, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            audit.recordDenied(caller, ACTION_READ, OBJECT_ENRICHMENT, null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_VALIDATE));
            throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_VALIDATE));
        }
        var size = limit == null ? LIST_DEFAULT : Math.max(1, Math.min(LIST_MAX, limit));
        var out = readOnly.execute(s -> {
            var rows = new ArrayList<Result>();
            for (var row : requests.recent(status, trigger, PageRequest.of(0, size))) {
                visibleSubject(row, caller).ifPresent(ref -> rows.add(result(row, ref.orElse(null), caller)));
            }
            return rows;
        });
        var detail = new LinkedHashMap<String, Object>();
        detail.put("returned", out.size());
        detail.put("status", String.valueOf(status));
        detail.put("trigger", String.valueOf(trigger));
        audit.recordRead(caller, ACTION_READ, OBJECT_ENRICHMENT, null, null, null, detail);
        return out;
    }

    /**
     * Whether the reader may see this request: the outer optional is empty
     * when not; the inner one is the experience's public id, absent for a
     * draft (whose subject is an area, readable by anyone who may read
     * proposals).
     */
    private Optional<Optional<String>> visibleSubject(EnrichmentRequest row, CallerIdentity caller) {
        if (row.getKind() == EnrichmentKind.PAIN_WEIGHT) {
            // About a pain: whoever may read proposals (or asked), and only when the pain itself is readable.
            var mayAsk = caller.mayReadProposals() || caller.subject().equals(row.getRequestedBy());
            var readable = painRepository.findByPublicId(String.valueOf(painRefOf(row)))
                    .map(p -> painVersions.findByPainIdOrderByVersionDesc(p.getId()).stream()
                            .anyMatch(v -> caller.mayRead(v.getClassification())))
                    .orElse(false);
            return mayAsk && readable ? Optional.of(Optional.empty()) : Optional.empty();
        }
        if (row.getExperienceId() == null) {
            return caller.mayReadProposals() || caller.subject().equals(row.getRequestedBy())
                    ? Optional.of(Optional.empty()) : Optional.empty();
        }
        var experience = experienceRepository.findById(row.getExperienceId()).orElse(null);
        if (experience == null) {
            return Optional.empty();
        }
        var visible = experienceVersions.findByExperienceIdOrderByVersionAsc(row.getExperienceId()).stream()
                .anyMatch(v -> caller.mayRead(v.getClassification()));
        return visible ? Optional.of(Optional.of(experience.getPublicId())) : Optional.empty();
    }

    // ---- the steps ---------------------------------------------------------------

    private EnrichmentWorker.Source source(String experienceRef, CallerIdentity caller) {
        var experience = experiences.require(experienceRef);
        var version = sourceVersion(experience.getId())
                .orElseThrow(() -> new ExperienceNotFoundException(experienceRef));
        if (!caller.mayRead(version.getClassification())
                || (version.getState() == LifecycleState.PROPOSED && !caller.mayReadProposals())) {
            throw new ExperienceNotFoundException(experienceRef);
        }
        return EnrichmentWorker.sourceOf(version);
    }

    /** The confirmed version, else the latest that is still a live design (proposed). */
    private Optional<ExperienceVersion> sourceVersion(UUID experienceId) {
        var confirmed = experienceVersions.findByExperienceIdAndState(experienceId, LifecycleState.CONFIRMED);
        if (confirmed.isPresent()) {
            return confirmed;
        }
        return experienceVersions.findByExperienceIdOrderByVersionAsc(experienceId).stream()
                .filter(v -> v.getState() == LifecycleState.PROPOSED)
                .max(Comparator.comparingLong(ExperienceVersion::getVersion));
    }

    private void requireVisible(UUID experienceId, String experienceRef, CallerIdentity caller) {
        var visible = experienceVersions.findByExperienceIdOrderByVersionAsc(experienceId).stream()
                .anyMatch(v -> caller.mayRead(v.getClassification()));
        if (!visible) {
            throw new ExperienceNotFoundException(experienceRef);
        }
    }

    /** The pain a PAIN_WEIGHT request is about; null for every other kind. */
    private static String painRefOf(EnrichmentRequest row) {
        if (row.getInput() == null || (row.getKind() != EnrichmentKind.PAIN_WEIGHT
                && row.getKind() != EnrichmentKind.REPAIRED_EXPERIENCES && row.getKind() != EnrichmentKind.ADAPTATION)) {
            return null;
        }
        var ref = row.getInput().get("painRef");
        return ref == null ? null : String.valueOf(ref);
    }

    /** A request just recorded: nothing proposed yet. */
    private Result bare(EnrichmentRequest row, String experienceRef) {
        return new Result(row.getPublicId(), row.getKind().name(), row.getTrigger().name(), experienceRef,
                row.getAreaCode(), row.getEndpointName(), row.getTool(), row.getStatus().name(), row.getFailure(),
                row.getRequestedBy(), row.getRequestedAt(), row.getStartedAt(), row.getFinishedAt(),
                row.getExternalThreadId(), List.of(), List.of(), List.of(), row.getSkipped(), painRefOf(row),
                List.of(), List.of());
    }

    /**
     * What a request proposed: exactly the objects and versions its
     * suggestions name, with where the advisor says each is found. A request
     * from before V072 has no suggestions and is read by its {@code ENR-}
     * reference, as it was. Only what the reader may see is listed.
     */
    private Result result(EnrichmentRequest row, String experienceRef, CallerIdentity caller) {
        var proposedExperiences = new ArrayList<ProposedExperience>();
        var proposedPains = new ArrayList<ProposedPain>();
        var proposedKnowledge = new ArrayList<ProposedKnowledge>();
        var proposedPatterns = new ArrayList<ProposedTransactionPattern>();
        var weights = new ArrayList<PainWeight>();
        var suggested = new ArrayList<Suggested>();
        var traced = suggestions.findByRequestIdOrderByObjectKindAscPositionAsc(row.getId());
        var filed = filedSuggestions(traced, caller);
        if (traced.isEmpty()) {
            experienceVersions.findByOriginRefOrderByCreatedAtAsc(row.getPublicId()).stream()
                    .filter(v -> visible(caller, v.getClassification(), v.getState()))
                    .forEach(v -> proposedExperiences.add(new ProposedExperience(v.getExperience().getPublicId(),
                            v.getExperience().getCode(), v.getName(), v.getVersion())));
            painVersions.findByOriginRefOrderByProposedAtAsc(row.getPublicId()).stream()
                    .filter(v -> visible(caller, v.getClassification(), v.getState()))
                    .forEach(v -> proposedPains.add(new ProposedPain(v.getPain().getPublicId(), v.getStatement(),
                            v.getVersion())));
        }
        for (var s : traced) {
            var places = s.getSeenIn().stream().map(m -> new Place(m.get("organisation"), m.get("country"))).toList();
            switch (s.getObjectKind()) {
                case EXPERIENCE -> experienceRepository.findByPublicId(s.getObjectRef())
                        .flatMap(e -> experienceVersions.findByExperienceIdAndVersion(e.getId(), s.getObjectVersion()))
                        .filter(v -> visible(caller, v.getClassification(), v.getState()))
                        .ifPresent(v -> proposedExperiences.add(new ProposedExperience(s.getObjectRef(),
                                v.getExperience().getCode(), v.getName(), v.getVersion(), places)));
                case PAIN -> painRepository.findByPublicId(s.getObjectRef())
                        .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), s.getObjectVersion()))
                        .filter(v -> visible(caller, v.getClassification(), v.getState()))
                        .ifPresent(v -> proposedPains.add(new ProposedPain(s.getObjectRef(), v.getStatement(),
                                v.getVersion(), places)));
                case KNOWLEDGE -> knowledgeEntries.findByPublicId(s.getObjectRef())
                        .flatMap(k -> knowledgeVersions.findByEntryIdAndVersion(k.getId(), s.getObjectVersion()))
                        .filter(v -> visible(caller, v.getClassification(), v.getState()))
                        .ifPresent(v -> proposedKnowledge.add(new ProposedKnowledge(s.getObjectRef(), v.getTitle(),
                                v.getVersion(), places)));
                case TRANSACTION_PATTERN -> patternRepository.findByPublicId(s.getObjectRef())
                        .flatMap(p -> patternVersions.findByPatternIdAndVersion(p.getId(), s.getObjectVersion()))
                        .filter(v -> visible(caller, v.getClassification(), v.getState()))
                        .ifPresent(v -> proposedPatterns.add(new ProposedTransactionPattern(s.getObjectRef(),
                                v.getName(), v.getVersion(), places)));
                case PAIN_WEIGHT -> painRepository.findByPublicId(s.getObjectRef())
                        .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), s.getObjectVersion()))
                        .filter(v -> caller.mayRead(v.getClassification()))
                        .ifPresent(v -> weights.add(weightOf(s, v.getStatement(), places)));
                case SUGGESTION -> {
                    var f = filed.get(s.getObjectRef());
                    if (f != null) {
                        suggested.add(new Suggested(s.getObjectRef(), f[0], f[1], places));
                    }
                }
            }
        }
        return new Result(row.getPublicId(), row.getKind().name(), row.getTrigger().name(), experienceRef,
                row.getAreaCode(), row.getEndpointName(), row.getTool(), row.getStatus().name(), row.getFailure(),
                row.getRequestedBy(), row.getRequestedAt(), row.getStartedAt(), row.getFinishedAt(),
                row.getExternalThreadId(), List.copyOf(proposedExperiences), List.copyOf(proposedPains),
                List.copyOf(proposedKnowledge), row.getSkipped(), painRefOf(row), List.copyOf(proposedPatterns),
                List.copyOf(weights), List.copyOf(suggested));
    }

    /**
     * The kind and words of the suggestions a request filed, by {@code SUG-}, for a reader who may see them: one who
     * may read proposals, cleared for each one's classification, as the suggestion register reads them.
     */
    private Map<String, String[]> filedSuggestions(List<EnrichmentSuggestion> traced, CallerIdentity caller) {
        var refs = traced.stream().filter(s -> s.getObjectKind() == EnrichmentSuggestion.ObjectKind.SUGGESTION)
                .map(EnrichmentSuggestion::getObjectRef).toList();
        if (refs.isEmpty() || jdbc == null || !caller.mayReadProposals()) {
            return Map.of();
        }
        var out = new java.util.HashMap<String, String[]>();
        jdbc.query("SELECT public_id, kind, text, classification FROM helix_suggestion WHERE public_id = ANY (?)",
                rs -> {
                    if (caller.mayRead(Classification.valueOf(rs.getString("classification")))) {
                        out.put(rs.getString("public_id"), new String[]{rs.getString("kind"), rs.getString("text")});
                    }
                }, (Object) refs.toArray(String[]::new));
        return out;
    }

    private static PainWeight weightOf(EnrichmentSuggestion s, String statement, List<Place> places) {
        var w = s.getWeight() == null ? Map.<String, Object>of() : s.getWeight();
        var similar = w.get("similarPains") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : List.<String>of();
        var confidence = w.get("confidence") instanceof Number n
                ? new BigDecimal(n.toString()) : com.isc.edrak.common.ExternalSuggestion.CONFIDENCE;
        return new PainWeight(s.getObjectRef(), s.getObjectVersion(), statement, bool(w.get("reportedWorldwide")),
                w.get("importance") == null ? null : String.valueOf(w.get("importance")), bool(w.get("real")),
                bool(w.get("core")), similar, w.get("reasoning") == null ? null : String.valueOf(w.get("reasoning")),
                String.valueOf(w.getOrDefault("state", "PROPOSED")), confidence, places);
    }

    private static Boolean bool(Object value) {
        return value instanceof Boolean b ? b : null;
    }

    private static boolean visible(CallerIdentity caller, Classification classification, LifecycleState state) {
        return caller.mayRead(classification) && (state != LifecycleState.PROPOSED || caller.mayReadProposals());
    }

    // ---- small rules -------------------------------------------------------------

    private void requireConfigured() {
        var readiness = advisor.readiness();
        if (!readiness.configured()) {
            throw new EnrichmentNotConfiguredException(readiness.reason());
        }
    }

    private static String required(String words, String field, int max) {
        var value = optional(words, field, max);
        if (value == null) {
            throw new IllegalArgumentException("A draft needs " + field + ".");
        }
        return value;
    }

    private static String optional(String words, String field, int max) {
        if (words == null || words.isBlank()) {
            return null;
        }
        var value = words.strip();
        if (value.codePointCount(0, value.length()) > max) {
            throw new IllegalArgumentException("%s is longer than %d characters.".formatted(field, max));
        }
        return value;
    }

    private void requireProposeScope(CallerIdentity caller, Map<String, Object> about) {
        if (caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            return;
        }
        var detail = new LinkedHashMap<String, Object>(about);
        detail.put("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE);
        audit.recordDenied(caller, ACTION_REQUESTED, OBJECT_ENRICHMENT, null, null, null, detail);
        throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
    }
}
