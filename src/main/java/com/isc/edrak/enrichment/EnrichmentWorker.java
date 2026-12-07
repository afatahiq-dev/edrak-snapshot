package com.isc.edrak.enrichment;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ExternalSuggestion;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.directed.Phrases;
import com.isc.edrak.enrichment.actor.EnrichmentWork;
import com.isc.edrak.enrichment.actor.RateWindow;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceOrigin;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.experience.ProposeExperienceCommand;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.knowledge.KnowledgeType;
import com.isc.edrak.pain.PainOrigin;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.pain.PainRepository;
import com.isc.edrak.pain.PainVersion;
import com.isc.edrak.pain.PainVersionRepository;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import com.isc.edrak.suggestion.SuggestionKind;
import com.isc.edrak.transaction.TransactionPatternRegister;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What the enrichment actors do (ADR-053 amendment 1): run a recorded request
 * against the advisor, decide on automatic requests, fail what the queue could
 * not hold, and pick up after a restart. Every method here blocks and is
 * called only from an actor — never from a request thread, a chat turn, a tool
 * call or an outbox transaction.
 *
 * <p>The rules that bite while a request runs, in order:
 * <ol>
 *   <li><strong>Claimed once.</strong> Only a PENDING request is run; it
 *       becomes RUNNING in its own transaction before the advisor is asked,
 *       so a second offer of the same request finds nothing to do.</li>
 *   <li><strong>The question is fenced.</strong> Whatever ISC's people wrote —
 *       an experience, a person's rough idea — goes out as quoted data
 *       ({@link EnrichmentPrompt}).</li>
 *   <li><strong>No transaction is held while Helix thinks.</strong></li>
 *   <li><strong>The answer is data.</strong> {@link EnrichmentAnswerReader}
 *       takes only the fields asked for, as strings, and follows nothing.</li>
 *   <li><strong>Suggestions, not proposals</strong> (the owner, 18 October
 *       2026). Similar experiences, their pains, knowledge, transaction
 *       patterns and a draft's challenges are filed in the
 *       {@link HelixSuggestionRegister} as {@code SUG-}: they guide Labeeb and
 *       Nawaar, and reach the owner only when a person says them in their own
 *       words. What a person asked for — a MANUFACTURE draft — stays a
 *       proposal at 0.5 from EXTERNAL_AGENT. Both are made as whoever the request was for: the
 *       person who asked, or the system agent {@value #AUTOMATIC_AGENT} (read
 *       and propose, never validate). Each is recorded as an
 *       {@link EnrichmentSuggestion} with where in the world the advisor says
 *       it is found.</li>
 *   <li><strong>Every outcome is kept and audited</strong>, with the answer as
 *       written (capped) and the advisor's thread id.</li>
 * </ol>
 *
 * <p>Two kinds added by ADR-053 amendment 2 differ in one way each. A
 * TRANSACTION_PATTERNS request files each pattern as a suggestion (the
 * owner, 18 October 2026), its fields — parties, exchanges, steps, money
 * flow, settlement, trust and dispute rules, risk carriers — in the
 * suggestion's detail; it no longer proposes through the
 * {@link TransactionPatternRegister}. A PAIN_WEIGHT request proposes nothing: it records the advisor's
 * weighing as a suggestion on the pain, PROPOSED at 0.5, and leaves the pain
 * as it was.
 */
@Component
public class EnrichmentWorker implements EnrichmentWork {

    private static final Logger log = LoggerFactory.getLogger(EnrichmentWorker.class);

    /** The system agent automatic proposals are made by. */
    public static final String AUTOMATIC_AGENT = "edrakqi-enrichment";
    public static final String AUTOMATIC_REQUESTED_BY = AUTOMATIC_AGENT + " (automatic)";
    public static final String LIMIT_REACHED = "automatic limit reached";
    public static final String INTERRUPTED = "interrupted by a restart";
    /** Why an automatic request was asked when a composed draft asked it (fix 4, ADR-074), as the audit keeps it. */
    public static final String DRAFT_GAP = "a facet of a draft EdrakQi composed is missing (fix 4)";
    /** Why a request was asked in the background of a conversation (ADR-053 amendment 3), as the audit keeps it. */
    public static final String BACKGROUND = "asked in the background of a conversation (ADR-053 amendment 3)";
    /** Why the manufacturing engine asked (ADR-093), as the audit keeps it. */
    public static final String MANUFACTURING = "a confirmed experience waits on facets nothing fills (ADR-093)";
    /**
     * The kinds asked about an experience matched in a conversation, if not asked before, in this order. How value
     * changes hands is what EdrakQi is for (the owner: transaction patterns are the real value), so a matched
     * experience is asked about it too, not only after it is proposed or confirmed.
     */
    static final List<EnrichmentKind> MATCHED_KINDS = List.of(EnrichmentKind.SIMILAR_EXPERIENCES,
            EnrichmentKind.KNOWLEDGE, EnrichmentKind.TRANSACTION_PATTERNS);
    /**
     * How long a weighing makes another of a pain worded like it needless, and how long one past the allowance waits
     * to be asked again (ADR-053 amendment 2).
     */
    static final java.time.Duration PAIN_WEIGHT_DAY = java.time.Duration.ofHours(24);
    static final int ANSWER_BYTES = 64 * 1024;
    private static final int SLUG_CHARS = 48;
    /**
     * The kinds asked about an experience automatically, in this order. MANUFACTURE is a person's act only;
     * PAIN_WEIGHT is asked about a pain, when one is brought that is not on the list.
     */
    static final List<EnrichmentKind> AUTOMATIC_KINDS = List.of(EnrichmentKind.SIMILAR_EXPERIENCES,
            EnrichmentKind.KNOWLEDGE, EnrichmentKind.TRANSACTION_PATTERNS);

    /** The topics whose subject was kept from Helix, logged once each: {@code <sessionRef>#<topicVersion>}. */
    private final Set<String> withheldSubjects = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final ExternalAdvisor advisor;
    private final TransactionPatternRegister patterns;
    private final PainRepository painRepository;
    private final PainVersionRepository painVersions;
    private final EnrichmentProperties properties;
    private final ExperienceLifecycleService experiences;
    private final ExperienceRepository experienceRepository;
    private final ExperienceVersionRepository experienceVersions;
    private final PainRegister pains;
    private final KnowledgeLifecycleService knowledge;
    private final EnrichmentRequestRepository requests;
    private final EnrichmentSuggestionRepository suggestions;
    private final PublicIdSequence publicIds;
    /** Helix's answer said what ISC has or can deliver, which it is told never to (ADR-103 amendment 2, P3). */
    static final String ACTION_SPOKE_FOR_ISC = "HELIX_SPOKE_FOR_ISC";

    private final AuditService audit;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final HelixSuggestionRegister helixSuggestions;
    private final ConversationFocus focus;

    public EnrichmentWorker(ExternalAdvisor advisor, EnrichmentProperties properties,
                            ExperienceLifecycleService experiences, ExperienceRepository experienceRepository,
                            ExperienceVersionRepository experienceVersions, PainRegister pains,
                            KnowledgeLifecycleService knowledge, EnrichmentRequestRepository requests,
                            EnrichmentSuggestionRepository suggestions, PublicIdSequence publicIds,
                            AuditService audit, ObjectMapper json, PlatformTransactionManager transactions,
                            Clock clock) {
        this(advisor, properties, experiences, experienceRepository, experienceVersions, pains, knowledge, requests,
                suggestions, publicIds, audit, json, transactions, clock, event -> { }, null, null, null, null, null);
    }

    /**
     * @param events         where an answered request is announced ({@link EnrichmentAnswered}), so a directed
     *                       session whose map names the experience can take the suggestions into its pool
     *                       (BAIP-001 §13, ADR-057)
     * @param patterns       the transaction pattern register; since 18 October 2026 nothing here proposes to it
     * @param painRepository the pains PAIN_WEIGHT weighs, with {@code painVersions}
     * @param helixSuggestions where Helix's similar experiences, pains, knowledge, transaction patterns and a draft's challenges are
     *                       filed (owner, 18 October 2026): suggestions, never proposals
     * @param focus          what a conversation is about, for background enrichment (ADR-053 amendment 3); null when
     *                       nothing is asked in the background
     */
    @org.springframework.beans.factory.annotation.Autowired
    public EnrichmentWorker(ExternalAdvisor advisor, EnrichmentProperties properties,
                            ExperienceLifecycleService experiences, ExperienceRepository experienceRepository,
                            ExperienceVersionRepository experienceVersions, PainRegister pains,
                            KnowledgeLifecycleService knowledge, EnrichmentRequestRepository requests,
                            EnrichmentSuggestionRepository suggestions, PublicIdSequence publicIds,
                            AuditService audit, ObjectMapper json, PlatformTransactionManager transactions,
                            Clock clock, ApplicationEventPublisher events, TransactionPatternRegister patterns,
                            PainRepository painRepository, PainVersionRepository painVersions,
                            HelixSuggestionRegister helixSuggestions, ConversationFocus focus) {
        this.focus = focus;
        this.helixSuggestions = helixSuggestions;
        this.events = events;
        this.patterns = patterns;
        this.painRepository = painRepository;
        this.painVersions = painVersions;
        this.advisor = advisor;
        this.properties = properties;
        this.experiences = experiences;
        this.experienceRepository = experienceRepository;
        this.experienceVersions = experienceVersions;
        this.pains = pains;
        this.knowledge = knowledge;
        this.requests = requests;
        this.suggestions = suggestions;
        this.publicIds = publicIds;
        this.audit = audit;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    /** One Helix thread per experience or pain (ADR-053 amendment 4); null: every ask in a thread of its own. */
    private HelixThreads threads;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setThreads(HelixThreads threads) {
        this.threads = threads;
    }

    /**
     * The subject whose Helix thread an ask continues: the experience, or the pain weighed. None for a draft from a
     * person's idea or a conversation with no experience: those stay a thread of their own.
     */
    static String threadSubject(EnrichmentKind kind, String experienceRef, String painRef, boolean conversation) {
        return switch (kind) {
            case MANUFACTURE, PERSONA_DEFINITION, DOMAIN_DEFINITION, PAIN_LINK -> null; // only experiences and pains keep a thread (V115)
            case PAIN_WEIGHT, REPAIRED_EXPERIENCES, ADAPTATION -> painRef;
            default -> conversation ? null : experienceRef;
        };
    }

    // ---- who proposals are made as ---------------------------------------------

    /** The system agent automatic requests propose as: read and propose, never validate. */
    CallerIdentity automaticAgent() {
        return new CallerIdentity(AUTOMATIC_AGENT, ActorType.AGENT, AUTOMATIC_AGENT, "PLATFORM",
                properties.ceiling(), Set.of(CallerIdentity.SCOPE_READ, CallerIdentity.SCOPE_PROPOSE));
    }

    /** Who a request proposes as, kept on the row: never a credential, never more than the propose scope. */
    static Map<String, Object> requesterOf(CallerIdentity caller) {
        var out = new LinkedHashMap<String, Object>();
        out.put("subject", caller.subject());
        out.put("actorType", caller.actorType().name());
        if (caller.agentId() != null) {
            out.put("agentId", caller.agentId());
        }
        if (caller.function() != null) {
            out.put("function", caller.function());
        }
        out.put("clearance", caller.clearance().name());
        return out;
    }

    /** The requester rebuilt to propose with: read and propose only, whatever else they held when they asked. */
    static CallerIdentity callerOf(Map<String, Object> requester, String requestedBy) {
        if (requester == null) {
            return new CallerIdentity(requestedBy, ActorType.HUMAN, null, null, Classification.INTERNAL,
                    Set.of(CallerIdentity.SCOPE_READ, CallerIdentity.SCOPE_PROPOSE));
        }
        var agentId = requester.get("agentId");
        var function = requester.get("function");
        return new CallerIdentity(String.valueOf(requester.get("subject")),
                ActorType.valueOf(String.valueOf(requester.get("actorType"))),
                agentId == null ? null : String.valueOf(agentId),
                function == null ? null : String.valueOf(function),
                Classification.valueOf(String.valueOf(requester.get("clearance"))),
                Set.of(CallerIdentity.SCOPE_READ, CallerIdentity.SCOPE_PROPOSE));
    }

    // ---- running one request ----------------------------------------------------

    /** What a claimed request needs while it runs; no entity is held across the advisor's call. */
    private record Job(UUID id, String publicId, EnrichmentKind kind, EnrichmentTrigger trigger,
                       CallerIdentity caller, Source source, EnrichmentPrompt.Idea idea, PainSource pain,
                       String sessionRef, List<String> facets, EnrichmentPrompt.Conversation conversation,
                       RankSource rank, List<EnrichmentPrompt.PrincipleOffered> principles, PersonaSource persona,
                       CaseSource repairCase, String focus, DomainSource domain, LinkSource link) {

        Job(UUID id, String publicId, EnrichmentKind kind, EnrichmentTrigger trigger, CallerIdentity caller,
            Source source, EnrichmentPrompt.Idea idea, PainSource pain, String sessionRef, List<String> facets,
            EnrichmentPrompt.Conversation conversation, RankSource rank,
            List<EnrichmentPrompt.PrincipleOffered> principles, PersonaSource persona, CaseSource repairCase,
            String focus, DomainSource domain) {
            this(id, publicId, kind, trigger, caller, source, idea, pain, sessionRef, facets, conversation, rank,
                    principles, persona, repairCase, focus, domain, null);
        }

        /** A pain link to judge (PAIN_LINK). */
        static Job link(UUID id, String publicId, EnrichmentKind kind, EnrichmentTrigger trigger,
                        CallerIdentity caller, LinkSource link) {
            return new Job(id, publicId, kind, trigger, caller, null, null, null, null, List.of(), null, null,
                    List.of(), null, null, null, null, link);
        }

        Job(UUID id, String publicId, EnrichmentKind kind, EnrichmentTrigger trigger, CallerIdentity caller,
            Source source, EnrichmentPrompt.Idea idea, PainSource pain, String sessionRef, List<String> facets,
            EnrichmentPrompt.Conversation conversation, RankSource rank,
            List<EnrichmentPrompt.PrincipleOffered> principles, PersonaSource persona, CaseSource repairCase,
            String focus) {
            this(id, publicId, kind, trigger, caller, source, idea, pain, sessionRef, facets, conversation, rank,
                    principles, persona, repairCase, focus, null);
        }

        /** A proposed domain to judge (DOMAIN_DEFINITION). */
        static Job domain(UUID id, String publicId, EnrichmentKind kind, EnrichmentTrigger trigger,
                          CallerIdentity caller, DomainSource domain) {
            return new Job(id, publicId, kind, trigger, caller, null, null, null, null, List.of(), null, null,
                    List.of(), null, null, null, domain);
        }

        Job(UUID id, String publicId, EnrichmentKind kind, EnrichmentTrigger trigger, CallerIdentity caller,
            Source source, EnrichmentPrompt.Idea idea, PainSource pain, String sessionRef, List<String> facets,
            EnrichmentPrompt.Conversation conversation, RankSource rank,
            List<EnrichmentPrompt.PrincipleOffered> principles, PersonaSource persona, CaseSource repairCase) {
            this(id, publicId, kind, trigger, caller, source, idea, pain, sessionRef, facets, conversation, rank,
                    principles, persona, repairCase, null);
        }

        Job(UUID id, String publicId, EnrichmentKind kind, EnrichmentTrigger trigger, CallerIdentity caller,
            Source source, EnrichmentPrompt.Idea idea, PainSource pain, String sessionRef, List<String> facets,
            EnrichmentPrompt.Conversation conversation, RankSource rank,
            List<EnrichmentPrompt.PrincipleOffered> principles, PersonaSource persona) {
            this(id, publicId, kind, trigger, caller, source, idea, pain, sessionRef, facets, conversation, rank,
                    principles, persona, null);
        }

        Job(UUID id, String publicId, EnrichmentKind kind, EnrichmentTrigger trigger, CallerIdentity caller,
            Source source, EnrichmentPrompt.Idea idea, PainSource pain, String sessionRef, List<String> facets,
            EnrichmentPrompt.Conversation conversation, RankSource rank,
            List<EnrichmentPrompt.PrincipleOffered> principles) {
            this(id, publicId, kind, trigger, caller, source, idea, pain, sessionRef, facets, conversation, rank,
                    principles, null);
        }

        Job(UUID id, String publicId, EnrichmentKind kind, EnrichmentTrigger trigger, CallerIdentity caller,
            Source source, EnrichmentPrompt.Idea idea, PainSource pain, String sessionRef, List<String> facets,
            EnrichmentPrompt.Conversation conversation, RankSource rank) {
            this(id, publicId, kind, trigger, caller, source, idea, pain, sessionRef, facets, conversation, rank,
                    List.of());
        }

        Job(UUID id, String publicId, EnrichmentKind kind, EnrichmentTrigger trigger, CallerIdentity caller,
            Source source, EnrichmentPrompt.Idea idea, PainSource pain) {
            this(id, publicId, kind, trigger, caller, source, idea, pain, null, List.of(), null, null);
        }

        Job(UUID id, String publicId, EnrichmentKind kind, EnrichmentTrigger trigger, CallerIdentity caller,
            Source source, EnrichmentPrompt.Idea idea, PainSource pain, String sessionRef, List<String> facets,
            EnrichmentPrompt.Conversation conversation) {
            this(id, publicId, kind, trigger, caller, source, idea, pain, sessionRef, facets, conversation, null);
        }
    }

    /**
     * The persona a PERSONA_DEFINITION request is about, read once: its code and {@code PSN-}, the version asked about
     * (its newest when asked), the definition sent and filed upon (its newest not suggested by an outside agent), and
     * the statement and area of the pain that named it.
     */
    record PersonaSource(String personaRef, String code, long askedVersion, EnrichmentPrompt.PersonaSubject subject,
                         Classification classification, Classification painClassification, String ownerFunction,
                         java.time.LocalDate effectiveFrom,
                         String painRef, long painVersion, boolean painConfirmed, String language) {
    }

    /**
     * The repaired case an ADAPTATION request is about (ADR-103 amendment 2, P3), read once: the REPAIRED_EXPERIENCES
     * answer it follows, the case's {@code SUG-}, and what is sent of it and of the people here.
     */
    record CaseSource(String repairsRef, String suggestionRef, EnrichmentPrompt.AdaptationSubject subject) {
    }

    /**
     * The proposed domain a DOMAIN_DEFINITION request is about, read once: its {@code DOM-}, code, the version asked
     * about, what is sent of it, and its classification.
     */
    record DomainSource(String domainRef, String code, long version, EnrichmentPrompt.DomainSubject subject,
                        Classification classification, String language) {
    }

    /** The pain link a PAIN_LINK request is about, read once: its {@code PREL-}, the area, what is sent of it. */
    record LinkSource(String linkRef, String areaCode, EnrichmentPrompt.LinkSubject subject,
                      Classification classification, String language) {
    }

    /** The confirmed pains a PAIN_RANK request orders (ADR-090), read once: sent as P1…Pn, in this order. */
    record RankSource(String cohort, String cohortHash, String areaCode, List<PainSource> pains) {
    }

    /** The experience version a request is about, read once. */
    record Source(UUID experienceId, String experienceRef, String code, int version, Classification classification,
                  EnrichmentPrompt.Subject subject, List<String> domains) {
    }

    /** The pain version a PAIN_WEIGHT request is about, read once. */
    record PainSource(String painRef, long version, String areaCode, Classification classification,
                      String statement, String language, boolean confirmed, String feltBy) {

        PainSource(String painRef, long version, String areaCode, Classification classification, String statement,
                   String language, boolean confirmed) {
            this(painRef, version, areaCode, classification, statement, language, confirmed, null);
        }

        /** The same pain, with who meets it to describe it to the advisor (null: it is not described). */
        PainSource describedBy(String feltBy) {
            return new PainSource(painRef, version, areaCode, classification, statement, language, confirmed, feltBy);
        }

        PainSource(String painRef, long version, String areaCode, Classification classification, String statement,
                   String language) {
            this(painRef, version, areaCode, classification, statement, language, false);
        }
    }

    @Override
    public void run(UUID requestId) {
        var job = tx.execute(status -> claim(requestId));
        if (job == null) {
            return;
        }
        String threadId = null;
        String text = null;
        try {
            var language = switch (job.kind()) {
                case MANUFACTURE -> EnrichmentPrompt.languageOf(job.idea().name());
                case PAIN_WEIGHT, REPAIRED_EXPERIENCES, ADAPTATION -> job.pain().language();
                case PAIN_RANK -> job.rank().pains().getFirst().language();
                case PERSONA_DEFINITION -> job.persona().language();
                case DOMAIN_DEFINITION -> job.domain().language();
                case PAIN_LINK -> job.link().language();
                default -> job.conversation() != null ? EnrichmentPrompt.languageOf(job.conversation().about())
                        : EnrichmentPrompt.languageOf(job.source().subject().name());
            };
            var question = switch (job.kind()) {
                case SIMILAR_EXPERIENCES -> job.conversation() != null
                        ? EnrichmentPrompt.buildForConversation(job.conversation(), language)
                        : EnrichmentPrompt.build(job.source().subject(), language);
                case KNOWLEDGE -> job.conversation() != null
                        ? EnrichmentPrompt.buildKnowledgeForConversation(job.conversation(), language)
                        : EnrichmentPrompt.buildKnowledge(job.source().subject(), language);
                case MANUFACTURE -> EnrichmentPrompt.buildDraft(job.idea(), language);
                case TRANSACTION_PATTERNS -> job.conversation() != null
                        ? EnrichmentPrompt.buildTransactionPatternsForConversation(job.conversation(), language)
                        : EnrichmentPrompt.buildTransactionPatterns(job.source().subject(), language);
                case PAIN_WEIGHT -> EnrichmentPrompt.buildPainWeight(new EnrichmentPrompt.PainSubject(
                        job.pain().statement(), job.pain().areaCode(), job.pain().confirmed(), job.pain().feltBy()),
                        language);
                case PAIN_RANK -> EnrichmentPrompt.buildPainRank(
                        job.rank().pains().stream().map(PainSource::statement).toList(), job.rank().areaCode(),
                        language);
                case FACETS -> EnrichmentPrompt.buildFacets(job.source().subject(), facetsAsked(job.facets()),
                        language);
                case FACET_DRAFT -> EnrichmentPrompt.buildFacetDraft(job.source().subject(),
                        facetsAsked(draftedFacets(job.facets())),
                        job.facets().contains(EnrichmentPrompt.OUTCOME_METRIC), job.principles(), language);
                case PERSONA_DEFINITION -> EnrichmentPrompt.buildPersonaDefinition(job.persona().subject(), language);
                case REPAIRED_EXPERIENCES -> EnrichmentPrompt.buildRepairedExperiences(new EnrichmentPrompt.PainSubject(
                        job.pain().statement(), job.pain().areaCode(), job.pain().confirmed(), job.pain().feltBy()),
                        job.focus(), language);
                case ADAPTATION -> EnrichmentPrompt.buildAdaptation(job.repairCase().subject(), language);
                case DOMAIN_DEFINITION -> EnrichmentPrompt.buildDomainDefinition(job.domain().subject(), language);
                case PAIN_LINK -> EnrichmentPrompt.buildPainLink(job.link().subject(), language);
            };
            // Bound for the wire only: the advisor names the exchange it records by it, and a background request
            // is recorded in the conversation that caused it (ADR-053 amendment 3).
            var answer = com.isc.edrak.session.OriginSession.in(job.sessionRef(), () -> AskedFor.in(
                    new AskedFor.About(job.publicId(), job.kind().name(), job.caller()),
                    () -> {
                        var title = "EdrakQi enrichment " + job.publicId();
                        if (threads == null) {
                            return advisor.ask(title, question);
                        }
                        var subject = threadSubject(job.kind(), job.source() == null ? null : job.source().experienceRef(),
                                job.pain() == null ? null : job.pain().painRef(), job.conversation() != null);
                        return threads.ask(advisor, subject, title, question);
                    }));
            threadId = answer.threadId();
            if (!answer.answered()) {
                fail(job, answer.failure(), threadId, null);
                return;
            }
            text = capped(answer.text());
            var reading = read(job, text, language);
            if (reading.failure() != null) {
                fail(job, reading.failure(), threadId, text);
                return;
            }
            var kept = text;
            var thread = threadId;
            tx.executeWithoutResult(status -> propose(job, reading, thread, kept));
        } catch (RuntimeException unrecorded) {
            log.warn("{}: the request did not complete: {}", job.publicId(), unrecorded.getMessage());
            fail(job, (text == null ? "The request could not be completed: "
                    : advisor.name() + " answered, and its suggestions could not be recorded: ")
                    + unrecorded.getMessage(), threadId, text);
        }
    }

    /** PENDING → RUNNING, and what the run needs; null when there is nothing to run. */
    private Job claim(UUID requestId) {
        var row = requests.findById(requestId).orElse(null);
        if (row == null || row.getStatus() != EnrichmentStatus.PENDING) {
            return null;
        }
        row.start(clock.instant());
        requests.saveAndFlush(row);
        var caller = callerOf(row.getRequester(), row.getRequestedBy());
        if (row.getKind() == EnrichmentKind.MANUFACTURE) {
            var input = row.getInput();
            if (!admitsWords(string(input, "name"), string(input, "intent"), string(input, "notes"))) {
                notAsked(row, caller, row.getAreaCode(), ABOVE_CEILING);
                return null;
            }
            return new Job(row.getId(), row.getPublicId(), row.getKind(), row.getTrigger(), caller, null,
                    new EnrichmentPrompt.Idea(string(input, "name"), string(input, "intent"), row.getAreaCode(),
                            null, string(input, "notes")), null);
        }
        if (row.getKind() == EnrichmentKind.PAIN_WEIGHT || row.getKind() == EnrichmentKind.REPAIRED_EXPERIENCES
                || row.getKind() == EnrichmentKind.ADAPTATION) {
            var painRef = string(row.getInput(), "painRef");
            var painVersion = Long.parseLong(string(row.getInput(), "painVersion"));
            var version = painRepository.findByPublicId(painRef)
                    .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), painVersion))
                    .orElseThrow(() -> new IllegalStateException(row.getPublicId() + " names a pain version that is "
                            + "not on the record."));
            // C-10: checked against the ceiling again as it is sent, as Article 11 is below.
            if (!properties.admits(version.getClassification())
                    || (row.getKind() == EnrichmentKind.REPAIRED_EXPERIENCES
                    && !admitsWords(string(row.getInput(), "focus")))) {
                notAsked(row, caller, painRef, ABOVE_CEILING);
                return null;
            }
            // Checked again as it is sent (EOC-001 art. 11): an expert's pain goes only confirmed, and only while the
            // article in force carries the amendment, or proposed while it carries ruling 4's sentence too (ADR-090
            // amendment 1) — whatever was true when the request was recorded.
            if (disclosure != null && !disclosure.mayBeWeighed(painRef,
                    version.getState() == com.isc.edrak.governance.LifecycleState.CONFIRMED)) {
                heldBack(row, caller, painRef);
                return null;
            }
            // Who meets the pain goes with its statement only as the article in force allows it, asked as it is sent
            // like the statement itself: a statement is often a fragment of what was said (13 November 2026).
            var pain = painSourceOf(version).describedBy(disclosure == null
                    || disclosure.mayDescribeWhoMeetsIt(painRef) ? version.getFeltBy() : null);
            if (row.getKind() == EnrichmentKind.ADAPTATION) {
                var repairCase = caseSourceOf(string(row.getInput(), "repairsRef"),
                        string(row.getInput(), "suggestionRef"), pain);
                if (repairCase == null) {
                    notAsked(row, caller, string(row.getInput(), "suggestionRef"), CASE_GONE);
                    return null;
                }
                return new Job(row.getId(), row.getPublicId(), row.getKind(), row.getTrigger(), caller, null, null,
                        pain, null, List.of(), null, null, List.of(), null, repairCase);
            }
            if (row.getKind() == EnrichmentKind.REPAIRED_EXPERIENCES) {
                // A person's focus, when one asked (ISC's own question, never the expert's words); none when automatic.
                return new Job(row.getId(), row.getPublicId(), row.getKind(), row.getTrigger(), caller, null, null,
                        pain, null, List.of(), null, null, List.of(), null, null, string(row.getInput(), "focus"));
            }
            return new Job(row.getId(), row.getPublicId(), row.getKind(), row.getTrigger(), caller, null, null, pain);
        }
        if (row.getKind() == EnrichmentKind.PAIN_LINK) {
            var source = linkSourceOf(string(row.getInput(), "linkRef"));
            if (source == null) {
                notAsked(row, caller, string(row.getInput(), "linkRef"), LINK_GONE);
                return null;
            }
            // C-10: the link's pain and experience are read as they stand now, so their ceiling is too.
            if (!properties.admits(source.classification())) {
                notAsked(row, caller, string(row.getInput(), "linkRef"), ABOVE_CEILING);
                return null;
            }
            return Job.link(row.getId(), row.getPublicId(), row.getKind(), row.getTrigger(), caller, source);
        }
        if (row.getKind() == EnrichmentKind.DOMAIN_DEFINITION) {
            var source = domainSourceOf(string(row.getInput(), "domainRef"),
                    Long.parseLong(string(row.getInput(), "domainVersion")));
            if (source == null) {
                notAsked(row, caller, string(row.getInput(), "domainRef"), DOMAIN_GONE);
                return null;
            }
            if (!properties.admits(source.classification())) {
                notAsked(row, caller, string(row.getInput(), "domainRef"), ABOVE_CEILING);
                return null;
            }
            return Job.domain(row.getId(), row.getPublicId(), row.getKind(), row.getTrigger(), caller, source);
        }
        if (row.getKind() == EnrichmentKind.PERSONA_DEFINITION) {
            var source = personaSourceOf(string(row.getInput(), "personaCode"),
                    Long.parseLong(string(row.getInput(), "personaVersion")), string(row.getInput(), "painRef"),
                    Long.parseLong(string(row.getInput(), "painVersion")));
            if (source == null) {
                notAsked(row, caller, string(row.getInput(), "personaCode"), PERSONA_GONE);
                return null;
            }
            // C-10: the persona is read as it stands now (its newest version), so its ceiling is too.
            if (!properties.admits(source.classification()) || !properties.admits(source.painClassification())) {
                notAsked(row, caller, string(row.getInput(), "personaCode"), ABOVE_CEILING);
                return null;
            }
            // Checked again as it is sent (EOC-001 art. 11): the pain's statement goes only as the article in force
            // allows, whatever was true when the request was recorded.
            if (disclosure != null && !disclosure.mayBeWeighed(source.painRef(), source.painConfirmed())) {
                heldBack(row, caller, source.painRef());
                return null;
            }
            return new Job(row.getId(), row.getPublicId(), row.getKind(), row.getTrigger(), caller, null, null, null,
                    null, List.of(), null, null, List.of(), source);
        }
        if (row.getKind() == EnrichmentKind.PAIN_RANK) {
            var ranked = rankSourceOf(row);
            var rank = ranked.source();
            if (rank == null) {
                // Held back only when Article 11 is what left fewer than two; otherwise the cohort changed under it.
                notAsked(row, caller, String.valueOf(row.getInput().get("cohort")),
                        ranked.heldBack() ? HELD_BACK : COHORT_CHANGED);
                return null;
            }
            return new Job(row.getId(), row.getPublicId(), row.getKind(), row.getTrigger(), caller, null, null, null,
                    null, List.of(), null, rank);
        }
        var sessionRef = string(row.getInput(), "sessionRef");
        if (row.getExperienceId() == null) {
            // C-10: a purpose or a topic's subject is a person's or an agent's words: their marker decides.
            if (!admitsWords(string(row.getInput(), "purpose"), string(row.getInput(), TopicAsks.SUBJECT))) {
                notAsked(row, caller, sessionRef, ABOVE_CEILING);
                return null;
            }
            // About a conversation with no experience in focus (ADR-053 amendment 3): its area and purpose only, or —
            // on a topic it moved to (ADR-079) — its area and that topic's subject.
            return new Job(row.getId(), row.getPublicId(), row.getKind(), row.getTrigger(), caller, null, null, null,
                    sessionRef, List.of(), new EnrichmentPrompt.Conversation(row.getAreaCode(),
                    string(row.getInput(), "purpose"), string(row.getInput(), TopicAsks.SUBJECT)));
        }
        var version = experienceVersions.findByExperienceIdAndVersion(row.getExperienceId(), row.getExperienceVersion())
                .orElseThrow(() -> new IllegalStateException(row.getPublicId() + " names an experience version "
                        + "that is not on the record."));
        if (!properties.admits(version.getClassification())) {
            notAsked(row, caller, row.getPublicId(), ABOVE_CEILING);
            return null;
        }
        var facets = row.getKind() == EnrichmentKind.FACETS || row.getKind() == EnrichmentKind.FACET_DRAFT
                ? List.of(String.valueOf(string(row.getInput(), "facets")).split(",")) : List.<String>of();
        return new Job(row.getId(), row.getPublicId(), row.getKind(), row.getTrigger(), caller, sourceOf(version),
                null, null, sessionRef, facets, null, null, principlesOffered(row.getInput()));
    }

    /** The facets of a FACET_DRAFT that are facets: neither its outcome metric nor its principles (ADR-093). */
    static List<String> draftedFacets(List<String> codes) {
        return codes.stream().filter(c -> !EnrichmentPrompt.OUTCOME_METRIC.equals(c)
                && !EnrichmentPrompt.PRINCIPLES.equals(c)).toList();
    }

    /** The principles a FACET_DRAFT offers to choose from, as the engine recorded them: code and title only. */
    static List<EnrichmentPrompt.PrincipleOffered> principlesOffered(Map<String, Object> input) {
        if (input == null || !(input.get("principleChoices") instanceof List<?> choices)) {
            return List.of();
        }
        var out = new ArrayList<EnrichmentPrompt.PrincipleOffered>();
        for (var c : choices) {
            if (c instanceof Map<?, ?> m && m.get("code") != null) {
                out.add(new EnrichmentPrompt.PrincipleOffered(String.valueOf(m.get("code")),
                        m.get("title") == null ? String.valueOf(m.get("code")) : String.valueOf(m.get("title"))));
            }
        }
        return List.copyOf(out);
    }

    /** ISC's own words for each facet asked about; a code ISC does not define is not asked. */
    static List<EnrichmentPrompt.FacetAsked> facetsAsked(List<String> codes) {
        return codes.stream().map(com.isc.edrak.review.ExperienceFacets::byCode).filter(f -> f != null)
                .map(f -> new EnrichmentPrompt.FacetAsked(f.code(), f.title(), f.covers())).toList();
    }

    /** {@code ar} when the statement is tagged or written in Arabic, {@code en} otherwise. */
    static PainSource painSourceOf(PainVersion version) {
        var tag = version.getStatementLanguage();
        var language = tag != null && tag.toLowerCase(Locale.ROOT).startsWith("ar") ? "ar"
                : EnrichmentPrompt.languageOf(version.getStatement());
        return new PainSource(version.getPain().getPublicId(), version.getVersion(), version.getAreaCode(),
                version.getClassification(), version.getStatement(), language,
                version.getState() == com.isc.edrak.governance.LifecycleState.CONFIRMED);
    }

    /** Why a pain was not sent after all (EOC-001 art. 11; ADR-090), as the request's failure says it. */
    /** C-10: what was to be sent is above the ceiling now, whatever it was when the request was recorded. */
    public static final String ABOVE_CEILING = "above the ceiling for the external advisor when it was to be sent "
            + "(edrak.enrichment.ceiling): nothing was sent";

    /**
     * Mining checklist C-10: whether words with no classification of their own (a person's idea, a focus, a session's
     * purpose) may go to the external advisor: judged by their confidentiality marker, as every other outbound path
     * judges a person's words.
     */
    boolean admitsWords(String... words) {
        for (var w : words) {
            if (w != null && !properties.admits(Phrases.classificationOf(w))) {
                return false;
            }
        }
        return true;
    }

    public static final String HELD_BACK = "held back: an expert's pain goes to the external advisor only once a "
            + "person confirmed it, and only under the amended EOC-001 Article 11";

    /**
     * Why a PAIN_RANK request was not sent when fewer than two of its pains still stand — merged, archived, a version
     * no longer CONFIRMED or above the ceiling — with Article 11 not the cause. Its cohort, as it stands, is another
     * (another hash) and is asked when one of its pains is next weighed.
     */
    public static final String COHORT_CHANGED = "the cohort changed before it was asked: fewer than two of its pains "
            + "still stand confirmed, live and under the ceiling";

    /** The request fails as held back, and the audit says so; nothing was sent. */
    private void heldBack(EnrichmentRequest row, CallerIdentity caller, String subject) {
        notAsked(row, caller, subject, HELD_BACK);
    }

    /** The request fails with {@code failure}, and the audit says so; nothing was sent. */
    private void notAsked(EnrichmentRequest row, CallerIdentity caller, String subject, String failure) {
        row.failed(failure, null, null, clock.instant());
        requests.saveAndFlush(row);
        audit.recordFailed(caller, EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                row.getId(), row.getPublicId(), null, Map.of("kind", row.getKind().name(),
                        "subject", subject == null ? "" : subject, "failure", failure));
        log.info("{} ({}) was not asked: {}.", row.getPublicId(), subject, failure);
    }

    /** What a PAIN_RANK request orders now, or null; {@code heldBack} when Article 11 is why fewer than two remain. */
    private record Ranked(RankSource source, boolean heldBack) {
    }

    /**
     * The pains a PAIN_RANK request orders, as they stand now: each still live, its version still CONFIRMED, under the
     * ceiling, and — for an expert's — allowed by the confirmed Article 11. No source when fewer than two remain.
     */
    private Ranked rankSourceOf(EnrichmentRequest row) {
        var input = row.getInput();
        var listed = input == null || !(input.get("pains") instanceof List<?> l) ? List.<Object>of() : List.copyOf(l);
        var sources = new ArrayList<PainSource>();
        for (var item : listed) {
            if (!(item instanceof Map<?, ?> m) || m.get("painRef") == null || m.get("painVersion") == null) {
                continue;
            }
            var ref = String.valueOf(m.get("painRef"));
            var number = Long.parseLong(String.valueOf(m.get("painVersion")));
            var version = painRepository.findByPublicId(ref).filter(p -> !p.isMerged() && !p.isArchived())
                    .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), number)).orElse(null);
            if (version == null || version.getState() != com.isc.edrak.governance.LifecycleState.CONFIRMED
                    || !properties.admits(version.getClassification())) {
                continue;
            }
            sources.add(painSourceOf(version));
        }
        var standing = sources.size();
        if (disclosure != null) {
            var may = disclosure.mayGoConfirmed(sources.stream().map(PainSource::painRef).toList());
            sources.removeIf(s -> !may.contains(s.painRef()));
        }
        return sources.size() < 2 ? new Ranked(null, standing >= 2)
                : new Ranked(new RankSource(string(input, "cohort"), string(input, "cohortHash"), row.getAreaCode(),
                        List.copyOf(sources)), false);
    }

    static Source sourceOf(ExperienceVersion version) {
        var experience = version.getExperience();
        return new Source(experience.getId(), experience.getPublicId(), experience.getCode(),
                (int) version.getVersion(), version.getClassification(),
                new EnrichmentPrompt.Subject(version.getName(), version.getIntent(), version.getDesiredHumanOutcome(),
                        version.getDesiredBusinessOutcome(), version.getTrigger(), version.getDomainCodes()),
                List.copyOf(version.getDomainCodes()));
    }

    private static String string(Map<String, Object> input, String key) {
        if (input == null) {
            return null;
        }
        var value = input.get(key);
        return value == null ? null : String.valueOf(value);
    }

    /** One of the readings, or the reason nothing can be proposed from the answer. */
    private record Read(String failure, EnrichmentAnswerReader.Reading similar,
                        EnrichmentAnswerReader.KnowledgeReading knowledge, EnrichmentAnswerReader.Draft draft,
                        EnrichmentAnswerReader.TransactionReading transactions,
                        EnrichmentAnswerReader.PainWeightReading weight, EnrichmentAnswerReader.FacetReading facets,
                        EnrichmentAnswerReader.RankReading rank, EnrichmentAnswerReader.FacetDraftReading facetDraft,
                        EnrichmentAnswerReader.PersonaReading persona, EnrichmentAnswerReader.RepairsReading repairs,
                        EnrichmentAnswerReader.AdaptationReading adaptation,
                        EnrichmentAnswerReader.DomainReading domain, EnrichmentAnswerReader.LinkReading link) {

        Read(String failure, EnrichmentAnswerReader.Reading similar, EnrichmentAnswerReader.KnowledgeReading knowledge,
             EnrichmentAnswerReader.Draft draft, EnrichmentAnswerReader.TransactionReading transactions,
             EnrichmentAnswerReader.PainWeightReading weight, EnrichmentAnswerReader.FacetReading facets,
             EnrichmentAnswerReader.RankReading rank, EnrichmentAnswerReader.FacetDraftReading facetDraft,
             EnrichmentAnswerReader.PersonaReading persona, EnrichmentAnswerReader.RepairsReading repairs,
             EnrichmentAnswerReader.AdaptationReading adaptation, EnrichmentAnswerReader.DomainReading domain) {
            this(failure, similar, knowledge, draft, transactions, weight, facets, rank, facetDraft, persona, repairs,
                    adaptation, domain, null);
        }

        /** A link's judgement (PAIN_LINK), or why it could not be read. */
        static Read link(String failure, EnrichmentAnswerReader.LinkReading link) {
            return new Read(failure, null, null, null, null, null, null, null, null, null, null, null, null, link);
        }

        Read(String failure, EnrichmentAnswerReader.Reading similar, EnrichmentAnswerReader.KnowledgeReading knowledge,
             EnrichmentAnswerReader.Draft draft, EnrichmentAnswerReader.TransactionReading transactions,
             EnrichmentAnswerReader.PainWeightReading weight, EnrichmentAnswerReader.FacetReading facets,
             EnrichmentAnswerReader.RankReading rank, EnrichmentAnswerReader.FacetDraftReading facetDraft,
             EnrichmentAnswerReader.PersonaReading persona, EnrichmentAnswerReader.RepairsReading repairs,
             EnrichmentAnswerReader.AdaptationReading adaptation) {
            this(failure, similar, knowledge, draft, transactions, weight, facets, rank, facetDraft, persona, repairs,
                    adaptation, null);
        }

        /** A domain's judgement (DOMAIN_DEFINITION), or why it could not be read. */
        static Read domain(String failure, EnrichmentAnswerReader.DomainReading domain) {
            return new Read(failure, null, null, null, null, null, null, null, null, null, null, null, domain);
        }

        Read(String failure, EnrichmentAnswerReader.Reading similar, EnrichmentAnswerReader.KnowledgeReading knowledge,
             EnrichmentAnswerReader.Draft draft, EnrichmentAnswerReader.TransactionReading transactions,
             EnrichmentAnswerReader.PainWeightReading weight, EnrichmentAnswerReader.FacetReading facets,
             EnrichmentAnswerReader.RankReading rank, EnrichmentAnswerReader.FacetDraftReading facetDraft,
             EnrichmentAnswerReader.PersonaReading persona) {
            this(failure, similar, knowledge, draft, transactions, weight, facets, rank, facetDraft, persona, null,
                    null);
        }

        /** Repaired cases (REPAIRED_EXPERIENCES), or why they could not be filed. */
        static Read repairs(String failure, EnrichmentAnswerReader.RepairsReading repairs) {
            return new Read(failure, null, null, null, null, null, null, null, null, null, repairs, null);
        }

        /** How a case adapts here (ADAPTATION), or why it could not be filed. */
        static Read adaptation(String failure, EnrichmentAnswerReader.AdaptationReading adaptation) {
            return new Read(failure, null, null, null, null, null, null, null, null, null, null, adaptation);
        }

        Read(String failure, EnrichmentAnswerReader.Reading similar, EnrichmentAnswerReader.KnowledgeReading knowledge,
             EnrichmentAnswerReader.Draft draft, EnrichmentAnswerReader.TransactionReading transactions,
             EnrichmentAnswerReader.PainWeightReading weight, EnrichmentAnswerReader.FacetReading facets,
             EnrichmentAnswerReader.RankReading rank, EnrichmentAnswerReader.FacetDraftReading facetDraft) {
            this(failure, similar, knowledge, draft, transactions, weight, facets, rank, facetDraft, null);
        }

        /** A persona's definition (PERSONA_DEFINITION), or why it could not be filed. */
        static Read persona(String failure, EnrichmentAnswerReader.PersonaReading persona) {
            return new Read(failure, null, null, null, null, null, null, null, null, persona);
        }

        Read(String failure, EnrichmentAnswerReader.Reading similar, EnrichmentAnswerReader.KnowledgeReading knowledge,
             EnrichmentAnswerReader.Draft draft, EnrichmentAnswerReader.TransactionReading transactions,
             EnrichmentAnswerReader.PainWeightReading weight, EnrichmentAnswerReader.FacetReading facets,
             EnrichmentAnswerReader.RankReading rank) {
            this(failure, similar, knowledge, draft, transactions, weight, facets, rank, null);
        }

        Read(String failure, EnrichmentAnswerReader.Reading similar, EnrichmentAnswerReader.KnowledgeReading knowledge,
             EnrichmentAnswerReader.Draft draft, EnrichmentAnswerReader.TransactionReading transactions,
             EnrichmentAnswerReader.PainWeightReading weight, EnrichmentAnswerReader.FacetReading facets) {
            this(failure, similar, knowledge, draft, transactions, weight, facets, null);
        }

        Read(String failure, EnrichmentAnswerReader.Reading similar, EnrichmentAnswerReader.KnowledgeReading knowledge,
             EnrichmentAnswerReader.Draft draft) {
            this(failure, similar, knowledge, draft, null, null, null);
        }

        Read(String failure, EnrichmentAnswerReader.Reading similar, EnrichmentAnswerReader.KnowledgeReading knowledge,
             EnrichmentAnswerReader.Draft draft, EnrichmentAnswerReader.TransactionReading transactions,
             EnrichmentAnswerReader.PainWeightReading weight) {
            this(failure, similar, knowledge, draft, transactions, weight, null);
        }
    }

    private Read read(Job job, String text, String language) {
        var unreadable = advisor.name() + " answered in words nothing could read as the JSON asked for.";
        return switch (job.kind()) {
            case SIMILAR_EXPERIENCES -> {
                var reading = EnrichmentAnswerReader.read(text, language, json);
                yield new Read(reading.readable() ? null : unreadable, reading, null, null);
            }
            case KNOWLEDGE -> {
                var reading = EnrichmentAnswerReader.readKnowledge(text, json);
                yield new Read(reading.readable() ? null : unreadable, null, reading, null);
            }
            case MANUFACTURE -> {
                var intentGiven = job.idea().intent() != null && !job.idea().intent().isBlank();
                var draft = EnrichmentAnswerReader.readDraft(text, language, intentGiven, json);
                if (!draft.readable()) {
                    yield new Read(unreadable, null, null, draft);
                }
                if (!draft.missing().isEmpty()) {
                    yield new Read(advisor.name() + "'s draft lacked " + String.join(", ", draft.missing())
                            + "; an experience needs them, and EdrakQi does not invent them.", null, null, draft);
                }
                yield new Read(null, null, null, draft);
            }
            case TRANSACTION_PATTERNS -> {
                var reading = EnrichmentAnswerReader.readTransactionPatterns(text, json);
                yield new Read(reading.readable() ? null : unreadable, null, null, null, reading, null);
            }
            case PAIN_WEIGHT -> {
                var reading = EnrichmentAnswerReader.readPainWeight(text, json);
                if (!reading.readable()) {
                    yield new Read(unreadable, null, null, null, null, reading);
                }
                if (reading.weight() == null) {
                    yield new Read(advisor.name() + " answered without weighing the pain: none of reportedWorldwide, "
                            + "importance, real or core was given, and EdrakQi does not invent them.", null, null,
                            null, null, reading);
                }
                yield new Read(null, null, null, null, null, reading);
            }
            case FACETS -> {
                var reading = EnrichmentAnswerReader.readFacets(text, job.facets(), json);
                yield new Read(reading.readable() ? null : unreadable, null, null, null, null, null, reading);
            }
            case FACET_DRAFT -> {
                var reading = EnrichmentAnswerReader.readFacetDraft(text, draftedFacets(job.facets()),
                        job.facets().contains(EnrichmentPrompt.OUTCOME_METRIC),
                        job.principles().stream().map(EnrichmentPrompt.PrincipleOffered::code).toList(), json);
                yield new Read(reading.readable() ? null : unreadable, null, null, null, null, null, null, null,
                        reading);
            }
            case PERSONA_DEFINITION -> {
                var reading = EnrichmentAnswerReader.readPersonaDefinition(text, json);
                if (!reading.readable()) {
                    yield Read.persona(unreadable, reading);
                }
                if (reading.definition() == null) {
                    yield Read.persona(advisor.name() + "'s definition of the persona lacked "
                            + String.join(", ", reading.missing()) + "; a persona needs them, and EdrakQi does not "
                            + "invent them.", reading);
                }
                yield Read.persona(null, reading);
            }
            case PAIN_LINK -> {
                var reading = EnrichmentAnswerReader.readPainLink(text, json);
                if (!reading.readable()) {
                    yield Read.link(unreadable, reading);
                }
                if (reading.verdict() == null) {
                    yield Read.link(advisor.name() + " answered without saying whether the pain is felt in the "
                            + "experience (felt: true or false); EdrakQi does not invent it.", reading);
                }
                yield Read.link(null, reading);
            }
            case DOMAIN_DEFINITION -> {
                var reading = EnrichmentAnswerReader.readDomainDefinition(text, json);
                if (!reading.readable()) {
                    yield Read.domain(unreadable, reading);
                }
                if (reading.verdict() == null) {
                    yield Read.domain(advisor.name() + " answered without saying whether the domain is a real area "
                            + "of business (real: true or false); EdrakQi does not invent it.", reading);
                }
                yield Read.domain(null, reading);
            }
            case REPAIRED_EXPERIENCES -> {
                var reading = EnrichmentAnswerReader.readRepairs(text, json);
                yield Read.repairs(reading.readable() ? null : unreadable, reading);
            }
            case ADAPTATION -> {
                var reading = EnrichmentAnswerReader.readAdaptation(text, json);
                if (!reading.readable()) {
                    yield Read.adaptation(unreadable, reading);
                }
                if (reading.adaptation() == null) {
                    yield Read.adaptation(advisor.name() + " answered without saying how the case would change or "
                            + "why it fits; EdrakQi does not invent it.", reading);
                }
                yield Read.adaptation(null, reading);
            }
            case PAIN_RANK -> {
                var reading = EnrichmentAnswerReader.readPainRank(text, job.rank().pains().size(), json);
                if (!reading.readable()) {
                    yield new Read(unreadable, null, null, null, null, null, null, reading);
                }
                if (reading.ranked().size() < 2) {
                    yield new Read(advisor.name() + " answered without ordering the pains: fewer than two of the ids "
                            + "sent came back, and EdrakQi does not invent an order.", null, null, null, null, null,
                            null, reading);
                }
                yield new Read(null, null, null, null, null, null, null, reading);
            }
        };
    }

    /** Where the advisor says it is seen, as a suggestion keeps it: "organisation, country". */
    private static List<String> places(List<EnrichmentAnswerReader.SeenIn> seenIn) {
        return seenIn.stream().map(p -> String.join(", ", p.asMap().values())).toList();
    }

    /** The proposals, the suggestions that trace them, and the request ANSWERED: one transaction. */
    private void propose(Job job, Read reading, String threadId, String text) {
        var suggestion = new ExternalSuggestion(job.publicId());
        var row = requests.findById(job.id()).orElseThrow();
        var now = clock.instant();
        var made = new Made(row.getId(), now);
        var skipped = 0;
        // What the session that brought a weighed pain is told: the weight as filed, with where it was seen.
        Map<String, Object> weighed = null;
        // The persona version Helix's definition was filed as (PERSONA_DEFINITION), and where it disagreed.
        com.isc.edrak.persona.PersonaVersion suggestedPersona = null;
        List<String> disagreements = List.of();
        PersonaChanges personaChanges = null;
        var repairsFiled = false;
        // The domain Helix's judgement confirmed (DOMAIN_DEFINITION), and the verdict as kept.
        com.isc.edrak.domain.KnowledgeDomainVersion confirmedDomain = null;
        Map<String, Object> judged = null;
        // The link Helix's judgement confirmed (PAIN_LINK), and the verdict as kept.
        Map<String, Object> linkJudged = null;
        var linkConfirmed = false;
        switch (job.kind()) {
            case PAIN_LINK -> {
                // The owner, 3 December 2026: pain links confirm automatically; Helix's yes confirms one.
                var v = reading.link().verdict();
                var l = job.link();
                linkJudged = new LinkedHashMap<>();
                linkJudged.put("felt", v.felt());
                putSaid(linkJudged, "reason", v.reason());
                linkJudged.put("promptRevision", EnrichmentPrompt.LINK_PROMPT_REVISION);
                linkJudged.put("state", "PROPOSED");
                linkJudged.put("confidence", com.isc.edrak.common.ExternalSuggestion.CONFIDENCE);
                if (v.felt() && painLinks != null && helixConfirmsLinks) {
                    linkConfirmed = painLinks.confirmOnHelix(l.linkRef(), job.publicId()).isPresent();
                }
                linkJudged.put("confirmed", linkConfirmed);
                made.add(EnrichmentSuggestion.ObjectKind.PAIN_LINK, l.linkRef(), 1L, List.of(), linkJudged);
            }
            case DOMAIN_DEFINITION -> {
                // The owner, 28 November 2026: a domain Helix judges a real area of business is confirmed on that
                // judgement, no further approval. Its verdict is traced on the domain version either way.
                var v = reading.domain().verdict();
                var d = job.domain();
                judged = new LinkedHashMap<>();
                judged.put("real", v.real());
                if (v.saidReal() && !v.real()) {
                    judged.put("unsupported", "real was said without naming where the area is practised");
                }
                putSaid(judged, "reason", v.reason());
                putSaid(judged, "commonName", v.commonName());
                judged.put("promptRevision", EnrichmentPrompt.DOMAIN_PROMPT_REVISION);
                judged.put("state", "PROPOSED");
                judged.put("confidence", com.isc.edrak.common.ExternalSuggestion.CONFIDENCE);
                if (v.real() && domainRegistry != null && helixConfirmsDomains) {
                    confirmedDomain = domainRegistry.confirmOnHelix(d.code(), d.version(), job.publicId())
                            .orElse(null);
                }
                judged.put("confirmed", confirmedDomain != null);
                made.add(EnrichmentSuggestion.ObjectKind.DOMAIN, d.domainRef(), d.version(), v.seenIn(), judged);
            }
            case SIMILAR_EXPERIENCES -> {
                // Helix's ideas, filed as suggestions: never proposals, never in the owner's review list.
                var r = reading.similar();
                skipped = r.skipped();
                // About a conversation with no experience in focus, its area stands in for the experience's.
                var domains = domainsOf(job);
                var filing = new Filing(job);
                for (var suggested : r.experiences()) {
                    var detail = new LinkedHashMap<String, Object>();
                    detail.put("intent", suggested.intent());
                    detail.put("desiredHumanOutcome", suggested.desiredHumanOutcome());
                    detail.put("desiredBusinessOutcome", suggested.desiredBusinessOutcome());
                    detail.put("domainCodes", domains);
                    filing.add(SuggestionKind.EXPERIENCE, domains.isEmpty() ? null : domains.getFirst(),
                            suggested.name(), EnrichmentPrompt.languageOf(suggested.name()), detail,
                            suggested.seenIn(), suggested.grounds());
                }
                skipped += suggestPains(r.pains(), domains, filing);
                filing.file(made);
            }
            case KNOWLEDGE -> {
                var r = reading.knowledge();
                skipped = r.skipped();
                var domains = domainsOf(job);
                if (domains.isEmpty()) {
                    // Knowledge is filed in an area; an experience in none gives it nowhere to be.
                    skipped += r.knowledge().size();
                } else {
                    var filing = new Filing(job);
                    for (var suggested : r.knowledge()) {
                        var detail = new LinkedHashMap<String, Object>();
                        detail.put("content", suggested.content());
                        detail.put("knowledgeType",
                                (suggested.practice() ? KnowledgeType.PROCEDURAL : KnowledgeType.SEMANTIC).name());
                        detail.put("domainCodes", domains);
                        filing.add(SuggestionKind.KNOWLEDGE, domains.getFirst(), suggested.title(),
                                EnrichmentPrompt.languageOf(suggested.title()), detail, suggested.seenIn(),
                                suggested.grounds());
                    }
                    filing.file(made);
                }
            }
            case MANUFACTURE -> {
                // The draft is a proposal: a person asked for it. Its challenges are Helix's, and are suggestions.
                var draft = reading.draft();
                skipped = draft.skipped();
                var idea = job.idea();
                var intent = idea.intent() != null && !idea.intent().isBlank() ? idea.intent() : draft.intent();
                var code = codeFor(idea.name(), idea.areaCode() + "-draft", new HashSet<>());
                var command = new ProposeExperienceCommand(code, idea.name(), intent, draft.trigger(),
                        draft.preconditions(), List.of(), draft.desiredHumanOutcome(), draft.desiredBusinessOutcome(),
                        List.of(), null, List.of(), List.of(), List.of(), List.of(idea.areaCode()),
                        Classification.INTERNAL, null, null, null);
                var version = experiences.proposeExternalSuggestion(command, suggestion, job.caller());
                made.add(EnrichmentSuggestion.ObjectKind.EXPERIENCE, version.getExperience().getPublicId(),
                        version.getVersion(), draft.seenIn());
                var filing = new Filing(job);
                skipped += suggestPains(draft.challenges(), List.of(idea.areaCode()), filing);
                filing.file(made);
            }
            case TRANSACTION_PATTERNS -> {
                // How value changes hands elsewhere, as Helix describes it: suggestions too (owner, 18 Oct 2026).
                var r = reading.transactions();
                skipped = r.skipped();
                var domains = domainsOf(job);
                if (domains.isEmpty()) {
                    // A pattern is filed in a domain; an experience in none gives it nowhere to be.
                    skipped += r.patterns().size();
                } else {
                    var filing = new Filing(job);
                    for (var suggested : r.patterns()) {
                        var detail = new LinkedHashMap<String, Object>();
                        detail.put("summary", suggested.summary());
                        detail.put("parties", json.convertValue(suggested.parties(), List.class));
                        detail.put("exchanges", json.convertValue(suggested.exchanges(), List.class));
                        detail.put("steps", json.convertValue(suggested.steps(), List.class));
                        detail.put("moneyFlow", suggested.moneyFlow());
                        detail.put("settlement", suggested.settlement());
                        detail.put("trustRules", suggested.trustRules());
                        detail.put("disputeRules", suggested.disputeRules());
                        detail.put("riskCarriers", json.convertValue(suggested.riskCarriers(), List.class));
                        detail.put("domainCodes", domains);
                        filing.add(SuggestionKind.TRANSACTION_PATTERN, domains.getFirst(), suggested.name(),
                                EnrichmentPrompt.languageOf(suggested.name()), detail, suggested.seenIn(),
                                suggested.grounds());
                    }
                    filing.file(made);
                }
            }
            case FACETS -> {
                // What experiences like it put in each facet, as Helix says: knowledge suggestions carrying the facet
                // and the question to ask a person — never a proposal, never the facet filled (ADR-053 amendment 3).
                var r = reading.facets();
                skipped = r.skipped();
                var domains = job.source().domains();
                if (domains.isEmpty()) {
                    skipped += r.facets().size();
                } else {
                    var filing = new Filing(job);
                    for (var suggested : r.facets()) {
                        var facet = com.isc.edrak.review.ExperienceFacets.byCode(suggested.code());
                        var detail = new LinkedHashMap<String, Object>();
                        detail.put("facetCode", suggested.code());
                        detail.put("facetTitle", facet == null ? suggested.code() : facet.title());
                        detail.put("question", suggested.question() != null ? suggested.question()
                                : facet == null ? null : facet.question());
                        detail.put("content", suggested.usually());
                        detail.put("knowledgeType", KnowledgeType.SEMANTIC.name());
                        detail.put("domainCodes", domains);
                        filing.add(SuggestionKind.KNOWLEDGE, domains.getFirst(), suggested.usually(),
                                EnrichmentPrompt.languageOf(suggested.usually()), detail, suggested.seenIn(),
                                suggested.grounds());
                    }
                    filing.file(made);
                }
            }
            case FACET_DRAFT -> {
                // The engine's drafts (ADR-093): knowledge suggestions carrying the facet they are a draft of, for the
                // area's expert to accept, correct or reject on the console — never a proposal, never the facet filled.
                var r = reading.facetDraft();
                skipped = r.skipped();
                var domains = job.source().domains();
                var drafted = r.facets().size() + (r.metric() == null ? 0 : 1) + (r.principles().isEmpty() ? 0 : 1);
                if (domains.isEmpty()) {
                    skipped += drafted;
                } else {
                    var filing = new Filing(job);
                    for (var suggested : r.facets()) {
                        var facet = com.isc.edrak.review.ExperienceFacets.byCode(suggested.code());
                        var detail = new LinkedHashMap<String, Object>();
                        detail.put("facetCode", suggested.code());
                        detail.put("facetTitle", facet == null ? suggested.code() : facet.title());
                        detail.put("question", suggested.question() != null ? suggested.question()
                                : facet == null ? null : facet.question());
                        detail.put("content", suggested.usually());
                        detail.put("knowledgeType", KnowledgeType.SEMANTIC.name());
                        detail.put("domainCodes", domains);
                        detail.put("draftFor", "manufacturing");
                        filing.add(SuggestionKind.KNOWLEDGE, domains.getFirst(), suggested.usually(),
                                EnrichmentPrompt.languageOf(suggested.usually()), detail, suggested.seenIn(),
                                suggested.grounds());
                    }
                    if (r.metric() != null) {
                        var m = r.metric();
                        var detail = new LinkedHashMap<String, Object>();
                        detail.put("facetCode", EnrichmentPrompt.OUTCOME_METRIC);
                        detail.put("facetTitle", "The outcome metric");
                        putSaid(detail, "content", m.description());
                        detail.put("unit", m.unit());
                        detail.put("direction", m.direction());
                        if (m.target() != null) {
                            detail.put("target", m.target());
                        }
                        detail.put("knowledgeType", KnowledgeType.SEMANTIC.name());
                        detail.put("domainCodes", domains);
                        detail.put("draftFor", "manufacturing");
                        filing.add(SuggestionKind.KNOWLEDGE, domains.getFirst(), m.name(),
                                EnrichmentPrompt.languageOf(m.name()), detail, m.seenIn());
                    }
                    if (!r.principles().isEmpty()) {
                        var codes = r.principles().stream().map(EnrichmentAnswerReader.SuggestedPrinciple::code)
                                .toList();
                        var why = new LinkedHashMap<String, Object>();
                        r.principles().forEach(p -> why.put(p.code(), p.why() == null ? "" : p.why()));
                        var detail = new LinkedHashMap<String, Object>();
                        detail.put("facetCode", EnrichmentPrompt.PRINCIPLES);
                        detail.put("facetTitle", "The Constitution");
                        detail.put("principleCodes", codes);
                        detail.put("why", why);
                        detail.put("knowledgeType", KnowledgeType.SEMANTIC.name());
                        detail.put("domainCodes", domains);
                        detail.put("draftFor", "manufacturing");
                        filing.add(SuggestionKind.KNOWLEDGE, domains.getFirst(), "Answers to: " + String.join(", ", codes),
                                "en", detail, List.of());
                    }
                    filing.file(made);
                }
            }
            case PAIN_WEIGHT -> {
                // A weight on the pain, not a proposal of it: the pain and its state are left exactly as they were.
                var r = reading.weight();
                skipped = r.skipped();
                // ADR-090: each experience built to solve it is filed as Helix's experience suggestion in the pain's
                // area, linked to the pain, so an agent can cite it (inspiredBy) and the moves can surface it.
                var area = job.pain().areaCode();
                var filing = new Filing(job);
                for (var b : r.weight().builtExperiences()) {
                    // Only what Helix said: a suggestion's detail holds no nulls.
                    var detail = new LinkedHashMap<String, Object>();
                    putSaid(detail, "intent", b.how());
                    detail.put("domainCodes", List.of(area));
                    detail.put("builtToSolve", job.pain().painRef());
                    detail.put("painVersion", job.pain().version());
                    putSaid(detail, "who", b.who());
                    putSaid(detail, "where", b.where());
                    putSaid(detail, "howItWorks", b.how());
                    putSaid(detail, "transactionPattern", b.transactionPattern());
                    filing.add(SuggestionKind.EXPERIENCE, area, b.name(), EnrichmentPrompt.languageOf(b.name()),
                            detail, b.who() == null && b.where() == null ? List.of()
                                    : List.of(new EnrichmentAnswerReader.SeenIn(b.who(), b.where())), b.grounds());
                }
                // ADR-053 amendment 7: each alternative, challenge and experiment is a suggestion of its own about this
                // pain, with its sources as Helix gave them, filed after the experiences in the same call.
                var w = r.weight();
                for (var a : w.alternatives()) {
                    filing.add(SuggestionKind.ALTERNATIVE, area, a.hypothesis(),
                            EnrichmentPrompt.languageOf(a.hypothesis()),
                            aboutThePain(job, "why", a.why(), a.sources()), List.of());
                }
                for (var c : w.challenges()) {
                    filing.add(SuggestionKind.CHALLENGE, area, c.challenge(), EnrichmentPrompt.languageOf(c.challenge()),
                            aboutThePain(job, "evidence", c.evidence(), c.sources()), List.of());
                }
                for (var e : w.experiments()) {
                    filing.add(SuggestionKind.EXPERIMENT, area, e.experiment(),
                            EnrichmentPrompt.languageOf(e.experiment()),
                            aboutThePain(job, "whatItWouldShow", e.whatItWouldShow(), e.sources()), List.of());
                }
                if (r.offeredSkipped() > 0) {
                    log.warn("{}: {} of Helix's alternatives, challenges or experiments about {} were left out "
                                    + "(malformed, or past their limit); the weighing stands.", job.publicId(),
                            r.offeredSkipped(), job.pain().painRef());
                }
                var filed = filing.file(made);
                var weight = r.weight().asMap();
                var at = w.builtExperiences().size();
                weight.put("alternatives", offered(filed, at, w.alternatives(), a -> Map.of("hypothesis",
                        a.hypothesis()), a -> said("why", a.why()), EnrichmentAnswerReader.Alternative::sources));
                at += w.alternatives().size();
                weight.put("challenges", offered(filed, at, w.challenges(), c -> Map.of("challenge", c.challenge()),
                        c -> said("evidence", c.evidence()), EnrichmentAnswerReader.Challenge::sources));
                at += w.challenges().size();
                weight.put("experiments", offered(filed, at, w.experiments(), e -> Map.of("experiment",
                        e.experiment()), e -> said("whatItWouldShow", e.whatItWouldShow()),
                        EnrichmentAnswerReader.Experiment::sources));
                var built = new ArrayList<Map<String, Object>>();
                for (var i = 0; i < r.weight().builtExperiences().size(); i++) {
                    var b = r.weight().builtExperiences().get(i);
                    var one = new LinkedHashMap<String, Object>();
                    one.put("ref", i < filed.size() ? filed.get(i) : null);
                    one.put("name", b.name());
                    one.put("who", b.who());
                    one.put("where", b.where());
                    one.put("how", b.how());
                    one.put("transactionPattern", b.transactionPattern());
                    one.putAll(b.grounds().asMap());
                    built.add(one);
                }
                weight.put("builtExperiences", built);
                weight.put("askedUnder", EnrichmentPrompt.PROMPT_REVISION);
                relate(job, r.weight().similarPains(), weight.get("alternatives"));
                made.add(EnrichmentSuggestion.ObjectKind.PAIN_WEIGHT, job.pain().painRef(), job.pain().version(),
                        r.weight().seenIn(), weight);
                // 1 November 2026, SES-00001238: the conversation was told core, real and five similar pains, and
                // never where they were seen or what was built to remove them (each with its SUG- to cite).
                weighed = new LinkedHashMap<>(weight);
                weighed.put("seenIn", r.weight().seenIn() == null ? List.of()
                        : r.weight().seenIn().stream().map(EnrichmentAnswerReader.SeenIn::asMap).toList());
            }
            case PERSONA_DEFINITION -> {
                // Helix's one definition, filed as a PROPOSED version of the persona, EXTERNAL_AGENT at 0.5 (V169), for
                // Labeeb, Nawaar or the console to confirm. Its areas are the definition's it answers (never none: a
                // persona in no area can never be confirmed); classification, owner and date as that one's.
                var r = reading.persona();
                skipped = r.skipped();
                var d = r.definition();
                var p = job.persona();
                var languages = d.preferredLanguages().isEmpty() ? p.subject().preferredLanguages()
                        : d.preferredLanguages();
                var command = new com.isc.edrak.persona.ProposePersonaCommand(p.code(), d.name(),
                        com.isc.edrak.persona.ActorType.valueOf(d.actorType()), d.description(), d.goals(),
                        d.constraints(), languages, p.subject().domains(), p.classification(), p.ownerFunction(),
                        p.effectiveFrom());
                // ADR-103 amendment 2, P3 (H4): what it kept, corrected, added and left out of the definition it
                // was asked about, worked out here and kept on the version for whoever confirms it.
                var quoted = new ArrayList<String>(p.subject().goals());
                quoted.addAll(p.subject().constraints());
                var answered = new ArrayList<String>(d.goals());
                answered.addAll(d.constraints());
                personaChanges = PersonaChanges.of(quoted, answered, d.corrections(), d.additions(),
                        new PersonaChanges.Change(p.subject().name(), d.name()),
                        new PersonaChanges.Change(p.subject().actorType(), d.actorType()), d.disagreements());
                suggestedPersona = personaService.proposeExternalSuggestion(command, suggestion,
                        personaChanges.asMap(), job.caller());
                made.add(EnrichmentSuggestion.ObjectKind.PERSONA, suggestedPersona.getPersona().getPublicId(),
                        suggestedPersona.getVersion(), d.seenIn());
                disagreements = d.disagreements();
            }
            case REPAIRED_EXPERIENCES -> {
                // ADR-103 amendment 2, P3 (H5): each case Helix gave of an experience elsewhere that failed its people
                // as this pain says, and how it was repaired or replaced, is a REPAIR suggestion about the pain.
                var r = reading.repairs();
                skipped = r.skipped();
                var area = job.pain().areaCode();
                var filing = new Filing(job);
                for (var c : r.repairs()) {
                    var detail = new LinkedHashMap<String, Object>();
                    detail.put("aboutPain", job.pain().painRef());
                    detail.put("painVersion", job.pain().version());
                    detail.put("name", c.name());
                    putSaid(detail, "broken", c.broken());
                    putSaid(detail, "brokenFor", c.brokenFor());
                    putSaid(detail, "repair", c.repair());
                    putSaid(detail, "repairKind", c.repairKind());
                    putSaid(detail, "pattern", c.pattern());
                    putSaid(detail, "removed", c.removed());
                    putSaid(detail, "outcome", c.outcome());
                    putSaid(detail, "mechanism", c.mechanism());
                    putSaid(detail, "context", c.context());
                    detail.put("askedUnder", EnrichmentPrompt.REPAIR_PROMPT_REVISION);
                    filing.add(SuggestionKind.REPAIR, area, c.text(), EnrichmentPrompt.languageOf(c.text()), detail,
                            c.seenIn(), c.grounds());
                }
                repairsFiled = !filing.file(made).isEmpty();
            }
            case ADAPTATION -> {
                // ADR-103 amendment 2, P3 (H5): how the case would have to change to remove the pain here.
                var a = reading.adaptation().adaptation();
                skipped = reading.adaptation().skipped();
                var detail = new LinkedHashMap<String, Object>();
                detail.put("aboutPain", job.pain().painRef());
                detail.put("painVersion", job.pain().version());
                detail.put("adapts", job.repairCase().suggestionRef());
                detail.put("repairsRef", job.repairCase().repairsRef());
                putSaid(detail, "fit", a.fit());
                putSaid(detail, "why", a.why());
                detail.put("keeps", a.keeps());
                detail.put("changes", a.changes().stream()
                        .map(EnrichmentAnswerReader.AdaptationChange::asMap).toList());
                detail.put("preconditions", a.preconditions());
                detail.put("risks", a.risks());
                if (a.mechanismKept() != null) {
                    detail.put("mechanismKept", a.mechanismKept());
                }
                putSaid(detail, "mechanismWhy", a.mechanismWhy());
                detail.put("askedUnder", EnrichmentPrompt.REPAIR_PROMPT_REVISION);
                var filing = new Filing(job);
                filing.add(SuggestionKind.ADAPTATION, job.pain().areaCode(), a.text(),
                        EnrichmentPrompt.languageOf(a.text()), detail, List.of());
                filing.file(made);
            }
            case PAIN_RANK -> {
                // Each pain's place among those competing with it: a suggestion on the pain, never its state.
                var r = reading.rank();
                skipped = r.skipped();
                var of = r.ranked().size();
                for (var i = 0; i < of; i++) {
                    var ranked = r.ranked().get(i);
                    var pain = job.rank().pains().get(ranked.index());
                    var weight = new LinkedHashMap<String, Object>();
                    weight.put("rank", i + 1);
                    weight.put("of", of);
                    weight.put("tier", ranked.tier());
                    weight.put("why", ranked.why());
                    weight.put("cohort", job.rank().cohort());
                    weight.put("cohortHash", job.rank().cohortHash());
                    weight.put("state", "PROPOSED");
                    weight.put("confidence", com.isc.edrak.common.ExternalSuggestion.CONFIDENCE);
                    made.add(EnrichmentSuggestion.ObjectKind.PAIN_RANK, pain.painRef(), pain.version(), List.of(),
                            weight);
                }
            }
        }
        suggestions.saveAll(made.rows);
        row.answered(threadId, text, made.count(EnrichmentSuggestion.ObjectKind.EXPERIENCE),
                made.count(EnrichmentSuggestion.ObjectKind.PAIN), made.count(EnrichmentSuggestion.ObjectKind.KNOWLEDGE),
                skipped, now);
        requests.save(row);
        var detail = detail(job);
        detail.put("status", EnrichmentStatus.ANSWERED.name());
        detail.put("proposedExperiences", made.refs(EnrichmentSuggestion.ObjectKind.EXPERIENCE));
        detail.put("proposedPains", made.refs(EnrichmentSuggestion.ObjectKind.PAIN));
        detail.put("proposedKnowledge", made.refs(EnrichmentSuggestion.ObjectKind.KNOWLEDGE));
        detail.put("suggested", made.refs(EnrichmentSuggestion.ObjectKind.SUGGESTION));
        if (job.kind() == EnrichmentKind.PAIN_WEIGHT) {
            detail.put("weighed", made.refs(EnrichmentSuggestion.ObjectKind.PAIN_WEIGHT));
        }
        if (job.kind() == EnrichmentKind.PAIN_RANK) {
            detail.put("ranked", made.refs(EnrichmentSuggestion.ObjectKind.PAIN_RANK));
        }
        if (suggestedPersona != null) {
            detail.put("suggestedPersona", suggestedPersona.getPersona().getPublicId());
            detail.put("suggestedPersonaVersion", suggestedPersona.getVersion());
            detail.put("disagreements", disagreements);
            if (personaChanges != null) {
                detail.put("personaChanges", personaChanges.asMap());
            }
        }
        if (linkJudged != null) {
            detail.put("linkVerdict", linkJudged);
            detail.put("linkConfirmed", linkConfirmed);
        }
        if (judged != null) {
            detail.put("domainVerdict", judged);
            detail.put("domainConfirmed", confirmedDomain != null);
        }
        detail.put("skipped", skipped);
        detail.put("promptRevision", job.kind() == EnrichmentKind.PERSONA_DEFINITION
                ? EnrichmentPrompt.PERSONA_PROMPT_REVISION : job.kind() == EnrichmentKind.DOMAIN_DEFINITION
                ? EnrichmentPrompt.DOMAIN_PROMPT_REVISION : job.kind() == EnrichmentKind.PAIN_LINK
                ? EnrichmentPrompt.LINK_PROMPT_REVISION : EnrichmentPrompt.PROMPT_REVISION);
        audit.recordAllowed(job.caller(), EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                row.getId(), job.publicId(), null, detail);
        // ADR-103 amendment 2, P3 (H3): Helix is told never to speak for ISC's capabilities. Where its answer does
        // anyway — in a suggestion, a draft, a weighing's reasoning — it is on the record, and nothing is dropped.
        var claims = IscClaims.in(text);
        if (!claims.isEmpty()) {
            var spoke = new LinkedHashMap<String, Object>();
            spoke.put("kind", job.kind().name());
            spoke.put("speaksForIsc", claims);
            spoke.put("suggested", made.refs(EnrichmentSuggestion.ObjectKind.SUGGESTION));
            audit.recordAllowed(job.caller(), ACTION_SPOKE_FOR_ISC, EnrichmentService.OBJECT_ENRICHMENT, row.getId(),
                    job.publicId(), null, spoke);
            log.warn("{}: {}'s answer speaks for ISC's capabilities in {} place(s); flagged, not dropped.",
                    job.publicId(), advisor.name(), claims.size());
        }
        if (repairsFiled) {
            // Heard after this transaction commits: how the strongest case adapts here may be asked.
            events.publishEvent(new RepairsFiled(job.publicId(), job.pain().painRef()));
        }
        if (job.kind() == EnrichmentKind.PAIN_WEIGHT && weighed != null) {
            // Heard after this transaction commits: the session that brought the pain is told (fix 3).
            events.publishEvent(new PainWeighed(job.publicId(), advisor.name(), job.pain().painRef(),
                    job.pain().version(), weighed));
        }
        if (suggestedPersona != null) {
            // For whoever confirms it (Labeeb, Nawaar, the console); a listener that acts hears it after this commits.
            events.publishEvent(new com.isc.edrak.persona.PersonaSuggested(suggestedPersona.getPersona().getPublicId(),
                    job.persona().code(), suggestedPersona.getVersion(), job.publicId(), job.persona().painRef(),
                    job.persona().painVersion()));
        }
        if (job.source() != null && !made.rows.isEmpty()) {
            // Heard after this transaction commits (ADR-057): ids only, never the experience's text.
            events.publishEvent(new EnrichmentAnswered(job.publicId(), job.kind(), job.source().experienceId(),
                    job.source().experienceRef(), job.source().version()));
        }
    }

    /**
     * An alternative's, a challenge's or an experiment's detail (ADR-053 amendment 7): the pain and version it speaks
     * to, its reason in Helix's words when it gave one, and its sources as given. No nulls.
     */
    private static Map<String, Object> aboutThePain(Job job, String key, String because,
                                                    List<EnrichmentAnswerReader.Source> sources) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("aboutPain", job.pain().painRef());
        detail.put("painVersion", job.pain().version());
        putSaid(detail, key, because);
        detail.put("sources", sources.stream().map(EnrichmentAnswerReader.Source::asMap).toList());
        return detail;
    }

    /**
     * ADR-103 amendment 2, P5: the pains Helix related to this one when it weighed it — SIMILAR (pains like it met
     * elsewhere) and MAY_BE_SYMPTOM_OF (its alternatives, with their SUG-) — as {@code pain_relation} rows, each naming
     * the pain on the record in the same area that says the same, when one does. In the weighing's transaction.
     */
    private void relate(Job job, List<String> similar, Object alternatives) {
        if (jdbc == null) {
            return;
        }
        var sql = """
                insert into pain_relation (id, pain_ref, pain_version, kind, related_text, related_pain_ref,
                    suggestion_ref, source_ref, created_at)
                values (?, ?, ?, ?, ?, edrak_pain_saying(?, ?, ?), ?, ?, ?)
                on conflict on constraint ux_pain_relation do nothing""";
        var now = java.sql.Timestamp.from(clock.instant());
        var pain = job.pain();
        for (var words : similar == null ? List.<String>of() : similar) {
            if (words != null && !words.isBlank()) {
                jdbc.update(sql, UUID.randomUUID(), pain.painRef(), pain.version(), "SIMILAR", words.strip(),
                        pain.areaCode(), words, pain.painRef(), null, job.publicId(), now);
            }
        }
        if (alternatives instanceof List<?> list) {
            for (var item : list) {
                if (item instanceof Map<?, ?> m && m.get("hypothesis") instanceof String words && !words.isBlank()) {
                    var ref = m.get("ref") instanceof String r && r.matches("SUG-[0-9]{8}") ? r : null;
                    jdbc.update(sql, UUID.randomUUID(), pain.painRef(), pain.version(), "MAY_BE_SYMPTOM_OF",
                            words.strip(), pain.areaCode(), words, pain.painRef(), ref, job.publicId(), now);
                }
            }
        }
    }

    private static Map<String, Object> said(String key, String words) {
        return words == null ? Map.of() : Map.of(key, words);
    }

    /**
     * As the weighing keeps them, each with the SUG- it was filed as: {@code filed} holds every ref of the answer in
     * the order added, the items of this field from {@code from}.
     */
    private static <T> List<Map<String, Object>> offered(List<String> filed, int from, List<T> items,
                                                         java.util.function.Function<T, Map<String, Object>> words,
                                                         java.util.function.Function<T, Map<String, Object>> because,
                                                         java.util.function.Function<T,
                                                                 List<EnrichmentAnswerReader.Source>> sources) {
        var out = new ArrayList<Map<String, Object>>();
        for (var i = 0; i < items.size(); i++) {
            var one = new LinkedHashMap<String, Object>();
            one.put("ref", from + i < filed.size() ? filed.get(from + i) : null);
            one.putAll(words.apply(items.get(i)));
            one.putAll(because.apply(items.get(i)));
            one.put("sources", sources.apply(items.get(i)).stream().map(EnrichmentAnswerReader.Source::asMap)
                    .toList());
            out.add(one);
        }
        return out;
    }

    private static void putSaid(Map<String, Object> detail, String key, String said) {
        if (said != null && !said.isBlank()) {
            detail.put(key, said);
        }
    }

    /** The text stripped and held to {@link EnrichmentPrompt#PURPOSE_CHARS}; null when blank. */
    private static String clipped(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        var t = text.strip();
        return t.codePointCount(0, t.length()) <= EnrichmentPrompt.PURPOSE_CHARS ? t
                : t.substring(0, t.offsetByCodePoints(0, EnrichmentPrompt.PURPOSE_CHARS));
    }

    /** The experience's areas; for a conversation asked about by itself, its area stands in for them. */
    private static List<String> domainsOf(Job job) {
        if (job.source() != null) {
            return job.source().domains();
        }
        return job.conversation() == null || job.conversation().areaCode() == null ? List.of()
                : List.of(job.conversation().areaCode());
    }

    /** Each pain suggested in the first area, in Helix's words; returns how many could not be filed. */
    private static int suggestPains(List<EnrichmentAnswerReader.SuggestedPain> suggested, List<String> areas,
                                    Filing filing) {
        if (areas.isEmpty()) {
            // A pain is filed in an area; an experience in none gives the pains nowhere to be.
            return suggested.size();
        }
        var area = areas.getFirst();
        for (var pain : suggested) {
            filing.add(SuggestionKind.PAIN, area, pain.statement(), pain.language(), Map.of(), pain.seenIn(),
                    pain.grounds());
        }
        return 0;
    }

    /**
     * Helix's suggestions from one answer, gathered and then filed in the
     * suggestion register in one call, as whoever the request was for. Each is
     * INTERNAL, as every enrichment suggestion is, and traced on the request
     * as a {@code SUG-} (V099).
     */
    private final class Filing {
        private final Job job;
        private final List<HelixSuggestionRegister.NewSuggestion> pending = new ArrayList<>();
        private final List<List<EnrichmentAnswerReader.SeenIn>> seen = new ArrayList<>();

        Filing(Job job) {
            this.job = job;
        }

        void add(SuggestionKind kind, String area, String text, String language, Map<String, Object> detail,
                 List<EnrichmentAnswerReader.SeenIn> seenIn) {
            add(kind, area, text, language, detail, seenIn, Grounds.UNSAID);
        }

        /**
         * ADR-103 amendment 2, P3: what the item stands on (observed or inferred, why, its sources) is kept on its
         * detail, and any place it speaks for ISC is flagged there ({@code speaksForIsc}) for the person who reads it.
         */
        void add(SuggestionKind kind, String area, String text, String language, Map<String, Object> detail,
                 List<EnrichmentAnswerReader.SeenIn> seenIn, Grounds grounds) {
            var kept = new LinkedHashMap<String, Object>(detail);
            (grounds == null ? Grounds.UNSAID : grounds).asMap().forEach(kept::putIfAbsent);
            var claims = IscClaims.in(text, kept);
            if (!claims.isEmpty()) {
                kept.put("speaksForIsc", claims);
            }
            kept.putIfAbsent("askedUnder", EnrichmentPrompt.PROMPT_REVISION);
            pending.add(new HelixSuggestionRegister.NewSuggestion(kind, area,
                    job.source() == null ? null : job.source().experienceRef(), job.publicId(), text, language,
                    kept, places(seenIn), Classification.INTERNAL));
            seen.add(seenIn);
        }

        /** Files what was gathered; returns the SUG- refs, in the order they were added. */
        List<String> file(Made made) {
            if (pending.isEmpty()) {
                return List.of();
            }
            var filed = helixSuggestions.suggest(List.copyOf(pending), job.caller());
            var refs = new ArrayList<String>();
            for (var i = 0; i < filed.size(); i++) {
                made.add(EnrichmentSuggestion.ObjectKind.SUGGESTION, filed.get(i).ref(), 1, seen.get(i));
                refs.add(filed.get(i).ref());
            }
            return refs;
        }
    }

    /** The suggestion rows of one request, numbered per kind in the order they were proposed. */
    private static final class Made {
        private final UUID requestId;
        private final Instant at;
        private final List<EnrichmentSuggestion> rows = new ArrayList<>();

        Made(UUID requestId, Instant at) {
            this.requestId = requestId;
            this.at = at;
        }

        void add(EnrichmentSuggestion.ObjectKind kind, String ref, long version,
                 List<EnrichmentAnswerReader.SeenIn> seenIn) {
            add(kind, ref, version, seenIn, null);
        }

        void add(EnrichmentSuggestion.ObjectKind kind, String ref, long version,
                 List<EnrichmentAnswerReader.SeenIn> seenIn, Map<String, Object> weight) {
            rows.add(new EnrichmentSuggestion(requestId, kind, ref, version,
                    seenIn.stream().map(EnrichmentAnswerReader.SeenIn::asMap).toList(), weight, count(kind), at));
        }

        int count(EnrichmentSuggestion.ObjectKind kind) {
            return (int) rows.stream().filter(r -> r.getObjectKind() == kind).count();
        }

        List<String> refs(EnrichmentSuggestion.ObjectKind kind) {
            return rows.stream().filter(r -> r.getObjectKind() == kind).map(EnrichmentSuggestion::getObjectRef)
                    .toList();
        }
    }

    private void fail(Job job, String failure, String threadId, String text) {
        var why = failure == null || failure.isBlank() ? advisor.name() + " gave no answer." : failure;
        var failed = Boolean.TRUE.equals(tx.execute(status -> {
            var row = requests.findById(job.id()).orElseThrow();
            if (row.getStatus().isFinished()) {
                return false;
            }
            row.failed(why, threadId, text, clock.instant());
            requests.save(row);
            var detail = detail(job);
            detail.put("failure", why);
            audit.recordFailed(job.caller(), EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                    row.getId(), job.publicId(), null, detail);
            return true;
        }));
        if (failed && job.kind() == EnrichmentKind.PAIN_WEIGHT && job.pain() != null) {
            // 23 November 2026: Labeeb and Nawaar were told a weighing "arrives later", and for a pain Helix refused
            // it never did. Heard by the session that brought it (PainWeighedRelay), once this has committed.
            try {
                events.publishEvent(new PainNotWeighed(job.publicId(), advisor.name(), job.pain().painRef(),
                        job.pain().version(), why));
            } catch (RuntimeException untold) {
                log.warn("{}: that {} was not weighed was not told: {}", job.publicId(), job.pain().painRef(),
                        untold.getMessage());
            }
        }
    }

    private LinkedHashMap<String, Object> detail(Job job) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("kind", job.kind().name());
        detail.put("trigger", job.trigger().name());
        if (job.source() != null) {
            detail.put("experience", job.source().experienceRef());
            detail.put("experienceVersion", job.source().version());
        } else if (job.pain() != null) {
            detail.put("pain", job.pain().painRef());
            detail.put("painVersion", job.pain().version());
            detail.put("area", job.pain().areaCode());
        } else if (job.conversation() != null) {
            detail.put("area", job.conversation().areaCode());
        } else if (job.persona() != null) {
            detail.put("persona", job.persona().code());
            detail.put("personaRef", job.persona().personaRef());
            detail.put("personaVersion", job.persona().askedVersion());
            detail.put("pain", job.persona().painRef());
            detail.put("painVersion", job.persona().painVersion());
            detail.put("area", job.persona().subject().painArea());
        } else if (job.link() != null) {
            detail.put("link", job.link().linkRef());
            detail.put("area", job.link().areaCode());
        } else if (job.domain() != null) {
            detail.put("domain", job.domain().code());
            detail.put("domainRef", job.domain().domainRef());
            detail.put("domainVersion", job.domain().version());
            detail.put("area", job.domain().code());
        } else if (job.rank() != null) {
            detail.put("cohort", job.rank().cohort());
            detail.put("pains", job.rank().pains().stream().map(PainSource::painRef).toList());
            detail.put("area", job.rank().areaCode());
        } else {
            detail.put("area", job.idea().areaCode());
        }
        if (!job.facets().isEmpty()) {
            detail.put("facets", job.facets());
        }
        if (job.sessionRef() != null) {
            detail.put("session", job.sessionRef());
        }
        detail.put("endpoint", advisor.name());
        return detail;
    }

    // ---- the queue had no room ---------------------------------------------------

    @Override
    public void reject(UUID requestId, String why) {
        tx.executeWithoutResult(status -> {
            var row = requests.findById(requestId).orElse(null);
            if (row == null || row.getStatus() != EnrichmentStatus.PENDING) {
                return;
            }
            row.failed(why, null, null, clock.instant());
            requests.save(row);
            audit.recordFailed(callerOf(row.getRequester(), row.getRequestedBy()), EnrichmentService.ACTION_REQUESTED,
                    EnrichmentService.OBJECT_ENRICHMENT, row.getId(), row.getPublicId(), null,
                    Map.of("kind", row.getKind().name(), "trigger", row.getTrigger().name(), "failure", why));
        });
    }

    // ---- automatic requests ------------------------------------------------------

    @Override
    public List<UUID> admitAutomatic(UUID experienceId, long version, RateWindow window) {
        if (!properties.auto() || !advisor.readiness().configured()) {
            return List.of();
        }
        try {
            var admitted = tx.execute(status -> decideAutomatic(experienceId, version, window));
            return admitted == null ? List.of() : admitted;
        } catch (DataIntegrityViolationException alreadyAsked) {
            // Another start decided the same version and kind first; once is the rule.
            log.info("Automatic enrichment of {} v{} was already decided elsewhere.", experienceId, version);
            return List.of();
        }
    }

    private List<UUID> decideAutomatic(UUID experienceId, long versionNumber, RateWindow window) {
        var version = experienceVersions.findByExperienceIdAndVersion(experienceId, versionNumber).orElse(null);
        if (version == null) {
            return List.of();
        }
        if (version.getOrigin() == ExperienceOrigin.EXTERNAL_AGENT) {
            // An external agent's own suggestion is never sent back to be widened: no Helix-on-Helix.
            log.debug("{} v{} is an external agent's suggestion; not asked about automatically.",
                    version.getExperience().getPublicId(), versionNumber);
            return List.of();
        }
        var source = sourceOf(version);
        var caller = automaticAgent();
        var now = clock.instant();
        var admitted = new ArrayList<UUID>();
        for (var kind : AUTOMATIC_KINDS) {
            if (requests.existsByExperienceIdAndExperienceVersionAndKindAndTriggerAndRetryOfIsNull(
                    experienceId, source.version(), kind, EnrichmentTrigger.AUTOMATIC)) {
                continue;
            }
            var row = admitOne(kind, source, caller, now, window, null);
            if (row.getStatus() == EnrichmentStatus.PENDING) {
                admitted.add(row.getId());
            }
        }
        requests.flush();
        return admitted;
    }

    /**
     * One automatic request, decided and recorded: REFUSED above the ceiling,
     * FAILED past the hourly allowance, otherwise PENDING. The caller has
     * already made sure none stands for this version and kind.
     *
     * @param forDraft why, when a composed draft asked (fix 4), kept in the audit; null for the automatic
     *                 enrichment of a proposed or confirmed version
     */
    private EnrichmentRequest admitOne(EnrichmentKind kind, Source source, CallerIdentity caller, Instant now,
                                       RateWindow window, String forDraft) {
        if (!properties.admits(source.classification())) {
            var why = EnrichmentService.aboveCeiling(source, properties);
            var row = requests.save(automaticRow(kind, source, caller, now, EnrichmentStatus.REFUSED, why, null));
            var detail = new LinkedHashMap<String, Object>(Map.of("reason", "above the enrichment ceiling",
                    "experience", source.experienceRef(), "kind", kind.name(), "trigger", "AUTOMATIC",
                    "classification", String.valueOf(source.classification()),
                    "ceiling", properties.ceiling().name()));
            if (forDraft != null) {
                detail.put("because", forDraft);
            }
            audit.recordDenied(caller, EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                    row.getId(), row.getPublicId(), null, detail);
            return row;
        }
        if (!window.tryTake()) {
            var row = requests.save(automaticRow(kind, source, caller, now, EnrichmentStatus.FAILED,
                    LIMIT_REACHED, null));
            var detail = new LinkedHashMap<String, Object>(Map.of("experience", source.experienceRef(),
                    "kind", kind.name(), "trigger", "AUTOMATIC", "failure", LIMIT_REACHED,
                    "perHour", window.perHour()));
            if (forDraft != null) {
                detail.put("because", forDraft);
            }
            audit.recordFailed(caller, EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                    row.getId(), row.getPublicId(), null, detail);
            return row;
        }
        return requests.save(automaticRow(kind, source, caller, now, EnrichmentStatus.PENDING, null, null));
    }

    // ---- the gaps of a composed draft (fix 4, ADR-074) ---------------------------

    @Override
    public List<Asked> admitGaps(UUID experienceId, long version, List<String> kinds, RateWindow window) {
        if (!properties.auto() || !advisor.readiness().configured() || kinds == null || kinds.isEmpty()) {
            return List.of();
        }
        try {
            var asked = tx.execute(status -> decideGaps(experienceId, version, kinds, window, true));
            return asked == null ? List.of() : asked;
        } catch (DataIntegrityViolationException alreadyAsked) {
            // Another start asked the same version and kind first; what it asked is the answer.
            var asked = tx.execute(status -> decideGaps(experienceId, version, kinds, window, false));
            return asked == null ? List.of() : asked;
        }
    }

    /**
     * For each kind: the automatic request that stands for the version and
     * kind, else — when {@code ask} — a new one. Helix is asked once per
     * version and kind, whoever wanted it first.
     */
    private List<Asked> decideGaps(UUID experienceId, long versionNumber, List<String> kinds, RateWindow window,
                                   boolean ask) {
        var version = experienceVersions.findByExperienceIdAndVersion(experienceId, versionNumber).orElse(null);
        if (version == null || version.getOrigin() == ExperienceOrigin.EXTERNAL_AGENT) {
            // No Helix-on-Helix: an external agent's own suggestion is not sent back to be widened.
            return List.of();
        }
        var source = sourceOf(version);
        var caller = automaticAgent();
        var now = clock.instant();
        var out = new ArrayList<Asked>();
        for (var name : new java.util.LinkedHashSet<>(kinds)) {
            var kind = EnrichmentKind.valueOf(name);
            if (!kind.aboutAnExperience()) {
                continue;
            }
            var standing = requests.findFirstByExperienceIdAndExperienceVersionAndKindAndTriggerAndRetryOfIsNull(
                    experienceId, source.version(), kind, EnrichmentTrigger.AUTOMATIC);
            if (standing.isPresent()) {
                var r = standing.get();
                out.add(new Asked(r.getId(), r.getPublicId(), kind.name(), r.getStatus().name(), false));
                continue;
            }
            if (!ask) {
                continue;
            }
            var row = admitOne(kind, source, caller, now, window, DRAFT_GAP);
            out.add(new Asked(row.getId(), row.getPublicId(), kind.name(), row.getStatus().name(),
                    row.getStatus() == EnrichmentStatus.PENDING));
        }
        requests.flush();
        return out;
    }

    private EnrichmentRequest automaticRow(EnrichmentKind kind, Source source, CallerIdentity caller, Instant at,
                                           EnrichmentStatus status, String failure, UUID retryOf) {
        return new EnrichmentRequest(publicIds.nextEnrichmentPublicId(), kind, EnrichmentTrigger.AUTOMATIC,
                source.experienceId(), source.version(), null, null, requesterOf(caller), retryOf, advisor.name(),
                advisor.channel(), AUTOMATIC_REQUESTED_BY, at, status, failure);
    }

    // ---- the manufacturing engine's drafts (ADR-093) -------------------------------

    @Override
    public List<Asked> admitFacetDraft(UUID experienceId, long version, List<String> facets,
                                       List<Map<String, String>> principleChoices, RateWindow window) {
        if (!properties.auto() || !advisor.readiness().configured() || facets == null || facets.isEmpty()) {
            return List.of();
        }
        try {
            var asked = tx.execute(status -> decideFacetDraft(experienceId, version, facets, principleChoices, window));
            return asked == null ? List.of() : asked;
        } catch (DataIntegrityViolationException alreadyAsked) {
            // Another sweep asked the same version and set first; what it asked is the answer.
            log.info("The facet draft of {} v{} was already decided elsewhere.", experienceId, version);
            return List.of();
        }
    }

    /**
     * The request that stands for this version and facet set, else a new one. One that waited for the hourly allowance
     * is asked again once, as a retry naming it, when the hour has room: the engine's drafts are not lost to a busy
     * hour, and are never asked twice.
     */
    private List<Asked> decideFacetDraft(UUID experienceId, long versionNumber, List<String> facets,
                                         List<Map<String, String>> principleChoices, RateWindow window) {
        var version = experienceVersions.findByExperienceIdAndVersion(experienceId, versionNumber).orElse(null);
        if (version == null || version.getOrigin() == ExperienceOrigin.EXTERNAL_AGENT) {
            return List.of();
        }
        var set = String.join(",", facets.stream().distinct().sorted().toList());
        var source = sourceOf(version);
        var stands = requests.automaticFacetDraft(experienceId, source.version(), set);
        if (stands.isPresent()) {
            var first = stands.get();
            var retried = requests.findByRetryOf(first.getId());
            var latest = retried.orElse(first);
            var waited = latest == first && first.getStatus() == EnrichmentStatus.FAILED
                    && LIMIT_REACHED.equals(first.getFailure());
            if (!waited || !window.hasRoom()) {
                return List.of(new Asked(latest.getId(), latest.getPublicId(), latest.getKind().name(),
                        latest.getStatus().name(), false));
            }
            window.tryTake();
            var retry = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(),
                    EnrichmentKind.FACET_DRAFT, EnrichmentTrigger.AUTOMATIC, experienceId, source.version(), null,
                    first.getInput(), requesterOf(automaticAgent()), first.getId(), advisor.name(), advisor.channel(),
                    AUTOMATIC_REQUESTED_BY, clock.instant(), EnrichmentStatus.PENDING, null));
            facetDraftAudit(retry, source, set, null);
            return List.of(new Asked(retry.getId(), retry.getPublicId(), retry.getKind().name(),
                    retry.getStatus().name(), true));
        }
        var input = new LinkedHashMap<String, Object>();
        input.put("facets", set);
        input.put("purpose", "manufacturing");
        if (principleChoices != null && !principleChoices.isEmpty()) {
            input.put("principleChoices", principleChoices);
        }
        var caller = automaticAgent();
        var now = clock.instant();
        EnrichmentRequest row;
        if (!properties.admits(source.classification())) {
            row = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(), EnrichmentKind.FACET_DRAFT,
                    EnrichmentTrigger.AUTOMATIC, experienceId, source.version(), null, input, requesterOf(caller), null,
                    advisor.name(), advisor.channel(), AUTOMATIC_REQUESTED_BY, now, EnrichmentStatus.REFUSED,
                    EnrichmentService.aboveCeiling(source, properties)));
        } else if (!window.tryTake()) {
            row = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(), EnrichmentKind.FACET_DRAFT,
                    EnrichmentTrigger.AUTOMATIC, experienceId, source.version(), null, input, requesterOf(caller), null,
                    advisor.name(), advisor.channel(), AUTOMATIC_REQUESTED_BY, now, EnrichmentStatus.FAILED,
                    LIMIT_REACHED));
        } else {
            row = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(), EnrichmentKind.FACET_DRAFT,
                    EnrichmentTrigger.AUTOMATIC, experienceId, source.version(), null, input, requesterOf(caller), null,
                    advisor.name(), advisor.channel(), AUTOMATIC_REQUESTED_BY, now, EnrichmentStatus.PENDING, null));
        }
        facetDraftAudit(row, source, set, window);
        requests.flush();
        return List.of(new Asked(row.getId(), row.getPublicId(), row.getKind().name(), row.getStatus().name(),
                row.getStatus() == EnrichmentStatus.PENDING));
    }

    private void facetDraftAudit(EnrichmentRequest row, Source source, String facets, RateWindow window) {
        var caller = automaticAgent();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("kind", EnrichmentKind.FACET_DRAFT.name());
        detail.put("trigger", "AUTOMATIC");
        detail.put("because", MANUFACTURING);
        detail.put("experience", source.experienceRef());
        detail.put("facets", facets);
        switch (row.getStatus()) {
            case REFUSED -> {
                detail.put("reason", "above the enrichment ceiling");
                detail.put("classification", String.valueOf(source.classification()));
                detail.put("ceiling", properties.ceiling().name());
                audit.recordDenied(caller, EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                        row.getId(), row.getPublicId(), null, detail);
            }
            case FAILED -> {
                detail.put("failure", row.getFailure());
                if (window != null) {
                    detail.put("perHour", window.perHour());
                }
                audit.recordFailed(caller, EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                        row.getId(), row.getPublicId(), null, detail);
            }
            default -> audit.recordAllowed(caller, EnrichmentService.ACTION_REQUESTED,
                    EnrichmentService.OBJECT_ENRICHMENT, row.getId(), row.getPublicId(), null, detail);
        }
    }

    // ---- in the background of a conversation (ADR-053 amendment 3) -------------

    @Override
    public List<UUID> admitBackground(String sessionPublicId, RateWindow window, RateWindow background) {
        if (!properties.backgroundOn() || !advisor.readiness().configured() || focus == null) {
            return List.of();
        }
        try {
            var admitted = tx.execute(status -> decideBackground(sessionPublicId, window, background));
            return admitted == null ? List.of() : admitted;
        } catch (DataIntegrityViolationException alreadyAsked) {
            // Another look decided the same ask first; once is the rule.
            log.info("Background enrichment for {} was already decided elsewhere.", sessionPublicId);
            return List.of();
        }
    }

    /**
     * What the conversation's background asks, in order, within its caps: the facets EdrakQi presses for (FACETS, once
     * per experience version and facet set); an experience matched here (SIMILAR_EXPERIENCES, KNOWLEDGE and
     * TRANSACTION_PATTERNS, once per version as every automatic request); and the conversation itself, by its area:
     * on the opening topic, nothing in focus and the person having spoken often enough, its purpose
     * (SIMILAR_EXPERIENCES); on a topic it moved to (ADR-079), the person having spoken {@code backgroundTopicTurns}
     * times on it, that topic's subject (SIMILAR_EXPERIENCES, KNOWLEDGE and TRANSACTION_PATTERNS). The conversation is
     * asked each kind once per topic. Stops at the first ask the allowance has no room for: nothing more is recorded,
     * and a later look asks it.
     *
     * <p>Every background ask names the topic it was asked under ({@link TopicAsks#VERSION}), so the cap per topic,
     * the next move's Helix suggestions and the context package all read what belongs to the topic the conversation is
     * on now.
     */
    private List<UUID> decideBackground(String sessionPublicId, RateWindow window, RateWindow background) {
        var conversation = focus.read(sessionPublicId);
        if (conversation == null) {
            return List.of();
        }
        var room = backgroundRoom(properties, conversation.moved(), conversation.caused(),
                conversation.causedInTopic());
        var asks = new Asks(conversation.sessionRef(), conversation.topicVersion(), window, background);
        if (conversation.moved()) {
            // The topic it moved to comes first: it is what the person is talking about, and nothing was asked of it.
            room -= aboutTheTopic(conversation, asks, room);
        }
        for (var pressed : conversation.pressed()) {
            if (room <= 0 || asks.spent) {
                break;
            }
            var version = pressedVersion(pressed);
            if (version == null || version.getOrigin() == ExperienceOrigin.EXTERNAL_AGENT) {
                continue;
            }
            var facets = String.join(",", pressed.facets());
            var source = sourceOf(version);
            if (requests.automaticFacetsAsked(source.experienceId(), source.version(), facets)) {
                continue;
            }
            var input = new LinkedHashMap<String, Object>();
            input.put("facets", facets);
            input.put("sessionRef", conversation.sessionRef());
            if (asks.about(EnrichmentKind.FACETS, source, input)) {
                room--;
            }
        }
        for (var ref : conversation.matched()) {
            if (room <= 0 || asks.spent) {
                break;
            }
            var experience = experienceRepository.findByPublicId(ref).orElse(null);
            var version = experience == null ? null : sourceVersion(experience.getId());
            if (version == null || version.getOrigin() == ExperienceOrigin.EXTERNAL_AGENT) {
                continue;
            }
            var source = sourceOf(version);
            for (var kind : MATCHED_KINDS) {
                if (room <= 0 || asks.spent) {
                    break;
                }
                // The ledger every automatic request keeps: asked before, for any reason, is not asked again.
                if (requests.existsByExperienceIdAndExperienceVersionAndKindAndTriggerAndRetryOfIsNull(
                        source.experienceId(), source.version(), kind, EnrichmentTrigger.AUTOMATIC)) {
                    continue;
                }
                if (asks.about(kind, source, Map.of("sessionRef", conversation.sessionRef()))) {
                    room--;
                }
            }
        }
        if (!conversation.moved() && room > 0 && !asks.spent && conversation.nothingInFocus()
                && conversation.areaCode() != null && conversation.humanTurns() >= properties.backgroundTurns()
                && !requests.automaticTopicAsked(conversation.sessionRef(), EnrichmentKind.SIMILAR_EXPERIENCES.name(),
                String.valueOf(conversation.topicVersion()))) {
            // The opening topic, as before ADR-079: experiences like it, once, when nothing else is in focus.
            asks.aboutTheConversation(conversation, EnrichmentKind.SIMILAR_EXPERIENCES);
        }
        requests.flush();
        return List.copyOf(asks.admitted);
    }

    /**
     * How many more background asks a conversation may cause now. After a shift: per topic, under a ceiling for the
     * whole conversation, so a conversation that moves is asked about each of its topics and one that moves too often
     * cannot spend the share on itself. On the opening topic the per-topic cap does not apply: a conversation that
     * never moves keeps the {@value #OPENING_TOPIC_CAP} it had before ADR-079, within the same ceiling. Applied there,
     * the per-topic 4 would have cut every conversation that never shifts from 6 asks to 4.
     */
    static int backgroundRoom(EnrichmentProperties properties, boolean moved, long caused, long causedInTopic) {
        var ceiling = properties.backgroundPerSession() - caused;
        if (!moved) {
            return (int) Math.min(Math.min(OPENING_TOPIC_CAP, properties.backgroundPerSession()) - caused, ceiling);
        }
        return (int) Math.min(properties.backgroundPerTopic() - causedInTopic, ceiling);
    }

    /** Background asks a conversation on its opening topic may cause: the per-conversation cap before ADR-079. */
    static final int OPENING_TOPIC_CAP = 6;

    /**
     * The topic the conversation moved to, by its area and subject (ADR-079 part 4): each of {@link #MATCHED_KINDS}
     * not yet asked under this topic, in that order, once the person has spoken {@code backgroundTopicTurns} times on
     * it — a subject alone, the moment it is named, says too little to ask about. Whatever else is in focus: in
     * SES-00000995 the old topic's experiences stayed matched and the new one was never asked about. Returns how
     * many were recorded.
     */
    private int aboutTheTopic(ConversationFocus.Focus conversation, Asks asks, int room) {
        if (conversation.areaCode() == null || conversation.subject() == null || conversation.subject().isBlank()
                || conversation.topicTurns() < properties.backgroundTopicTurns()) {
            return 0;
        }
        if (conversation.topic() != null && conversation.topic().unnamed()) {
            // «عندي الم جديد» is not a subject: Helix is asked once the person has said what the new work is.
            return 0;
        }
        if (!subjectMayLeave(conversation)) {
            return 0;
        }
        var recorded = 0;
        for (var kind : MATCHED_KINDS) {
            if (recorded >= room || asks.spent) {
                break;
            }
            if (requests.automaticTopicAsked(conversation.sessionRef(), kind.name(),
                    String.valueOf(conversation.topicVersion()))) {
                continue;
            }
            if (asks.aboutTheConversation(conversation, kind)) {
                recorded++;
            }
        }
        return recorded;
    }

    /**
     * Whether the topic's subject may be sent to Helix: the person's own words, so held to the rule every outbound
     * use of them follows ({@link Phrases#classificationOf}). A subject carrying a confidentiality marker counts as
     * CONFIDENTIAL; it leaves only when the conversation's clearance and the enrichment ceiling both admit that. A
     * subject that may not leave is not asked about at all (nothing is recorded, so nothing about it is described
     * outside), and is logged once per topic.
     */
    private boolean subjectMayLeave(ConversationFocus.Focus conversation) {
        var classification = Phrases.classificationOf(conversation.subject());
        var clearance = conversation.clearance() == null ? Classification.INTERNAL : conversation.clearance();
        if (properties.admits(classification) && clearance.isAtLeastAsSensitiveAs(classification)) {
            return true;
        }
        if (withheldSubjects.add(conversation.sessionRef() + "#" + conversation.topicVersion())) {
            log.info("{}: Helix is not asked about topic {}: its subject reads as {}, above what may leave "
                            + "(clearance {}, edrak.enrichment.ceiling {}).", conversation.sessionRef(),
                    conversation.topicVersion(), classification, clearance, properties.ceiling());
        }
        return false;
    }

    /** The version an insistence named, or the experience's confirmed version, else its latest proposed one. */
    private ExperienceVersion pressedVersion(ConversationFocus.Pressed pressed) {
        var experience = experienceRepository.findByPublicId(pressed.experienceRef()).orElse(null);
        if (experience == null) {
            return null;
        }
        if (pressed.version() != null) {
            var named = experienceVersions.findByExperienceIdAndVersion(experience.getId(), pressed.version());
            if (named.isPresent()) {
                return named.get();
            }
        }
        return sourceVersion(experience.getId());
    }

    /** The confirmed version, else the latest that is still a live design (proposed). */
    private java.util.Optional<ExperienceVersion> sourceVersionOf(UUID experienceId) {
        var confirmed = experienceVersions.findByExperienceIdAndState(experienceId,
                com.isc.edrak.governance.LifecycleState.CONFIRMED);
        if (confirmed.isPresent()) {
            return confirmed;
        }
        return experienceVersions.findByExperienceIdOrderByVersionAsc(experienceId).stream()
                .filter(v -> v.getState() == com.isc.edrak.governance.LifecycleState.PROPOSED)
                .max(java.util.Comparator.comparingLong(ExperienceVersion::getVersion));
    }

    private ExperienceVersion sourceVersion(UUID experienceId) {
        return sourceVersionOf(experienceId).orElse(null);
    }

    /**
     * The asks of one look at a conversation: each REFUSED above the ceiling, or PENDING when the allowance and its
     * background share both have room — or, when either has none, not recorded at all, and nothing more asked.
     */
    private final class Asks {
        private final String sessionRef;
        private final int topicVersion;
        private final RateWindow window;
        private final RateWindow background;
        private final CallerIdentity caller = automaticAgent();
        private final Instant now = clock.instant();
        private final List<UUID> admitted = new ArrayList<>();
        private boolean spent;

        Asks(String sessionRef, int topicVersion, RateWindow window, RateWindow background) {
            this.sessionRef = sessionRef;
            this.topicVersion = topicVersion;
            this.window = window;
            this.background = background;
        }

        /** About an experience. True when it was recorded (PENDING or REFUSED). */
        boolean about(EnrichmentKind kind, Source source, Map<String, Object> input) {
            if (!properties.admits(source.classification())) {
                record(kind, source.experienceId(), source.version(), null, input, EnrichmentStatus.REFUSED,
                        EnrichmentService.aboveCeiling(source, properties), source.experienceRef(),
                        source.classification());
                return true;
            }
            if (!take()) {
                return false;
            }
            admitted.add(record(kind, source.experienceId(), source.version(), null, input,
                    EnrichmentStatus.PENDING, null, source.experienceRef(), source.classification()).getId());
            return true;
        }

        /**
         * About the conversation itself: its area and, on the opening topic, its agent's purpose; on a topic it moved
         * to (ADR-079), that topic's subject — a short phrase, never the person's turns, and never the purpose the
         * person moved away from. Held to the conversation's clearance: one held above the ceiling is not described
         * outside. True when it was recorded (PENDING or REFUSED).
         */
        boolean aboutTheConversation(ConversationFocus.Focus conversation, EnrichmentKind kind) {
            var input = new LinkedHashMap<String, Object>();
            input.put("sessionRef", conversation.sessionRef());
            input.put("area", conversation.areaCode());
            if (conversation.moved()) {
                input.put(TopicAsks.SUBJECT, clipped(conversation.subject()));
            } else {
                var purpose = clipped(conversation.purpose());
                if (purpose != null) {
                    input.put("purpose", purpose);
                }
            }
            var clearance = conversation.clearance() == null ? Classification.INTERNAL : conversation.clearance();
            if (!properties.admits(clearance)) {
                record(kind, null, null, conversation.areaCode(), input,
                        EnrichmentStatus.REFUSED, ("%s is held at %s; EdrakQi describes nothing above %s to an outside "
                                + "agent (edrak.enrichment.ceiling).").formatted(conversation.sessionRef(), clearance,
                                properties.ceiling()), null, clearance);
                return true;
            }
            // C-10: the purpose is the session's own words; a confidentiality marker in it keeps it inside ISC.
            if (!admitsWords((String) input.get("purpose"))) {
                record(kind, null, null, conversation.areaCode(), input, EnrichmentStatus.REFUSED,
                        ("%s's purpose carries a confidentiality marker; EdrakQi describes nothing above %s to an "
                                + "outside agent (edrak.enrichment.ceiling).").formatted(conversation.sessionRef(),
                                properties.ceiling()), null, Classification.CONFIDENTIAL);
                return true;
            }
            if (!take()) {
                return false;
            }
            admitted.add(record(kind, null, null, conversation.areaCode(), input,
                    EnrichmentStatus.PENDING, null, null, clearance).getId());
            return true;
        }

        /** One from the background share and one from the allowance, or neither. */
        private boolean take() {
            if (spent || (background != null && !background.hasRoom()) || !window.hasRoom()) {
                spent = true;
                log.info("{}: background enrichment waits for the hourly allowance ({} an hour, {} for "
                        + "conversations).", sessionRef, window.perHour(), background == null ? "all" : background.perHour());
                return false;
            }
            window.tryTake();
            if (background != null) {
                background.tryTake();
            }
            return true;
        }

        private EnrichmentRequest record(EnrichmentKind kind, UUID experienceId, Integer version, String area,
                                         Map<String, Object> input, EnrichmentStatus status, String failure,
                                         String experienceRef, Classification classification) {
            // Every background ask names the topic it was asked under (ADR-079): its cap, and what is offered from
            // it, are the topic's.
            var named = new LinkedHashMap<String, Object>(input);
            named.put(TopicAsks.VERSION, String.valueOf(topicVersion));
            var row = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(), kind,
                    EnrichmentTrigger.AUTOMATIC, experienceId, version, area, named,
                    requesterOf(caller), null, advisor.name(), advisor.channel(), AUTOMATIC_REQUESTED_BY, now, status,
                    failure));
            var detail = new LinkedHashMap<String, Object>();
            detail.put("kind", kind.name());
            detail.put("trigger", "AUTOMATIC");
            detail.put("because", BACKGROUND);
            detail.put("session", sessionRef);
            detail.put("topicVersion", topicVersion);
            if (experienceRef != null) {
                detail.put("experience", experienceRef);
            } else {
                detail.put("area", area);
            }
            if (input.get("facets") != null) {
                detail.put("facets", input.get("facets"));
            }
            if (status == EnrichmentStatus.REFUSED) {
                detail.put("reason", "above the enrichment ceiling");
                detail.put("classification", String.valueOf(classification));
                detail.put("ceiling", properties.ceiling().name());
                audit.recordDenied(caller, EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                        row.getId(), row.getPublicId(), null, detail);
            }
            return row;
        }
    }

    // ---- a pain not on the list (ADR-053 amendment 2) ----------------------------

    /** Which pains may go to the advisor (EOC-001 art. 11; ADR-090); null in a test that builds the worker by hand. */
    private com.isc.edrak.pain.AdvisorDisclosure disclosure;
    /** The people met with a pain, kept with each weighing for a re-weighing on demand (ADR-090). */
    private com.isc.edrak.pain.PainObservations observations;
    /** The cohorts of competing pains (PAIN_RANK, ADR-090). */
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDisclosure(com.isc.edrak.pain.AdvisorDisclosure disclosure) {
        this.disclosure = disclosure;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setObservations(com.isc.edrak.pain.PainObservations observations) {
        this.observations = observations;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setJdbc(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<UUID> admitPainWeight(String painRef, long version, RateWindow window) {
        return admitPainWeight(painRef, version, WeighBasis.NEW, window);
    }

    @Override
    public List<UUID> admitPainWeight(String painRef, long version, String basis, RateWindow window) {
        if (!properties.auto() || !advisor.readiness().configured()) {
            return List.of();
        }
        try {
            var admitted = tx.execute(status -> decidePainWeight(painRef, version, WeighBasis.of(basis), window));
            return admitted == null ? List.of() : admitted;
        } catch (DataIntegrityViolationException alreadyAsked) {
            log.info("Automatic weighing of {} v{} ({}) was already decided elsewhere.", painRef, version, basis);
            return List.of();
        }
    }

    private List<UUID> decidePainWeight(String painRef, long versionNumber, String basis, RateWindow window) {
        var version = painRepository.findByPublicId(painRef)
                .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), versionNumber)).orElse(null);
        if (version == null) {
            return List.of();
        }
        if (version.getOrigin() == PainOrigin.EXTERNAL_AGENT) {
            // An external agent's own pain is never sent back to be weighed: no Helix-on-Helix.
            return List.of();
        }
        var confirmed = version.getState() == com.isc.edrak.governance.LifecycleState.CONFIRMED;
        if (!WeighBasis.pending(basis) && !confirmed) {
            // Weighed again only as a person confirmed it (ADR-090); a pending wording is weighed as NEW or REVISED.
            return List.of();
        }
        if (WeighBasis.REVISED.equals(basis) && (confirmed || painVersions.findByPainIdOrderByVersionDesc(
                version.getPain().getId()).stream().anyMatch(v -> v.getState()
                == com.isc.edrak.governance.LifecycleState.CONFIRMED))) {
            // A rewording of a pain a person confirmed waits for that person, as a confirmed pain's next wording does.
            log.info("{} v{} is not weighed as reworded: a version of it stands confirmed.", painRef, versionNumber);
            return List.of();
        }
        UUID retryOf = null;
        if (requests.automaticPainWeightAsked(painRef, String.valueOf(versionNumber), basis)) {
            retryOf = failedAsk(painRef, versionNumber, basis);
            if (retryOf == null) {
                return List.of();
            }
        }
        if (disclosure != null && !disclosure.mayBeWeighed(painRef, confirmed)) {
            // Not recorded: nothing was asked, and the catch-up asks once the Article 11 in force allows it.
            log.info("{} v{} is not weighed: an expert's pain goes to the external advisor only as the Article 11 in "
                    + "force allows: confirmed under the amendment, or proposed under its v3 (ADR-090 amendment 1).",
                    painRef, versionNumber);
            return List.of();
        }
        var source = painSourceOf(version);
        var caller = automaticAgent();
        var now = clock.instant();
        var needless = needless(source, null, true, basis);
        if (needless != null) {
            // Not an error, and not recorded or audited, as a version asked before is not: the weighing that makes
            // this one needless is on the record already. The log says which.
            log.info("{} v{} is not weighed: {}.", painRef, versionNumber, needless);
            return List.of();
        }
        if (!properties.admits(source.classification())) {
            var why = ("%s v%d is %s; EdrakQi describes nothing above %s to an outside agent "
                    + "(edrak.enrichment.ceiling).").formatted(painRef, versionNumber, source.classification(),
                    properties.ceiling());
            var row = requests.save(painWeightRow(source, caller, now, EnrichmentStatus.REFUSED, why, basis));
            audit.recordDenied(caller, EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                    row.getId(), row.getPublicId(), null, Map.of("reason", "above the enrichment ceiling",
                            "pain", painRef, "kind", EnrichmentKind.PAIN_WEIGHT.name(), "trigger", "AUTOMATIC",
                            "classification", String.valueOf(source.classification()),
                            "ceiling", properties.ceiling().name()));
            return List.of();
        }
        if (retryOf != null && !window.hasRoom()) {
            // A failed catch-up asked again: not recorded past the allowance; the next hour's catch-up asks it.
            log.info("{} v{} waits for the pains' allowance to be caught up again.", painRef, versionNumber);
            return List.of();
        }
        if (!window.tryTake()) {
            // Kept, and asked again when the hour has room (admitWaitingPainWeights): FAILED is what the record says
            // of this ask; the retry that names it is the weighing.
            var row = requests.save(painWeightRow(source, caller, now, EnrichmentStatus.FAILED, LIMIT_REACHED, basis));
            audit.recordFailed(caller, EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                    row.getId(), row.getPublicId(), null, Map.of("pain", painRef,
                            "kind", EnrichmentKind.PAIN_WEIGHT.name(), "trigger", "AUTOMATIC",
                            "failure", LIMIT_REACHED, "perHour", window.perHour(),
                            "waits", "asked again when the hour has room, for up to " + PAIN_WEIGHT_DAY.toHours()
                                    + " hours"));
            log.info("{} v{} waits for the pains' allowance ({} an hour).", painRef, versionNumber, window.perHour());
            return List.of();
        }
        var id = requests.save(painWeightRow(source, caller, now, EnrichmentStatus.PENDING, null, basis, retryOf))
                .getId();
        requests.flush();
        return List.of(id);
    }

    /**
     * A NEW weighing whose ask failed on Helix's side (no answer, a refusal, its own limit, an answer that weighed
     * nothing, or held back while Article 11 did not allow it) is asked again after this wait, at the next hourly
     * catch-up: the owner, 6 November 2026, "retry them automatically". Our own allowance's failure
     * ({@link #LIMIT_REACHED}) waits in {@link #admitWaitingPainWeights} instead, for its day.
     */
    static final java.time.Duration NEW_RETRY_AFTER = java.time.Duration.ofMinutes(30);
    /**
     * At most this many asks of one pain version as NEW (or REVISED), the first and its retries, since Helix last
     * answered any ask — so a pain Helix never weighs is not asked forever, while one it refused only because it
     * refused everything (23 November 2026: "Helix's product is not set up yet", eleven days) is asked again once it
     * answers again.
     */
    static final int NEW_ATTEMPTS = 5;
    /**
     * At most this many asks of one pain version as NEW (or REVISED) ever: Helix answering other asks gives a pain it
     * keeps failing (say, "answered without weighing the pain") a fresh {@link #NEW_ATTEMPTS}, but not forever.
     */
    static final int NEW_ATTEMPTS_EVER = 3 * NEW_ATTEMPTS;

    /**
     * How long a failed pending weighing waits before it is asked again, after {@code attempts} asks since Helix last
     * answered: {@link #NEW_RETRY_AFTER}, doubling with each ask after the first, at most {@link #PAIN_WEIGHT_DAY}.
     */
    static java.time.Duration retryWait(long attempts) {
        var doublings = Math.min(Math.max(0, attempts - 1), 10);
        var wait = NEW_RETRY_AFTER.multipliedBy(1L << doublings);
        return wait.compareTo(PAIN_WEIGHT_DAY) > 0 ? PAIN_WEIGHT_DAY : wait;
    }

    /** Whether a failed pending weighing last asked at {@code lastAsked} is due again, {@code attempts} asks since Helix last answered. */
    static boolean retryDue(Instant lastAsked, long attempts, Instant now) {
        return attempts < NEW_ATTEMPTS && !lastAsked.isAfter(now.minus(retryWait(attempts)));
    }

    /**
     * When Helix last answered any ask, up to now; null when never, or when nothing can be read (a worker built by
     * hand). An answer recorded after now (a clock moved back, a test's future) is not "since".
     */
    private Instant lastAnswered() {
        if (jdbc == null) {
            return null;
        }
        var at = jdbc.queryForObject("select max(finished_at) from enrichment_request where status = 'ANSWERED' "
                + "and finished_at <= ?", java.sql.Timestamp.class, java.sql.Timestamp.from(clock.instant()));
        return at == null ? null : at.toInstant();
    }

    /** The automatic asks of a pain version on a basis made at or after {@code since} (all of them when null). */
    private long attemptsSince(String painRef, long versionNumber, String basis, Instant since) {
        if (jdbc == null || since == null) {
            return requests.automaticPainWeightAttempts(painRef, String.valueOf(versionNumber), basis);
        }
        var n = jdbc.queryForObject("""
                select count(*) from enrichment_request where kind = 'PAIN_WEIGHT' and trigger = 'AUTOMATIC'
                   and input->>'painRef' = ? and input->>'painVersion' = ? and coalesce(input->>'basis', 'NEW') = ?
                   and requested_at >= ?""", Long.class, painRef, String.valueOf(versionNumber), basis,
                java.sql.Timestamp.from(since));
        return n == null ? 0 : n;
    }

    /**
     * The failed weighing of this version to ask again, or null. On CATCHUP: when its newest attempt (the first ask or
     * a retry) FAILED at least {@link #PAIN_WEIGHT_DAY} ago — a day's wait, as a weighing waits for the allowance at
     * most a day. On NEW or REVISED: when its newest attempt FAILED, not on our own allowance within the day, fewer
     * than {@link #NEW_ATTEMPTS} asks were made since Helix last answered and fewer than {@link #NEW_ATTEMPTS_EVER} in
     * all, and the wait after them is over ({@link #retryWait}). Every other basis is asked once per version, as before.
     */
    private UUID failedAsk(String painRef, long versionNumber, String basis) {
        var isNew = WeighBasis.pending(basis);
        if (!WeighBasis.CATCHUP.equals(basis) && !isNew) {
            return null;
        }
        var latest = requests.latestAutomaticPainWeight(painRef, String.valueOf(versionNumber), basis);
        if (latest.isEmpty() || latest.getFirst().getStatus() != EnrichmentStatus.FAILED) {
            return null;
        }
        var last = latest.getFirst();
        var now = clock.instant();
        if (!isNew) {
            return last.getRequestedAt().isAfter(now.minus(PAIN_WEIGHT_DAY)) ? null : last.getId();
        }
        if (LIMIT_REACHED.equals(last.getFailure()) && last.getRequestedAt().isAfter(now.minus(PAIN_WEIGHT_DAY))) {
            return null;
        }
        var answered = lastAnswered();
        var attempts = attemptsSince(painRef, versionNumber, basis, answered);
        var due = retryDue(last.getRequestedAt(), attempts, now)
                && requests.automaticPainWeightAttempts(painRef, String.valueOf(versionNumber), basis) < NEW_ATTEMPTS_EVER;
        log.info("{} v{} ({}) failed {} time(s) since Helix last answered ({}); asked again: {}.", painRef,
                versionNumber, basis, attempts, answered, due);
        return due ? last.getId() : null;
    }

    /**
     * Why weighing this pain now would ask Helix what it was asked already, or null when it would not: the pain is
     * being weighed or was (in any version), or a pain of the same area worded near-identically ({@link Wording}) was
     * weighed in the last day or is being weighed now. With {@code waiting}, weighings that wait for the allowance
     * count as being weighed, so a flood of near-identical pains past the hour waits as one.
     *
     * @param request the weighing being asked again, never its own reason; null for a first ask
     */
    private String needless(PainSource source, UUID request, boolean waiting, String basis) {
        var since = clock.instant().minus(PAIN_WEIGHT_DAY);
        // A row id no request has, for "except nothing": a null uuid cannot be bound to a native query.
        var except = request == null ? new UUID(0, 0) : request;
        var b = WeighBasis.of(basis);
        if (b.startsWith(WeighBasis.DEMAND)) {
            // Asked again because more people met it (ADR-090): needless only while a weighing is under way.
            return requests.painWeightUnderWay(source.painRef(), except, since, waiting, LIMIT_REACHED)
                    ? "it is being weighed, or waiting to be" : null;
        }
        if (WeighBasis.REVISED.equals(b)) {
            // A new wording (23 November 2026): needless only while a weighing is under way, or once this wording was
            // weighed. An earlier wording's weighing is what the person answered by rewording it.
            if (requests.painWeightUnderWay(source.painRef(), except, since, waiting, LIMIT_REACHED)) {
                return "it is being weighed, or waiting to be";
            }
            return jdbc != null && Boolean.TRUE.equals(jdbc.queryForObject("""
                    select exists(select 1 from enrichment_request where kind = 'PAIN_WEIGHT' and status = 'ANSWERED'
                       and input->>'painRef' = ? and input->>'painVersion' = ? and id <> ?)""", Boolean.class,
                    source.painRef(), String.valueOf(source.version()), except))
                    ? "this wording is weighed already" : null;
        }
        if (!WeighBasis.NEW.equals(b)) {
            // Confirmed (ADR-090): needless once it was weighed with the world view, in any version, or is being.
            return requests.painWeightWithWorld(source.painRef(), except, since, waiting, LIMIT_REACHED)
                    ? "it is weighed already with what the world says of it, being weighed or waiting to be" : null;
        }
        if (requests.painWeightStanding(source.painRef(), except, since, waiting, LIMIT_REACHED)) {
            return "it is weighed already, being weighed or waiting to be";
        }
        for (var weighed : requests.painsWeighedLately(source.areaCode(), source.painRef(), except, since, waiting,
                LIMIT_REACHED)) {
            if (Wording.nearIdentical(source.statement(), weighed.getStatement())) {
                return "it is worded like " + weighed.getRef() + " of " + source.areaCode()
                        + ", weighed in the last day or being weighed";
            }
        }
        return null;
    }

    @Override
    public List<UUID> admitWaitingPainWeights(RateWindow window) {
        if (!properties.auto() || !advisor.readiness().configured() || !window.hasRoom()) {
            return List.of();
        }
        try {
            var admitted = tx.execute(status -> decideWaitingPainWeights(window));
            return admitted == null ? List.of() : admitted;
        } catch (DataIntegrityViolationException alreadyAsked) {
            log.info("A waiting weighing was already asked again elsewhere.");
            return List.of();
        }
    }

    /**
     * The weighings of the last day that waited for the allowance, oldest first, each asked again as a retry naming
     * it while the hour has room. One made needless since is passed over (not failed, not counted) and looked at
     * again next time until its day is out, since what made it needless may itself fail.
     */
    private List<UUID> decideWaitingPainWeights(RateWindow window) {
        var now = clock.instant();
        var admitted = new ArrayList<UUID>();
        for (var waiting : requests.painWeightsWaiting(now.minus(PAIN_WEIGHT_DAY), LIMIT_REACHED)) {
            if (!window.hasRoom()) {
                break;
            }
            var painRef = string(waiting.getInput(), "painRef");
            var versionNumber = Long.parseLong(string(waiting.getInput(), "painVersion"));
            var version = painRepository.findByPublicId(painRef)
                    .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), versionNumber)).orElse(null);
            if (version == null) {
                continue;
            }
            var source = painSourceOf(version);
            if (!properties.admits(source.classification())) {
                // The ceiling was lowered while it waited: what may not leave now does not.
                continue;
            }
            if (disclosure != null && !disclosure.mayBeWeighed(painRef, source.confirmed())) {
                continue; // EOC-001 art. 11: an expert's pain waits for its confirmation and the amended article
            }
            var needless = needless(source, waiting.getId(), false, WeighBasis.of(waiting.getInput()));
            if (needless != null) {
                log.debug("{} ({} v{}) is not asked again: {}.", waiting.getPublicId(), painRef, versionNumber,
                        needless);
                continue;
            }
            window.tryTake();
            var again = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(),
                    EnrichmentKind.PAIN_WEIGHT, EnrichmentTrigger.AUTOMATIC, null, null, waiting.getAreaCode(),
                    new LinkedHashMap<>(waiting.getInput()), waiting.getRequester(), waiting.getId(), advisor.name(),
                    advisor.channel(), AUTOMATIC_REQUESTED_BY, now, EnrichmentStatus.PENDING, null));
            log.info("{} ({} v{}) waited for the pains' allowance; asked again as {}.", waiting.getPublicId(), painRef,
                    versionNumber, again.getPublicId());
            admitted.add(again.getId());
        }
        requests.flush();
        return admitted;
    }

    /** What a PAIN_WEIGHT request holds of its pain: which one and which version, never its words (V091). */
    static Map<String, Object> painInput(PainSource source) {
        var input = new LinkedHashMap<String, Object>();
        input.put("painRef", source.painRef());
        input.put("painVersion", source.version());
        return input;
    }

    /**
     * The same, with why it is weighed, that the world view is asked (ADR-090), and how many people had met it then:
     * what a re-weighing on demand is measured against. Never its words, never who.
     */
    static Map<String, Object> painInput(PainSource source, String basis, Integer people) {
        var input = painInput(source);
        input.put("basis", WeighBasis.of(basis));
        input.put("world", true);
        if (people != null) {
            input.put("people", people);
        }
        return input;
    }

    private EnrichmentRequest painWeightRow(PainSource source, CallerIdentity caller, Instant at,
                                            EnrichmentStatus status, String failure, String basis) {
        return painWeightRow(source, caller, at, status, failure, basis, null);
    }

    private EnrichmentRequest painWeightRow(PainSource source, CallerIdentity caller, Instant at,
                                            EnrichmentStatus status, String failure, String basis, UUID retryOf) {
        Integer people = null;
        if (observations != null) {
            try {
                people = observations.peopleOf(source.painRef());
            } catch (RuntimeException unread) {
                people = null;
            }
        }
        return new EnrichmentRequest(publicIds.nextEnrichmentPublicId(), EnrichmentKind.PAIN_WEIGHT,
                EnrichmentTrigger.AUTOMATIC, null, null, source.areaCode(), painInput(source, basis, people),
                requesterOf(caller), retryOf, advisor.name(), advisor.channel(), AUTOMATIC_REQUESTED_BY, at, status,
                failure);
    }

    // ---- confirmed pains competing with each other (ADR-090) ---------------------

    /** At most this many confirmed pains are ranked against each other in one ask. */
    static final int RANK_MOST = 10;

    @Override
    public List<UUID> admitPainRank(String painRef, RateWindow window) {
        if (!properties.auto() || !advisor.readiness().configured() || jdbc == null) {
            return List.of();
        }
        try {
            var admitted = tx.execute(status -> decidePainRank(painRef, window));
            return admitted == null ? List.of() : admitted;
        } catch (DataIntegrityViolationException alreadyAsked) {
            log.info("The ranking of the pains competing with {} was already decided elsewhere.", painRef);
            return List.of();
        }
    }

    /** One cohort of competing pains: what they compete for, its area and the pains (ref and confirmed version). */
    record Cohort(String key, String areaCode, List<Map.Entry<String, Long>> pains) {

        /** sha256 of the cohort and its pains' versions, in order of reference: a new confirmed version is a new ask. */
        String hash() {
            var sorted = pains.stream().map(e -> e.getKey() + "@" + e.getValue()).sorted().toList();
            return com.isc.edrak.common.ContentHash.sha256Hex(key + "|" + String.join(",", sorted));
        }
    }

    /**
     * The confirmed pains competing with {@code painRef} — for each experience it is felt in (a live edge), the
     * confirmed pains felt in that experience; for a pain felt in none, the confirmed pains of its area — the weightiest
     * {@value #RANK_MOST}, under the ceiling, and an expert's only as the confirmed Article 11 allows. Each cohort of
     * two or more is asked once; past the allowance it is not recorded, and the next weighing asks again.
     */
    private List<UUID> decidePainRank(String painRef, RateWindow window) {
        var pain = painRepository.findByPublicId(painRef).orElse(null);
        if (pain == null || pain.isMerged() || pain.isArchived()) {
            return List.of();
        }
        var area = jdbc.queryForList("""
                select v.area_code from pain_version v where v.pain_id = ? and v.state = 'CONFIRMED'
                order by v.version desc limit 1""", String.class, pain.getId());
        if (area.isEmpty()) {
            return List.of();
        }
        var experiences = jdbc.queryForList("""
                select distinct e.public_id from pain_relationship pr join experience e on e.id = pr.experience_id
                where pr.pain_id = ? and pr.state in ('PROPOSED', 'CONFIRMED') order by e.public_id""",
                String.class, pain.getId());
        var cohorts = new ArrayList<Cohort>();
        if (experiences.isEmpty()) {
            cohorts.add(cohort("area:" + area.getFirst(), area.getFirst(), """
                    and v.area_code = ?""", area.getFirst()));
        } else {
            for (var experience : experiences) {
                cohorts.add(cohort("experience:" + experience, area.getFirst(), """
                        and exists (select 1 from pain_relationship pr join experience e on e.id = pr.experience_id
                                    where pr.pain_id = p.id and pr.state in ('PROPOSED', 'CONFIRMED')
                                      and e.public_id = ?)""", experience));
            }
        }
        var caller = automaticAgent();
        var now = clock.instant();
        var admitted = new ArrayList<UUID>();
        for (var c : cohorts) {
            if (c.pains().size() < 2) {
                continue;
            }
            var hash = c.hash();
            UUID retryOf = null;
            if (requests.automaticPainRankAsked(hash)) {
                retryOf = failedRank(hash, now);
                if (retryOf == null) {
                    continue;
                }
            }
            if (!window.tryTake()) {
                log.info("The ranking of {} waits for the pains' allowance ({} an hour).", c.key(), window.perHour());
                break;
            }
            var input = new LinkedHashMap<String, Object>();
            input.put("cohort", c.key());
            input.put("cohortHash", hash);
            input.put("pains", c.pains().stream().map(e -> {
                var one = new LinkedHashMap<String, Object>();
                one.put("painRef", e.getKey());
                one.put("painVersion", e.getValue());
                return (Map<String, Object>) one;
            }).toList());
            admitted.add(requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(),
                    EnrichmentKind.PAIN_RANK, EnrichmentTrigger.AUTOMATIC, null, null, c.areaCode(), input,
                    requesterOf(caller), retryOf, advisor.name(), advisor.channel(), AUTOMATIC_REQUESTED_BY, now,
                    EnrichmentStatus.PENDING, null)).getId());
        }
        requests.flush();
        return admitted;
    }

    /**
     * The ranking of this cohort to ask again, or null: its newest attempt FAILED — held back by Article 11, which the
     * cohort now passes (it is built under the article as it stands), or any other failure a day old. A cohort that
     * changed is another hash, asked as new. A cohort is asked again only when one of its pains is weighed.
     */
    private UUID failedRank(String hash, Instant now) {
        var latest = requests.latestAutomaticPainRank(hash);
        if (latest.isEmpty() || latest.getFirst().getStatus() != EnrichmentStatus.FAILED) {
            return null;
        }
        var last = latest.getFirst();
        return HELD_BACK.equals(last.getFailure()) || !last.getRequestedAt().isAfter(now.minus(PAIN_WEIGHT_DAY))
                ? last.getId() : null;
    }

    /** The confirmed pains of one cohort, weightiest first by the people met with them, at most {@value #RANK_MOST}. */
    private Cohort cohort(String key, String areaCode, String where, String parameter) {
        var rows = jdbc.queryForList("""
                select p.public_id, v.version, v.classification from pain p
                join pain_version v on v.pain_id = p.id and v.state = 'CONFIRMED'
                where p.merged_into is null and p.archived_at is null and v.origin <> 'EXTERNAL_AGENT'
                  and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id
                                   and x.state = 'CONFIRMED')
                """ + where + " order by p.public_id limit 200", parameter);
        var versions = new LinkedHashMap<String, Long>();
        for (var row : rows) {
            Classification classification;
            try {
                classification = Classification.valueOf(String.valueOf(row.get("classification")));
            } catch (IllegalArgumentException unknown) {
                continue;
            }
            if (properties.admits(classification)) {
                versions.put(String.valueOf(row.get("public_id")), ((Number) row.get("version")).longValue());
            }
        }
        if (disclosure != null && !versions.isEmpty()) {
            versions.keySet().retainAll(disclosure.mayGoConfirmed(List.copyOf(versions.keySet())));
        }
        var people = observations == null ? Map.<String, com.isc.edrak.pain.PainObservations.Count>of()
                : observations.observedBy(versions.keySet());
        var ordered = versions.entrySet().stream()
                .sorted(java.util.Comparator.<Map.Entry<String, Long>>comparingInt(e -> -people.getOrDefault(
                                e.getKey(), com.isc.edrak.pain.PainObservations.Count.NONE).persons())
                        .thenComparing(Map.Entry::getKey))
                .limit(RANK_MOST)
                .map(e -> Map.entry(e.getKey(), e.getValue()))
                .toList();
        return new Cohort(key, areaCode, ordered);
    }

    // ---- repaired experiences and adaptation (ADR-103 amendment 2, P3, H5) --------------------------------

    /** Why an ADAPTATION request was not sent: the case, its answer or its pain changed before it ran. */
    public static final String CASE_GONE = "the repaired case, the answer it came in or the pain it is about is no "
            + "longer on the record, before it was asked";
    /** At most this many asks of one subject, the first and its retries a day apart. */
    static final int REPAIR_ATTEMPTS = 3;

    @Override
    public List<UUID> admitRepairs(String painRef, long painVersion, RateWindow window) {
        if (!properties.auto() || !advisor.readiness().configured() || jdbc == null || painRef == null) {
            return List.of();
        }
        try {
            var admitted = tx.execute(status -> decideRepairs(painRef, painVersion, window));
            return admitted == null ? List.of() : admitted;
        } catch (DataIntegrityViolationException alreadyAsked) {
            log.info("How {} v{} was repaired elsewhere was already asked for elsewhere.", painRef, painVersion);
            return List.of();
        }
    }

    /**
     * Asked once per pain version (V172's unique index holds the line), while the pain is live and its latest weighing
     * judged it real and core; a failed ask again a day later, at most {@value #REPAIR_ATTEMPTS} in all. Nothing is
     * recorded when Article 11 does not let the statement go, it is above the ceiling, or the hour has no room: the
     * hourly catch-up ({@link RepairAsks}) asks again.
     */
    private List<UUID> decideRepairs(String painRef, long painVersion, RateWindow window) {
        var weighed = Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (
                    select 1 from pain p
                    join lateral (select s.weight from enrichment_suggestion s
                                  where s.object_kind = 'PAIN_WEIGHT' and s.object_ref = p.public_id
                                    and s.object_version = ?
                                  order by s.created_at desc limit 1) l on true
                    where p.public_id = ? and p.archived_at is null and p.merged_into is null
                      and (l.weight ->> 'real') = 'true' and (l.weight ->> 'core') = 'true')""",
                Boolean.class, painVersion, painRef));
        if (!weighed) {
            return List.of();
        }
        var version = painRepository.findByPublicId(painRef)
                .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), painVersion)).orElse(null);
        if (version == null) {
            return List.of();
        }
        var retry = retryOf("REPAIRED_EXPERIENCES", "r.input->>'painRef' = ? and r.input->>'painVersion' = ?", painRef,
                String.valueOf(painVersion));
        if (retry == null) {
            return List.of();
        }
        var pain = painSourceOf(version);
        if (disclosure != null && !disclosure.mayBeWeighed(painRef, pain.confirmed())) {
            log.info("{} is not asked how it was repaired elsewhere: the Article 11 in force does not let its statement "
                    + "go.", painRef);
            return List.of();
        }
        if (!properties.admits(pain.classification())) {
            log.info("{} v{} is {}; EdrakQi describes nothing above {} to an outside agent.", painRef, painVersion,
                    pain.classification(), properties.ceiling());
            return List.of();
        }
        if (!window.tryTake()) {
            log.info("How {} was repaired elsewhere waits for the repairs' allowance ({} an hour).", painRef,
                    window.perHour());
            return List.of();
        }
        var input = new LinkedHashMap<String, Object>();
        input.put("painRef", painRef);
        input.put("painVersion", painVersion);
        input.put("promptRevision", EnrichmentPrompt.PROMPT_REVISION);
        var id = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(),
                EnrichmentKind.REPAIRED_EXPERIENCES, EnrichmentTrigger.AUTOMATIC, null, null, pain.areaCode(), input,
                requesterOf(automaticAgent()), retry.orElse(null), advisor.name(), advisor.channel(),
                AUTOMATIC_REQUESTED_BY, clock.instant(), EnrichmentStatus.PENDING, null)).getId();
        requests.flush();
        log.info("Helix is asked how {} v{} was repaired elsewhere.", painRef, painVersion);
        return List.of(id);
    }

    @Override
    public List<UUID> admitAdaptation(String repairsRef, RateWindow window) {
        if (!properties.auto() || !advisor.readiness().configured() || jdbc == null || repairsRef == null) {
            return List.of();
        }
        try {
            var admitted = tx.execute(status -> decideAdaptation(repairsRef, window));
            return admitted == null ? List.of() : admitted;
        } catch (DataIntegrityViolationException alreadyAsked) {
            log.info("How the case of {} adapts here was already asked for elsewhere.", repairsRef);
            return List.of();
        }
    }

    /**
     * Asked once per REPAIRED_EXPERIENCES answer (V172), about its strongest case: the first that removed the pain
     * fully, else partly, else the first given. The same rules as {@link #decideRepairs} otherwise.
     */
    private List<UUID> decideAdaptation(String repairsRef, RateWindow window) {
        var answered = requests.findByPublicId(repairsRef)
                .filter(r -> r.getKind() == EnrichmentKind.REPAIRED_EXPERIENCES
                        && r.getStatus() == EnrichmentStatus.ANSWERED).orElse(null);
        if (answered == null) {
            return List.of();
        }
        var painRef = string(answered.getInput(), "painRef");
        var painVersion = Long.parseLong(string(answered.getInput(), "painVersion"));
        var cases = jdbc.queryForList("""
                select public_id from helix_suggestion where enrichment_ref = ? and kind = 'REPAIR'
                order by (detail->>'removed' = 'FULLY') desc nulls last, (detail->>'removed' = 'PARTLY') desc nulls last,
                         public_id
                limit 1""", String.class, repairsRef);
        if (cases.isEmpty()) {
            return List.of();
        }
        var version = painRepository.findByPublicId(painRef)
                .filter(p -> p.getArchivedAt() == null && p.getMergedInto() == null)
                .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), painVersion)).orElse(null);
        if (version == null) {
            return List.of();
        }
        var retry = retryOf("ADAPTATION", "r.input->>'repairsRef' = ?", repairsRef);
        if (retry == null) {
            return List.of();
        }
        var pain = painSourceOf(version);
        var repairCase = caseSourceOf(repairsRef, cases.getFirst(), pain);
        if (repairCase == null) {
            return List.of();
        }
        if (disclosure != null && !disclosure.mayBeWeighed(painRef, pain.confirmed())) {
            log.info("{}'s case is not adapted: the Article 11 in force does not let {}'s statement go.", repairsRef,
                    painRef);
            return List.of();
        }
        if (!properties.admits(pain.classification())) {
            return List.of();
        }
        if (!window.tryTake()) {
            log.info("How {}'s case adapts here waits for the repairs' allowance ({} an hour).", repairsRef,
                    window.perHour());
            return List.of();
        }
        var input = new LinkedHashMap<String, Object>();
        input.put("painRef", painRef);
        input.put("painVersion", painVersion);
        input.put("repairsRef", repairsRef);
        input.put("suggestionRef", cases.getFirst());
        input.put("promptRevision", EnrichmentPrompt.PROMPT_REVISION);
        var id = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(),
                EnrichmentKind.ADAPTATION, EnrichmentTrigger.AUTOMATIC, null, null, pain.areaCode(), input,
                requesterOf(automaticAgent()), retry.orElse(null), advisor.name(), advisor.channel(),
                AUTOMATIC_REQUESTED_BY, clock.instant(), EnrichmentStatus.PENDING, null)).getId();
        requests.flush();
        log.info("Helix is asked how {} ({}) adapts to {}.", cases.getFirst(), repairsRef, painRef);
        return List.of(id);
    }

    /**
     * Whether an automatic ask of {@code kind} about the subject {@code where} names may be made: empty for a first
     * ask, the failed ask a retry names, or null when not (one stands, failed less than a day ago, or asked
     * {@value #REPAIR_ATTEMPTS} times).
     */
    private Optional<UUID> retryOf(String kind, String where, Object... args) {
        var params = new ArrayList<Object>();
        params.add(kind);
        params.addAll(List.of(args));
        var attempts = jdbc.queryForList("select r.id, r.status, r.requested_at from enrichment_request r "
                + "where r.kind = ? and r.trigger = 'AUTOMATIC' and " + where + " order by r.requested_at desc",
                params.toArray());
        if (attempts.isEmpty()) {
            return Optional.empty();
        }
        var last = attempts.getFirst();
        var at = ((java.sql.Timestamp) last.get("requested_at")).toInstant();
        if (!EnrichmentStatus.FAILED.name().equals(last.get("status")) || attempts.size() >= REPAIR_ATTEMPTS
                || at.isAfter(clock.instant().minus(PAIN_WEIGHT_DAY))) {
            return null;
        }
        return Optional.of((UUID) last.get("id"));
    }

    /**
     * The case an ADAPTATION request is about, as it stands, and the people here: null when the case is not a REPAIR
     * of that answer about that pain. Sent of the people: the audiences the pain names that ISC confirmed, at or
     * below the ceiling — name, description and constraints.
     */
    CaseSource caseSourceOf(String repairsRef, String suggestionRef, PainSource pain) {
        if (jdbc == null || repairsRef == null || suggestionRef == null || pain == null) {
            return null;
        }
        var rows = jdbc.queryForList("""
                select text, detail::text as detail, seen_in::text as seen_in from helix_suggestion
                where public_id = ? and enrichment_ref = ? and kind = 'REPAIR'
                  and detail->>'aboutPain' = ?""", suggestionRef, repairsRef, pain.painRef());
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        var detail = json.readTree(String.valueOf(row.get("detail")));
        var seen = new ArrayList<String>();
        json.readTree(String.valueOf(row.get("seen_in"))).forEach(n -> seen.add(n.asString("")));
        var audiences = new ArrayList<EnrichmentPrompt.LocalAudience>();
        for (var a : jdbc.queryForList("""
                select pv.name, pv.description, pv.constraints, pv.classification from pain p
                join pain_version v on v.pain_id = p.id and v.version = ?
                cross join lateral unnest(v.persona_codes) as c(code)
                join persona ps on ps.code = c.code
                join persona_version pv on pv.persona_id = ps.id and pv.state = 'CONFIRMED'
                where p.public_id = ?
                order by ps.code""", pain.version(), pain.painRef())) {
            if (!properties.admits(Classification.valueOf(String.valueOf(a.get("classification"))))) {
                continue;
            }
            var constraints = new ArrayList<String>();
            if (a.get("constraints") instanceof java.sql.Array array) {
                try {
                    for (var c : (Object[]) array.getArray()) {
                        constraints.add(String.valueOf(c));
                    }
                } catch (java.sql.SQLException unread) {
                    log.debug("A persona's constraints were not read: {}", unread.getMessage());
                }
            }
            audiences.add(new EnrichmentPrompt.LocalAudience(String.valueOf(a.get("name")),
                    String.valueOf(a.get("description")), constraints));
        }
        var name = detail.path("name").isString() ? detail.path("name").asString() : String.valueOf(row.get("text"));
        return new CaseSource(repairsRef, suggestionRef, new EnrichmentPrompt.AdaptationSubject(name,
                textOf(detail, "broken"), textOf(detail, "repair"), textOf(detail, "pattern"),
                seen.isEmpty() ? null : String.join("; ", seen), pain.statement(), pain.areaCode(), audiences,
                pain.feltBy()));
    }

    private static String textOf(tools.jackson.databind.JsonNode node, String key) {
        return node.path(key).isString() ? node.path(key).asString() : null;
    }

    // ---- a pain link judged (PAIN_LINK, owner 3 December 2026) --------------------------------------------------

    /** Why a PAIN_LINK request was not sent: the link changed before it ran. */
    public static final String LINK_GONE = "the link was confirmed, rejected or unlinked, or an end of it given up, "
            + "before it was asked";

    /** Which links Helix may confirm (PAIN_LINK); null in a test that builds the worker by hand. */
    private com.isc.edrak.pain.PainLinkConfirmations painLinks;
    private boolean helixConfirmsLinks = true;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPainLinks(com.isc.edrak.pain.PainLinkConfirmations painLinks,
                      @org.springframework.beans.factory.annotation.Value(
                              "${edrak.pain.links.helix-confirms.confirm:true}") boolean helixConfirmsLinks) {
        this.painLinks = painLinks;
        this.helixConfirmsLinks = helixConfirmsLinks;
    }

    /**
     * Helix is asked whether a link's pain is felt in its experience when {@link
     * com.isc.edrak.pain.PainLinkConfirmations#helixMayConfirm} holds — once per link (V185's unique index), a failed
     * ask retried a day later, at most {@value #REPAIR_ATTEMPTS}, a busy refusal at once and not counted.
     *
     * @return the request recorded, to queue; empty when none was
     */
    public List<UUID> admitPainLink(String linkRef, RateWindow window) {
        if (!properties.auto() || !advisor.readiness().configured() || painLinks == null || jdbc == null) {
            return List.of();
        }
        try {
            var admitted = tx.execute(status -> decidePainLink(linkRef, window));
            return admitted == null ? List.of() : admitted;
        } catch (DataIntegrityViolationException alreadyAsked) {
            log.info("Helix's judgement of link {} was already asked for elsewhere.", linkRef);
            return List.of();
        }
    }

    private List<UUID> decidePainLink(String linkRef, RateWindow window) {
        var source = linkSourceOf(linkRef);
        if (source == null) {
            return List.of();
        }
        var retry = linkRetryOf(linkRef);
        if (retry == null) {
            return List.of();
        }
        if (!properties.admits(source.classification())) {
            log.info("Link {} is {}; EdrakQi describes nothing above {} to an outside agent.", linkRef,
                    source.classification(), properties.ceiling());
            return List.of();
        }
        if (!window.tryTake()) {
            log.info("Link {} waits for the links' allowance ({} an hour).", linkRef, window.perHour());
            return List.of();
        }
        var input = new LinkedHashMap<String, Object>();
        input.put("linkRef", linkRef);
        input.put("promptRevision", EnrichmentPrompt.LINK_PROMPT_REVISION);
        var id = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(),
                EnrichmentKind.PAIN_LINK, EnrichmentTrigger.AUTOMATIC, null, null, source.areaCode(), input,
                requesterOf(automaticAgent()), retry.orElse(null), advisor.name(), advisor.channel(),
                AUTOMATIC_REQUESTED_BY, clock.instant(), EnrichmentStatus.PENDING, null)).getId();
        requests.flush();
        log.info("Helix is asked whether the pain of link {} is felt in its experience.", linkRef);
        return List.of(id);
    }

    /** As {@link #domainRetryOf}, for a link. */
    private Optional<UUID> linkRetryOf(String linkRef) {
        var attempts = jdbc.queryForList("select r.id, r.status, r.failure, r.requested_at from enrichment_request r "
                + "where r.kind = 'PAIN_LINK' and r.trigger = 'AUTOMATIC' and r.input->>'linkRef' = ? "
                + "order by r.requested_at desc", linkRef);
        if (attempts.isEmpty()) {
            return Optional.empty();
        }
        var last = attempts.getFirst();
        if (!EnrichmentStatus.FAILED.name().equals(last.get("status"))) {
            return null;
        }
        if (busy(last) || noCredits(last)) {
            // Neither says anything about the link: asked again at the next pass (PainLinkAsks waits while Helix has
            // no credits), and not counted as a try.
            return Optional.of((UUID) last.get("id"));
        }
        var counted = attempts.stream().filter(a -> !busy(a) && !noCredits(a)).count();
        var at = ((java.sql.Timestamp) last.get("requested_at")).toInstant();
        if (counted >= REPAIR_ATTEMPTS || at.isAfter(clock.instant().minus(PAIN_WEIGHT_DAY))) {
            return null;
        }
        return Optional.of((UUID) last.get("id"));
    }

    /** The link a PAIN_LINK request is about; null when Helix may not confirm it (any more). */
    private LinkSource linkSourceOf(String linkRef) {
        if (painLinks == null || linkRef == null || !painLinks.helixMayConfirm(linkRef)) {
            return null;
        }
        var rows = jdbc.queryForList("select r.relation_type, r.affected_area_codes[1] as area, "
                + "pv.statement as pain, pv.area_code as pain_area, pv.classification as pain_class, "
                + "ev.name as experience, ev.intent as intent, ev.trigger_description as trigger_description, "
                + "ev.classification as experience_class "
                + "from pain_relationship r "
                + "join lateral (select * from pain_version v where v.pain_id = r.pain_id "
                + "    order by v.version desc limit 1) pv on true "
                + "join lateral (select * from experience_version x where x.experience_id = r.experience_id "
                + "    order by (x.state = 'CONFIRMED') desc, x.version desc limit 1) ev on true "
                + "where r.public_id = ?", linkRef);
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        var painClass = Classification.valueOf(String.valueOf(row.get("pain_class")));
        var experienceClass = Classification.valueOf(String.valueOf(row.get("experience_class")));
        var classification = painClass.ordinal() >= experienceClass.ordinal() ? painClass : experienceClass;
        // Who feels the pain is not sent: an expert's pain may carry it only under Article 11 v4 (13 November 2026).
        var subject = new EnrichmentPrompt.LinkSubject((String) row.get("pain"), (String) row.get("pain_area"),
                (String) row.get("experience"), (String) row.get("intent"),
                (String) row.get("trigger_description"), String.valueOf(row.get("relation_type")));
        var area = row.get("area") != null ? (String) row.get("area") : (String) row.get("pain_area");
        return new LinkSource(linkRef, area, subject, classification,
                EnrichmentPrompt.languageOf(subject.painStatement()));
    }

    // ---- a proposed domain judged (DOMAIN_DEFINITION, owner 28 November 2026) ------------------------------

    /** Why a DOMAIN_DEFINITION request was not sent: the domain changed before it ran. */
    public static final String DOMAIN_GONE = "the domain was confirmed, rejected or proposed again, before it was asked";

    /** The domain registry (DOMAIN_DEFINITION); null in a test that builds the worker by hand. */
    private com.isc.edrak.domain.DomainRegistryService domainRegistry;
    private com.isc.edrak.domain.KnowledgeDomainRepository domainRepository;
    private boolean helixConfirmsDomains = true;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDomains(com.isc.edrak.domain.DomainRegistryService domainRegistry,
                    com.isc.edrak.domain.KnowledgeDomainRepository domainRepository,
                    @org.springframework.beans.factory.annotation.Value(
                            "${edrak.domain.helix-confirms.confirm:true}") boolean helixConfirmsDomains) {
        this.domainRegistry = domainRegistry;
        this.domainRepository = domainRepository;
        this.helixConfirmsDomains = helixConfirmsDomains;
    }

    /**
     * Helix is asked whether {@code code} v{@code version} is a real area of business when it is the domain's newest
     * version, PROPOSED, of kind BUSINESS, and the domain has no confirmed version (what
     * {@link com.isc.edrak.domain.DomainRegistryService#confirmOnHelix} would confirm) — once per domain version (V184's
     * unique index), a failed ask retried a day later, at most {@value #REPAIR_ATTEMPTS} asks. Above the ceiling, or
     * when the hour has no room, nothing is recorded: the catch-up asks again.
     *
     * @return the request recorded, to queue; empty when none was
     */
    public List<UUID> admitDomainDefinition(String code, long version, RateWindow window) {
        if (!properties.auto() || !advisor.readiness().configured() || domainRegistry == null || jdbc == null) {
            return List.of();
        }
        try {
            var admitted = tx.execute(status -> decideDomainDefinition(code, version, window));
            return admitted == null ? List.of() : admitted;
        } catch (DataIntegrityViolationException alreadyAsked) {
            log.info("Helix's judgement of domain {} v{} was already asked for elsewhere.", code, version);
            return List.of();
        }
    }

    private List<UUID> decideDomainDefinition(String code, long version, RateWindow window) {
        var source = domainSourceOf(code, version);
        if (source == null) {
            return List.of();
        }
        var retry = domainRetryOf(source.domainRef(), version);
        if (retry == null) {
            return List.of();
        }
        if (!properties.admits(source.classification())) {
            log.info("Domain {} v{} is {}; EdrakQi describes nothing above {} to an outside agent.", code, version,
                    source.classification(), properties.ceiling());
            return List.of();
        }
        if (!window.tryTake()) {
            log.info("Domain {} v{} waits for the domains' allowance ({} an hour).", code, version, window.perHour());
            return List.of();
        }
        var input = new LinkedHashMap<String, Object>();
        input.put("domainRef", source.domainRef());
        input.put("domainVersion", version);
        input.put("promptRevision", EnrichmentPrompt.DOMAIN_PROMPT_REVISION);
        var id = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(),
                EnrichmentKind.DOMAIN_DEFINITION, EnrichmentTrigger.AUTOMATIC, null, null, source.code(), input,
                requesterOf(automaticAgent()), retry.orElse(null), advisor.name(), advisor.channel(),
                AUTOMATIC_REQUESTED_BY, clock.instant(), EnrichmentStatus.PENDING, null)).getId();
        requests.flush();
        log.info("Helix is asked whether domain {} v{} is a real area of business.", code, version);
        return List.of(id);
    }

    /**
     * Whether a domain version may be asked about (again): empty when never asked, the attempt it retries, or null when
     * not. As {@link #retryOf}: a failed ask waits a day, three at most. Except a refusal because Helix was busy
     * answering another ask ({@link HelixAdvisorClient#BUSY}): Helix never looked at the domain, so it is retried at the
     * next pass and not counted.
     */
    private Optional<UUID> domainRetryOf(String domainRef, long version) {
        var attempts = jdbc.queryForList("select r.id, r.status, r.failure, r.requested_at from enrichment_request r "
                + "where r.kind = 'DOMAIN_DEFINITION' and r.trigger = 'AUTOMATIC' and r.input->>'domainRef' = ? "
                + "and r.input->>'domainVersion' = ? order by r.requested_at desc", domainRef, String.valueOf(version));
        if (attempts.isEmpty()) {
            return Optional.empty();
        }
        var last = attempts.getFirst();
        if (!EnrichmentStatus.FAILED.name().equals(last.get("status"))) {
            return null;
        }
        if (busy(last)) {
            return Optional.of((UUID) last.get("id"));
        }
        var counted = attempts.stream().filter(a -> !busy(a)).count();
        var at = ((java.sql.Timestamp) last.get("requested_at")).toInstant();
        if (counted >= REPAIR_ATTEMPTS || at.isAfter(clock.instant().minus(PAIN_WEIGHT_DAY))) {
            return null;
        }
        return Optional.of((UUID) last.get("id"));
    }

    private static boolean noCredits(java.util.Map<String, Object> attempt) {
        return EnrichmentStatus.FAILED.name().equals(attempt.get("status"))
                && HelixAdvisorClient.NO_CREDITS.equals(attempt.get("failure"));
    }

    private static boolean busy(java.util.Map<String, Object> attempt) {
        return EnrichmentStatus.FAILED.name().equals(attempt.get("status"))
                && HelixAdvisorClient.BUSY.equals(attempt.get("failure"));
    }

    /** The domain version a DOMAIN_DEFINITION request is about, by code or {@code DOM-}; null when Helix may not confirm it. */
    private DomainSource domainSourceOf(String codeOrRef, long version) {
        if (domainRepository == null || codeOrRef == null) {
            return null;
        }
        var domain = (codeOrRef.startsWith("DOM-")
                ? domainRepository.findAll().stream().filter(d -> codeOrRef.equals(d.getPublicId())).findFirst()
                : domainRepository.findByCode(codeOrRef)).orElse(null);
        if (domain == null || !domainRegistry.helixMayConfirm(domain.getCode(), version)) {
            return null;
        }
        var v = domainRegistry.awaitingDecision().stream()
                .filter(x -> x.getDomain().getId().equals(domain.getId()) && x.getVersion() == version)
                .findFirst().orElse(null);
        if (v == null) {
            return null;
        }
        var subject = new EnrichmentPrompt.DomainSubject(domain.getCode(), v.getName(), v.getDescription(),
                List.copyOf(v.getAliases()));
        return new DomainSource(domain.getPublicId(), domain.getCode(), version, subject, v.getClassification(),
                EnrichmentPrompt.languageOf(v.getName() + " " + v.getDescription()));
    }

    // ---- a persona a held pain names (PERSONA_DEFINITION, owner 9 November 2026) --

    /** Why a PERSONA_DEFINITION request was not sent: what it was about changed before it ran. */
    public static final String PERSONA_GONE = "the persona was confirmed, or it or the pain that named it is no longer "
            + "on the record, before it was asked";
    /** At most this many asks of one persona version, the first and its retries, so a persona Helix never defines is not asked forever. */
    static final int PERSONA_ATTEMPTS = 3;

    /** The personas (PERSONA_DEFINITION); null in a test that builds the worker by hand. */
    private com.isc.edrak.persona.PersonaService personaService;
    private com.isc.edrak.persona.PersonaRepository personaRepository;
    private com.isc.edrak.persona.PersonaVersionRepository personaVersions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPersonas(com.isc.edrak.persona.PersonaService personaService,
                     com.isc.edrak.persona.PersonaRepository personaRepository,
                     com.isc.edrak.persona.PersonaVersionRepository personaVersions) {
        this.personaService = personaService;
        this.personaRepository = personaRepository;
        this.personaVersions = personaVersions;
    }

    @Override
    public List<UUID> admitPersonaDefinition(String personaCode, String painRef, long painVersion,
                                             RateWindow window) {
        if (!properties.auto() || !advisor.readiness().configured() || personaService == null) {
            return List.of();
        }
        try {
            var admitted = tx.execute(status -> decidePersonaDefinition(personaCode, painRef, painVersion, window));
            return admitted == null ? List.of() : admitted;
        } catch (DataIntegrityViolationException alreadyAsked) {
            log.info("Helix's definition of persona {} was already asked for elsewhere.", personaCode);
            return List.of();
        }
    }

    /**
     * Helix is asked for one definition of {@code personaCode} when the persona exists, has no CONFIRMED version, and
     * its newest version is not Helix's own suggestion awaiting a decision — once per persona code and newest version
     * (V169's unique index holds the line). A failed ask is asked again, as a retry naming it, a day later, at most
     * {@value #PERSONA_ATTEMPTS} asks in all. Above the ceiling it is recorded REFUSED; when Article 11 does not let
     * the pain's statement go, or the hour has no room, nothing is recorded: the hourly catch-up asks again.
     */
    private List<UUID> decidePersonaDefinition(String personaCode, String painRef, long painVersion,
                                               RateWindow window) {
        var persona = personaRepository.findByCode(personaCode == null ? "" : personaCode.strip()
                .toLowerCase(Locale.ROOT)).orElse(null);
        if (persona == null) {
            return List.of();
        }
        var versions = personaVersions.findByPersonaIdOrderByVersionDesc(persona.getId());
        if (versions.isEmpty() || versions.stream().anyMatch(v -> v.getState()
                == com.isc.edrak.governance.LifecycleState.CONFIRMED)) {
            return List.of();
        }
        var newest = versions.getFirst();
        if (newest.suggestedByOutsideAgent() && (newest.getState() == com.isc.edrak.governance.LifecycleState.PROPOSED
                || newest.getState() == com.isc.edrak.governance.LifecycleState.REJECTED)
                && !(newest.getState() == com.isc.edrak.governance.LifecycleState.PROPOSED
                     && askedUnderOlderQuestion(newest))) {
            // Helix's own suggestion awaits a decision, or was refused: not asked again until someone rewords it
            // (a refusal asked again would only bring the same answer back). A pending suggestion Helix gave to an
            // older revision of the question is asked again (10 November 2026), and withdrawn when the answer is filed.
            return List.of();
        }
        var source = personaSourceOf(persona.getCode(), newest.getVersion(), painRef, painVersion);
        if (source == null) {
            return List.of();
        }
        UUID retryOf = null;
        var attempts = requests.automaticPersonaDefinitions(persona.getCode(), String.valueOf(newest.getVersion()));
        if (!attempts.isEmpty()) {
            var last = attempts.getFirst();
            if (last.getStatus() != EnrichmentStatus.FAILED || attempts.size() >= PERSONA_ATTEMPTS
                    || last.getRequestedAt().isAfter(clock.instant().minus(PAIN_WEIGHT_DAY))) {
                return List.of();
            }
            retryOf = last.getId();
        }
        if (disclosure != null && !disclosure.mayBeWeighed(painRef, source.painConfirmed())) {
            log.info("Persona {} is not asked about on {}: the Article 11 in force does not let its statement go.",
                    persona.getCode(), painRef);
            return List.of();
        }
        var caller = automaticAgent();
        var now = clock.instant();
        var input = new LinkedHashMap<String, Object>();
        input.put("personaCode", persona.getCode());
        input.put("personaVersion", newest.getVersion());
        input.put("painRef", painRef);
        input.put("painVersion", painVersion);
        input.put("promptRevision", EnrichmentPrompt.PERSONA_PROMPT_REVISION);
        var area = source.subject().painArea();
        if (!properties.admits(source.classification()) || !properties.admits(source.painClassification())) {
            var why = ("persona %s v%d is %s and %s v%d is %s; EdrakQi describes nothing above %s to an outside agent "
                    + "(edrak.enrichment.ceiling).").formatted(persona.getCode(), newest.getVersion(),
                    source.classification(), painRef, painVersion, source.painClassification(), properties.ceiling());
            var row = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(),
                    EnrichmentKind.PERSONA_DEFINITION, EnrichmentTrigger.AUTOMATIC, null, null, area, input,
                    requesterOf(caller), retryOf, advisor.name(), advisor.channel(), AUTOMATIC_REQUESTED_BY, now,
                    EnrichmentStatus.REFUSED, why));
            audit.recordDenied(caller, EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                    row.getId(), row.getPublicId(), null, Map.of("reason", "above the enrichment ceiling",
                            "persona", persona.getCode(), "pain", painRef,
                            "kind", EnrichmentKind.PERSONA_DEFINITION.name(), "trigger", "AUTOMATIC",
                            "classification", String.valueOf(source.classification()),
                            "painClassification", String.valueOf(source.painClassification()),
                            "ceiling", properties.ceiling().name()));
            return List.of();
        }
        if (!window.tryTake()) {
            // Not recorded: the hourly catch-up (PersonaDefinitionAsks) asks again when the hour has room.
            log.info("Persona {} waits for the personas' allowance ({} an hour).", persona.getCode(),
                    window.perHour());
            return List.of();
        }
        var id = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(),
                EnrichmentKind.PERSONA_DEFINITION, EnrichmentTrigger.AUTOMATIC, null, null, area, input,
                requesterOf(caller), retryOf, advisor.name(), advisor.channel(), AUTOMATIC_REQUESTED_BY, now,
                EnrichmentStatus.PENDING, null)).getId();
        requests.flush();
        log.info("Helix is asked to define persona {} (v{}), named by {} v{}.", persona.getCode(), newest.getVersion(),
                painRef, painVersion);
        return List.of(id);
    }

    /** Whether Helix's suggestion answered an older revision of the question than {@link EnrichmentPrompt#PERSONA_PROMPT_REVISION}. */
    private boolean askedUnderOlderQuestion(com.isc.edrak.persona.PersonaVersion suggestion) {
        if (suggestion.getOriginRef() == null) {
            return false;
        }
        return requests.findByPublicId(suggestion.getOriginRef())
                .map(r -> {
                    var revision = string(r.getInput(), "promptRevision");
                    var asked = revision == null || revision.isBlank() ? 1 : Integer.parseInt(revision.strip());
                    return asked < EnrichmentPrompt.PERSONA_PROMPT_REVISION;
                })
                .orElse(false);
    }

    /**
     * The persona and pain a PERSONA_DEFINITION request is about, as they stand: null when the persona is unknown or
     * confirmed, or the pain version is not on the record. The definition sent and filed upon is the newest one not
     * suggested by an outside agent (no Helix-on-Helix), or the newest when every one is; its areas, or the pain's
     * area when it names none.
     */
    private PersonaSource personaSourceOf(String code, long askedVersion, String painRef, long painVersion) {
        if (personaRepository == null || code == null || painRef == null) {
            return null;
        }
        var persona = personaRepository.findByCode(code).orElse(null);
        if (persona == null) {
            return null;
        }
        var versions = personaVersions.findByPersonaIdOrderByVersionDesc(persona.getId());
        if (versions.isEmpty() || versions.stream().anyMatch(v -> v.getState()
                == com.isc.edrak.governance.LifecycleState.CONFIRMED)) {
            return null;
        }
        var base = versions.stream().filter(v -> !v.suggestedByOutsideAgent()).findFirst().orElse(versions.getFirst());
        var pain = painRepository.findByPublicId(painRef)
                .flatMap(p -> painVersions.findByPainIdAndVersion(p.getId(), painVersion)).orElse(null);
        if (pain == null) {
            return null;
        }
        var domains = base.getDomainCodes() == null || base.getDomainCodes().isEmpty()
                ? (pain.getAreaCode() == null ? List.<String>of() : List.of(pain.getAreaCode()))
                : List.copyOf(base.getDomainCodes());
        var subject = new EnrichmentPrompt.PersonaSubject(persona.getCode(), base.getName(),
                base.getActorType() == null ? null : base.getActorType().name(), base.getDescription(),
                List.copyOf(base.getGoals()), List.copyOf(base.getConstraints()),
                List.copyOf(base.getPreferredLanguages()), domains, pain.getStatement(), pain.getAreaCode());
        var language = EnrichmentPrompt.languageOf(base.getName() + " " + base.getDescription());
        return new PersonaSource(persona.getPublicId(), persona.getCode(), askedVersion, subject,
                base.getClassification(), pain.getClassification(), base.getOwnerFunction(), base.getEffectiveFrom(),
                painRef, painVersion,
                pain.getState() == com.isc.edrak.governance.LifecycleState.CONFIRMED, language);
    }

    // ---- after a restart ---------------------------------------------------------

    /**
     * What a start finds: the requests to queue, and the automatic requests of the last hour — those the hourly
     * allowance counts, those of them conversations caused, and the pains weighed under their own.
     */
    public record Recovery(List<UUID> toQueue, List<Instant> automaticLastHour, List<Instant> backgroundLastHour,
                           List<Instant> painWeightLastHour) {

        public Recovery(List<UUID> toQueue, List<Instant> automaticLastHour) {
            this(toQueue, automaticLastHour, List.of(), List.of());
        }
    }

    /**
     * PENDING requests are queued again. RUNNING ones were interrupted: they
     * become FAILED, "interrupted by a restart", and an automatic one is asked
     * again once, as a new request naming it.
     */
    public Recovery recover() {
        return tx.execute(status -> {
            var now = clock.instant();
            var toQueue = new ArrayList<UUID>();
            for (var row : requests.findByStatusInOrderByRequestedAtAsc(
                    List.of(EnrichmentStatus.PENDING, EnrichmentStatus.RUNNING))) {
                if (row.getStatus() == EnrichmentStatus.PENDING) {
                    toQueue.add(row.getId());
                    continue;
                }
                row.failed(INTERRUPTED, row.getExternalThreadId(), null, now);
                requests.save(row);
                var caller = callerOf(row.getRequester(), row.getRequestedBy());
                audit.recordFailed(caller, EnrichmentService.ACTION_REQUESTED, EnrichmentService.OBJECT_ENRICHMENT,
                        row.getId(), row.getPublicId(), null, Map.of("kind", row.getKind().name(),
                                "trigger", row.getTrigger().name(), "failure", INTERRUPTED));
                if (row.getTrigger() == EnrichmentTrigger.AUTOMATIC && row.getRetryOf() == null
                        && !requests.existsByRetryOf(row.getId())) {
                    // A pain's weighing is about an area and a pain in input; an experience's has neither.
                    var again = requests.save(new EnrichmentRequest(publicIds.nextEnrichmentPublicId(), row.getKind(),
                            EnrichmentTrigger.AUTOMATIC, row.getExperienceId(), row.getExperienceVersion(),
                            row.getAreaCode(), row.getInput(), row.getRequester(), row.getId(), row.getEndpointName(),
                            row.getTool(),
                            row.getRequestedBy(), now, EnrichmentStatus.PENDING, null));
                    toQueue.add(again.getId());
                }
            }
            var since = now.minus(java.time.Duration.ofHours(1));
            var lastHour = requests.automaticSince(EnrichmentTrigger.AUTOMATIC, since, LIMIT_REACHED);
            var background = focus == null ? List.<Instant>of() : focus.backgroundSince(since, LIMIT_REACHED);
            var weighed = requests.painWeightsSince(since, LIMIT_REACHED);
            return new Recovery(List.copyOf(toQueue), List.copyOf(lastHour), List.copyOf(background),
                    List.copyOf(weighed));
        });
    }

    // ---- small rules -------------------------------------------------------------

    /**
     * {@code ext-<slug of the name>}, with {@code -2}, {@code -3}… when the
     * code is taken, here or earlier in the same answer. A name with no Latin
     * letters (an Arabic one) has no slug, so the fallback stands in: the
     * source's code and {@code -similar}, or the area's and {@code -draft}.
     */
    String codeFor(String name, String fallback, Set<String> used) {
        var slug = slug(name);
        if (slug.isEmpty()) {
            slug = slug(fallback);
        }
        var base = "ext-" + slug;
        var code = base;
        for (var n = 2; used.contains(code) || experienceRepository.findByCode(code).isPresent(); n++) {
            code = base + "-" + n;
        }
        used.add(code);
        return code;
    }

    static String slug(String words) {
        if (words == null) {
            return "";
        }
        var folded = java.text.Normalizer.normalize(words, java.text.Normalizer.Form.NFKD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        var slug = folded.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (slug.length() > SLUG_CHARS) {
            slug = slug.substring(0, SLUG_CHARS).replaceAll("-+$", "");
        }
        return slug;
    }

    /** The answer the record keeps: 64 KB of UTF-8, never splitting a character. */
    static String capped(String text) {
        if (text == null) {
            return null;
        }
        return text.getBytes(StandardCharsets.UTF_8).length <= ANSWER_BYTES
                ? text : HelixAdvisorClient.fitting(text, ANSWER_BYTES);
    }
}
