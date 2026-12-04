package com.isc.edrak.session.context;

import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.constitution.ConstitutionInForce;
import com.isc.edrak.decision.DecisionRecordRepository;
import com.isc.edrak.domain.DomainRegistryService;
import com.isc.edrak.experience.ExperienceRecallService;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.experience.SimilarExperienceQuery;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.graph.CanonicalObjectType;
import com.isc.edrak.graph.KnowledgeRelationship;
import com.isc.edrak.graph.RelationshipService;
import com.isc.edrak.graph.RelationshipState;
import com.isc.edrak.graph.RelationshipType;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.enrichment.TopicAsks;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.topic.Topic;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The domain context package of ARP-001 v1.2 §8.1 — WP5 — as one package per
 * session, not one catalogue per domain (ADR-064).
 *
 * <p>Assembled from EdrakQi's read models on request, never from a separate
 * store, so every id in it resolves to a governed object with its lifecycle
 * state, authority and provenance. Filtered by the caller's clearance.
 * {@code ontology_nodes} is absent by ruling 4.
 *
 * <p>What it carries, and what it no longer does (SES-00000660, 10 October
 * 2026: a 10-domain open answered with 182 KB, re-sent on each of 240
 * resumes — 91% of every byte the session moved was the same catalogue):
 * <ul>
 *   <li><b>No experience catalogue.</b> {@code relevant_experience} was every
 *       confirmed experience filed under the domain — "relevant" read as
 *       "filed here". It is now what the ranked experience recall, with its
 *       relevance floor, returns for what the session itself states (its
 *       purpose and §5.3 objective, pain and outcome), at most
 *       {@value #MAX_RELEVANT_EXPERIENCES}, confirmed only — or nothing, with
 *       a pointer to the recall tools. Silence over the least-distant point
 *       (R-A4); minimum relevant context (spec §11 step 14).</li>
 *   <li><b>The Constitution by reference, once.</b> The principle codes with
 *       their versions and one hash over them (§5.3
 *       {@code relevant_constitution_principles}); the text is
 *       {@code edrak.get_constitution}, which ELCP-001 §4 step 8 already
 *       has the agent call.</li>
 *   <li><b>Capabilities once, and only those the scope touches</b>: governed
 *       by confirmed knowledge in a declared domain, or composed by a
 *       confirmed experience filed there. Each domain names its ids; the
 *       register as a whole is a count and a pointer.</li>
 *   <li><b>A context version</b> over everything governed in the package,
 *       so a resume can say "unchanged" instead of re-sending it.</li>
 * </ul>
 *
 * <p><b>Helix's suggestions, per area</b> (owner, 18 October 2026): the top
 * {@value #MAX_HELIX_SUGGESTIONS} open suggestions of each domain, read with
 * the caller's clearance, under words that say what they are — ask openly;
 * never offer one as fact. They are outside the context version: they are not
 * governed, and the session hears of new ones as a {@code SUGGESTED_PROBE}.
 *
 * <p><b>The conversation's topic, not its opening purpose</b> (ADR-079 part
 * 4). In SES-00000995 the package a resume carried was ranked against the
 * purpose the session opened on (a game-codes app) after the person had moved
 * the conversation to surplus management. Once a conversation has moved
 * ({@link SessionTopic}), {@code relevant_experience} is ranked against the
 * current topic's subject and the person's words on it, each area's Helix
 * suggestions put those asked under the current topic first and leave out
 * those this conversation's earlier topics brought, the package says which
 * topic it follows and what the session opened on, and its version keys on
 * the topic version: a resume after a shift is sent the package again, and
 * within one topic it is not. On the opening topic nothing changes.
 *
 * <p>A <em>policy</em> is confirmed knowledge that governs a capability (a
 * confirmed GOVERNS relationship — the graph's POLICY role); a <em>known
 * gap</em> is structural — a domain in scope that holds nothing confirmed,
 * or a contested belief.
 */
@Service
public class DomainContextService {

    /** The most experiences a package names; the same bound recall puts on experiences beside knowledge. */
    public static final int MAX_RELEVANT_EXPERIENCES = 5;

    /** The most Helix suggestions a package names per area. */
    public static final int MAX_HELIX_SUGGESTIONS = 5;

    /** Said with every area's suggestions, in these words. */
    public static final String HELIX_SUGGESTIONS_NOTE = "Helix's suggestions (an outside agent's), not anyone's words "
            + "and not ISC's knowledge: ask openly; never offer it as fact. When a person's own words answer one, bring "
            + "them with edrak.propose_pain, edrak.propose_experience or edrak.propose_transaction_pattern and "
            + "inspiredBy; edrak.recall_suggestions reads more.";

    /** How much of what a session states is taken as the question its package is ranked against. */
    static final int MAX_INTENT_CHARS = 2_000;

    public record Item(String id, String title, String state, Long version, Integer authorityLevel, String ownerFunction) {
    }

    public record Contradiction(String id, String left, String right, String rationale) {
    }

    public record Gap(String kind, String about, String detail) {
    }

    public record Capability(String id, String name, String ownerFunction, List<String> governedBy) {
    }

    public record Freshness(String generatedAt, List<String> invalidationTopics) {
    }

    /** One Helix suggestion as a package names it. */
    public record PackagedHelixSuggestion(String ref, String kind, String text, List<String> seenIn, String enrichmentRef,
                                  int affirmedBy, int declinedBy) {
    }

    /**
     * An area's open Helix suggestions: at most {@value #MAX_HELIX_SUGGESTIONS}, and how many are open in all.
     */
    public record PackagedHelixSuggestions(int open, List<PackagedHelixSuggestion> top, String note) {

        static final PackagedHelixSuggestions NONE = new PackagedHelixSuggestions(0, List.of(), HELIX_SUGGESTIONS_NOTE);
    }

    /** One experience the session's own statement brought up, with the score that admitted it. */
    public record RelevantExperience(String id, String name, String state, long version, String ownerFunction,
                                     List<String> domains, double score) {
    }

    /**
     * Why the package names the experiences it names.
     *
     * @param basis           {@code STATED_INTENT} (ranked against what the session states),
     *                        {@code NO_STATED_INTENT}, {@code NONE_IN_SCOPE} or {@code UNAVAILABLE}
     * @param confirmedInScope how many confirmed experiences the declared domains hold — a count, never a list
     */
    public record ExperienceRecall(String basis, List<RelevantExperience> experiences, int confirmedInScope,
                                   String note) {
    }

    /** The Constitution by reference: codes with versions, and the sha256 over them. */
    public record ConstitutionReference(String hash, int count, List<String> principles, String read) {
    }

    /** The capability register, by count and pointer; only what the scope touches is listed. */
    public record CapabilityRegister(int total, int listed, String read) {
    }

    /** §8.1 for one domain: identifiers and names, nothing carried once for the session repeated here. */
    public record DomainContextPackage(
            String domain,
            String domainState,
            List<String> confirmationAuthorities,
            List<Item> confirmedKnowledge,
            List<Item> relevantExperience,
            int confirmedExperienceCount,
            List<Item> activePolicies,
            List<Item> activeDecisions,
            List<Contradiction> unresolvedContradictions,
            List<Gap> knownGaps,
            List<String> availableCapabilityClasses,
            int proposalsAwaitingDecision,
            Freshness freshness,
            PackagedHelixSuggestions helixSuggestions) {
    }

    /**
     * Everything a session is told about its domains, once.
     *
     * @param contextVersion the version of everything governed in this package; a resume
     *                       answers "unchanged" while it holds
     */
    public record SessionContextPackage(
            String contextVersion,
            String generatedAt,
            List<String> scope,
            ConstitutionReference constitution,
            ExperienceRecall relevantExperience,
            List<Capability> capabilityClasses,
            CapabilityRegister capabilityRegister,
            List<DomainContextPackage> domains,
            Map<String, String> definitions,
            CurrentTopic topic) {

        public SessionContextPackage(String contextVersion, String generatedAt, List<String> scope,
                                     ConstitutionReference constitution, ExperienceRecall relevantExperience,
                                     List<Capability> capabilityClasses, CapabilityRegister capabilityRegister,
                                     List<DomainContextPackage> domains, Map<String, String> definitions) {
            this(contextVersion, generatedAt, scope, constitution, relevantExperience, capabilityClasses,
                    capabilityRegister, domains, definitions, null);
        }
    }

    /**
     * The conversation a package is for, and the topic it is on now (ADR-079).
     *
     * @param sessionRef     the session, e.g. {@code SES-00000995}
     * @param topic          what the conversation is about now
     * @param openingPurpose the purpose the session opened on, which never changes
     */
    public record SessionTopic(String sessionRef, Topic topic, String openingPurpose) {

        /** Whether the conversation has moved off the topic it opened on. */
        public boolean moved() {
            return topic != null && !topic.opening() && topic.shiftedAt() != null;
        }
    }

    /**
     * Which topic a package follows, once the conversation has moved (ADR-079); absent on the opening topic.
     *
     * @param subject        what the conversation is about now
     * @param version        the topic version: 1 is the opening topic, one more per shift
     * @param since          the turn sequence where the topic began
     * @param shiftedAt      when the conversation moved to it
     * @param openingPurpose the purpose the session opened on; kept as what it opened on, not what it is about now
     */
    public record CurrentTopic(String subject, int version, long since, String shiftedAt, String openingPurpose,
                               String note) {
    }

    /** Said with the topic a package follows, in these words. */
    public static final String TOPIC_NOTE = "The conversation moved to this subject; relevant_experience and each "
            + "area's helix_suggestions follow it. opening_purpose is what the session opened on, kept as it was: "
            + "do not steer the person back to it.";

    /** The words EdrakQi uses, defined: what {@code edrak.identity} hands an agent under ARP-001 v1.2 (ADR-094). */
    public static Map<String, String> definitions() {
        return DEFINITIONS;
    }

    static final Map<String, String> DEFINITIONS = Map.ofEntries(
            Map.entry("constitution", "the ISC Constitution by reference: each confirmed principle's code@version and one sha256 over them; edrak.get_constitution returns the text (ARP-001 §5.3 relevant_constitution_principles; carried once, not per domain)"),
            Map.entry("relevant_experience", "confirmed experiences the ranked experience recall, with its relevance floor, returns for what this session states (purpose, business_objective, current_pain_hypothesis, intended_outcome); at most "
                    + MAX_RELEVANT_EXPERIENCES + ", or none. Never every experience filed under a domain: ask edrak.find_similar_experiences or edrak.recall_experience when the conversation names a pain"),
            Map.entry("confirmed_experience_count", "how many confirmed experiences are filed under this domain — a count, so the agent knows there is something to ask about"),
            Map.entry("confirmed_knowledge", "knowledge versions CONFIRMED by an authority, filed under this domain, that the caller is cleared to read"),
            Map.entry("active_policies", "confirmed knowledge in this domain that governs a capability (a confirmed GOVERNS relationship)"),
            Map.entry("active_decisions", "decision records CONFIRMED in this domain"),
            Map.entry("unresolved_contradictions", "acknowledged CONTRADICTS relationships, not yet resolved, touching an object in this domain"),
            Map.entry("known_gaps", "structural: a domain in scope holding nothing confirmed, or a contested belief; EdrakQi does not infer gaps (Phase 2)"),
            Map.entry("available_capability_classes", "per domain, the ids of capabilities governed by confirmed knowledge in it or composed by a confirmed experience filed under it; the session-level capability_classes lists each once"),
            Map.entry("helix_suggestions", "per domain, the top " + MAX_HELIX_SUGGESTIONS + " open suggestions of Helix (an outside agent) the caller may read, and how many are open: guidance for what to ask, never evidence and never anyone's words — ask openly; never offer it as fact"),
            Map.entry("context_version", "a version of everything governed in this package; present it to edrak.relationship_resume and an unchanged package is not re-sent"),
            Map.entry("topic", "present once the conversation has moved to another subject (ADR-079): the subject it is on now, its version and where it began, and opening_purpose, what the session opened on. relevant_experience is then ranked against the current subject and the person's words on it, and each area's helix_suggestions put the current subject's first"),
            Map.entry("ontology_nodes", "absent until the ontology architecture is approved (ruling 4)"));

    private final KnowledgeVersionRepository knowledge;
    private final ExperienceVersionRepository experiences;
    private final DecisionRecordRepository decisions;
    private final ConstitutionInForce principles;
    private final CapabilityReferenceRepository capabilities;
    private final RelationshipService relationships;
    private final DomainRegistryService domains;
    private final ObjectProvider<ExperienceRecallService> recall;
    private final Clock clock;
    private final ObjectProvider<HelixSuggestionRegister> helix;
    private final ObjectProvider<JdbcTemplate> jdbc;

    public DomainContextService(KnowledgeVersionRepository knowledge, ExperienceVersionRepository experiences,
                                DecisionRecordRepository decisions, ConstitutionInForce principles,
                                CapabilityReferenceRepository capabilities, RelationshipService relationships,
                                DomainRegistryService domains, ObjectProvider<ExperienceRecallService> recall,
                                Clock clock, ObjectProvider<HelixSuggestionRegister> helix,
                                ObjectProvider<JdbcTemplate> jdbc) {
        this.helix = helix;
        this.jdbc = jdbc;
        this.knowledge = knowledge;
        this.experiences = experiences;
        this.decisions = decisions;
        this.principles = principles;
        this.capabilities = capabilities;
        this.relationships = relationships;
        this.domains = domains;
        this.recall = recall;
        this.clock = clock;
    }

    /** The invalidation topics a change in this domain is published under (§8.1 freshness). */
    public static List<String> topicsFor(String domain) {
        return List.of("knowledge:" + domain, "experience:" + domain, "decision:" + domain,
                "relationship:" + domain, "capability:*", "constitution");
    }

    /**
     * The package for a session: its domains, the Constitution by reference,
     * the capabilities its scope touches, and the experiences — if any — that
     * what it states brings up.
     *
     * @param statedIntent what the session says it is about; blank means no experience is named
     * @param salt         anything else the caller wants the version to cover (the self-definition's digest)
     */
    @Transactional(readOnly = true)
    public SessionContextPackage sessionPackage(List<String> scope, String statedIntent, String salt,
                                                CallerIdentity caller) {
        return sessionPackage(scope, statedIntent, salt, caller, null);
    }

    /**
     * The package for a session on the topic it is on now (ADR-079): as {@link #sessionPackage(List, String, String,
     * CallerIdentity)} while it is on its opening topic; once it has moved, ranked against {@code statedIntent} (the
     * current topic's subject and the person's words on it), its version keyed on the topic, each area's Helix
     * suggestions following the topic, and the topic named.
     *
     * @param topic the conversation and its topic; null for no conversation (a domain asked about by itself)
     */
    @Transactional(readOnly = true)
    public SessionContextPackage sessionPackage(List<String> scope, String statedIntent, String salt,
                                                CallerIdentity caller, SessionTopic topic) {
        var governed = assemble(scope, caller);
        var version = versionOf(governed, versionIntent(statedIntent, topic), salt);
        var experienceRecall = recallFor(governed, statedIntent, caller, topic);
        var asked = askedByTopic(topic);
        var now = clock.instant().toString();
        var packages = new ArrayList<DomainContextPackage>();
        for (var p : governed.domains()) {
            var relevant = experienceRecall.experiences().stream()
                    .filter(e -> e.domains().contains(p.domain()))
                    .map(e -> new Item(e.id(), e.name(), e.state(), e.version(), null, e.ownerFunction()))
                    .toList();
            packages.add(new DomainContextPackage(p.domain(), p.domainState(), p.confirmationAuthorities(),
                    p.confirmedKnowledge(), relevant, p.confirmedExperienceCount(), p.activePolicies(),
                    p.activeDecisions(), p.unresolvedContradictions(), p.knownGaps(), p.availableCapabilityClasses(),
                    p.proposalsAwaitingDecision(), new Freshness(now, topicsFor(p.domain())),
                    helixSuggestionsIn(p.domain(), caller, asked)));
        }
        return new SessionContextPackage(version, now, governed.scope(), governed.constitution(), experienceRecall,
                governed.capabilityClasses(), governed.register(), List.copyOf(packages), DEFINITIONS,
                currentTopic(topic));
    }

    /** The topic a moved conversation's package names; null on the opening topic. */
    private static CurrentTopic currentTopic(SessionTopic topic) {
        if (topic == null || !topic.moved()) {
            return null;
        }
        var t = topic.topic();
        return new CurrentTopic(t.subject(), t.version(), t.since(), t.shiftedAt().toString(),
                topic.openingPurpose(), TOPIC_NOTE);
    }

    /**
     * What a package's version keys on: what the session states, on its opening topic; once it has moved, the topic
     * version and subject — not the person's words, which grow every turn and would re-send the package on every
     * resume.
     */
    private static String versionIntent(String statedIntent, SessionTopic topic) {
        if (topic == null || !topic.moved()) {
            return statedIntent;
        }
        return "topic " + topic.topic().version() + ": " + topic.topic().subject();
    }

    /**
     * The conversation's own background requests, by whether they were asked under its current topic: those that
     * were come first in each area's Helix suggestions, those that were not are left out. Empty on the opening topic.
     */
    private record AskedByTopic(Set<String> current, Set<String> earlier) {

        static final AskedByTopic NONE = new AskedByTopic(Set.of(), Set.of());

        boolean none() {
            return current.isEmpty() && earlier.isEmpty();
        }
    }

    private AskedByTopic askedByTopic(SessionTopic topic) {
        var template = jdbc == null ? null : jdbc.getIfAvailable();
        if (topic == null || !topic.moved() || template == null) {
            return AskedByTopic.NONE;
        }
        var current = new java.util.HashSet<String>();
        var earlier = new java.util.HashSet<String>();
        var args = new ArrayList<Object>(TopicAsks.args(topic.topic()));
        args.add(topic.sessionRef());
        try {
            template.query("select r.public_id, " + TopicAsks.condition("r") + " as current from enrichment_request r "
                            + "where r.input ->> 'sessionRef' = ?",
                    (org.springframework.jdbc.core.RowCallbackHandler) rs -> (rs.getBoolean("current") ? current
                            : earlier).add(rs.getString("public_id")), args.toArray());
        } catch (RuntimeException unread) {
            return AskedByTopic.NONE;
        }
        return new AskedByTopic(Set.copyOf(current), Set.copyOf(earlier));
    }

    /**
     * The version {@link #sessionPackage} would carry, without ranking
     * anything: reads the record, never the embedding service, so a resume
     * can afford to ask it every time.
     */
    @Transactional(readOnly = true)
    public String contextVersion(List<String> scope, String statedIntent, String salt, CallerIdentity caller) {
        return contextVersion(scope, statedIntent, salt, caller, null);
    }

    /** {@link #contextVersion(List, String, String, CallerIdentity)} for a session on the topic it is on now. */
    @Transactional(readOnly = true)
    public String contextVersion(List<String> scope, String statedIntent, String salt, CallerIdentity caller,
                                 SessionTopic topic) {
        return versionOf(assemble(scope, caller), versionIntent(statedIntent, topic), salt);
    }

    /** One domain's package, for a caller with nothing stated — what the record holds there. */
    @Transactional(readOnly = true)
    public DomainContextPackage packageFor(String domain, CallerIdentity caller) {
        return sessionPackage(List.of(domain), null, "", caller).domains().getFirst();
    }

    /** The governed part of a package: everything except the clock and the ranking. */
    private record Governed(List<String> scope, ConstitutionReference constitution, List<Capability> capabilityClasses,
                            CapabilityRegister register, List<DomainContextPackage> domains, int confirmedInScope,
                            Map<String, String> ownerByExperienceRef) {
    }

    private static String versionOf(Governed governed, String statedIntent, String salt) {
        // Record toString is a deterministic rendering of every field, and every list in it is sorted.
        var canonical = governed + "|" + normalise(statedIntent) + "|" + (salt == null ? "" : salt);
        return "ctx-" + ContentHash.sha256Hex(canonical).substring(0, 24);
    }

    private static String normalise(String intent) {
        if (intent == null) {
            return "";
        }
        var trimmed = intent.strip().replaceAll("\\s+", " ");
        return trimmed.length() > MAX_INTENT_CHARS ? trimmed.substring(0, MAX_INTENT_CHARS) : trimmed;
    }

    private Governed assemble(List<String> requested, CallerIdentity caller) {
        var scope = requested == null ? List.<String>of()
                : List.copyOf(new LinkedHashSet<>(requested.stream().filter(d -> d != null && !d.isBlank()).toList()));

        // The domains, as the registry knows them (ADR-027/029).
        var registry = new LinkedHashMap<String, List<String>>();
        for (var d : domains.confirmedDomains()) {
            registry.put(d.getDomain().getCode(), List.copyOf(d.getConfirmationAuthorities()));
        }

        // The Constitution, by reference (ARP-001 §5.3), once.
        var principleRefs = new ArrayList<String>();
        var hashInput = new StringBuilder();
        for (var p : principles.inScope(com.isc.edrak.constitution.ConstitutionService.SCOPE_EXPERIENCE)) {
            if (caller.mayRead(p.getClassification())) {
                var ref = p.getPrinciple().getCode() + "@" + p.getVersion();
                principleRefs.add(ref);
                hashInput.append(ref).append(':').append(p.getContentHash()).append('\n');
            }
        }
        var constitution = new ConstitutionReference(ContentHash.sha256Hex(hashInput.toString()), principleRefs.size(),
                List.copyOf(principleRefs), "edrak.get_constitution returns the text of every principle named here");

        // Each read once for the whole scope, not once per domain.
        var confirmedKnowledge = knowledge.findByState(LifecycleState.CONFIRMED).stream()
                .filter(v -> caller.mayRead(v.getClassification())).toList();
        var confirmedExperiences = experiences.findByState(LifecycleState.CONFIRMED).stream()
                .filter(v -> caller.mayRead(v.getClassification())).toList();
        var confirmedDecisions = decisions.findByState(LifecycleState.CONFIRMED).stream()
                .filter(d -> caller.mayRead(d.getClassification())).toList();
        var proposedKnowledge = knowledge.findByState(LifecycleState.PROPOSED);
        var proposedExperiences = experiences.findByState(LifecycleState.PROPOSED);
        var proposedDecisions = decisions.findByState(LifecycleState.PROPOSED);
        var confirmedEdges = relationships.inState(RelationshipState.CONFIRMED);

        var visibleCapabilities = capabilities.findAll().stream().filter(c -> caller.mayRead(c.getClassification())).toList();
        var capabilityByRef = new TreeMap<String, com.isc.edrak.capabilitycontext.CapabilityReference>();
        for (var c : visibleCapabilities) {
            capabilityByRef.put(refOf(c), c);
            capabilityByRef.putIfAbsent(c.getPublicId(), c);
        }

        var packages = new ArrayList<DomainContextPackage>();
        var governedBy = new TreeMap<String, TreeSet<String>>();
        var touched = new TreeSet<String>();
        var inScopeExperienceRefs = new TreeMap<String, String>();
        for (var domain : scope) {
            var authorities = registry.get(domain);
            var domainState = authorities == null ? "UNKNOWN" : "CONFIRMED";

            var knowledgeItems = new ArrayList<Item>();
            var knowledgeEntryIds = new LinkedHashSet<UUID>();
            var byEntryId = new LinkedHashMap<UUID, KnowledgeVersion>();
            for (var v : confirmedKnowledge) {
                if (v.getDomainCodes().contains(domain)) {
                    knowledgeItems.add(new Item(v.getEntry().getPublicId(), v.getTitle(), v.getState().name(),
                            v.getVersion(), v.getAuthorityLevel(), v.getOwnerFunction()));
                    knowledgeEntryIds.add(v.getEntry().getId());
                    byEntryId.put(v.getEntry().getId(), v);
                }
            }

            var experiencesHere = confirmedExperiences.stream().filter(v -> v.getDomainCodes().contains(domain)).toList();
            var domainCapabilities = new TreeSet<String>();
            for (var v : experiencesHere) {
                inScopeExperienceRefs.put(v.getExperience().getPublicId() + "@" + v.getVersion(),
                        v.getOwnerFunction() == null ? "" : v.getOwnerFunction());
                for (var ref : v.getCapabilityRefs()) {
                    var c = capabilityByRef.get(ref);
                    if (c != null) {
                        domainCapabilities.add(refOf(c));
                    }
                }
            }

            var decisionItems = confirmedDecisions.stream().filter(d -> d.getDomainCodes().contains(domain))
                    .map(d -> new Item(d.getPublicId(), d.getTitle(), d.getState().name(), null, null, null))
                    .sorted(Comparator.comparing(Item::id)).toList();

            var policies = new TreeMap<String, Item>();
            var contradictions = new ArrayList<Contradiction>();
            for (var r : confirmedEdges) {
                if (r.getRelationshipType() == RelationshipType.GOVERNS
                        && r.getSourceObjectType().resolvesAs() == CanonicalObjectType.KNOWLEDGE
                        && knowledgeEntryIds.contains(r.getSourceObjectId())) {
                    var source = byEntryId.get(r.getSourceObjectId());
                    var policyId = source.getEntry().getPublicId();
                    policies.putIfAbsent(policyId, new Item(policyId, source.getTitle(), source.getState().name(),
                            source.getVersion(), source.getAuthorityLevel(), source.getOwnerFunction()));
                    var capability = relationships.publicIdOf(r.getTargetObjectType(), r.getTargetObjectId());
                    var c = capabilityByRef.get(capability);
                    if (c != null) {
                        domainCapabilities.add(refOf(c));
                        governedBy.computeIfAbsent(refOf(c), k -> new TreeSet<>()).add(policyId);
                    }
                }
                if (r.getRelationshipType() == RelationshipType.CONTRADICTS && r.getResolvedInFavourOf() == null
                        && (knowledgeEntryIds.contains(r.getSourceObjectId()) || knowledgeEntryIds.contains(r.getTargetObjectId())
                            || r.getDomainCodes().contains(domain))) {
                    contradictions.add(new Contradiction(r.getPublicId(),
                            relationships.publicIdOf(r.getSourceObjectType(), r.getSourceObjectId()),
                            relationships.publicIdOf(r.getTargetObjectType(), r.getTargetObjectId()),
                            r.getRationale()));
                }
            }
            contradictions.sort(Comparator.comparing(Contradiction::id));
            touched.addAll(domainCapabilities);

            var gaps = new ArrayList<Gap>();
            if (domainState.equals("UNKNOWN")) {
                gaps.add(new Gap("UNREGISTERED_DOMAIN", domain, "no confirmed domain of this code exists in the registry; nothing can be confirmed under it"));
            }
            if (knowledgeItems.isEmpty()) {
                gaps.add(new Gap("NO_CONFIRMED_KNOWLEDGE", domain, "the enterprise has confirmed no knowledge in this domain"));
            }
            if (experiencesHere.isEmpty()) {
                gaps.add(new Gap("NO_CONFIRMED_EXPERIENCE", domain, "no confirmed experience is filed under this domain"));
            }
            for (var c : contradictions) {
                gaps.add(new Gap("CONTESTED", c.left() + " ⇄ " + c.right(), "an acknowledged contradiction is open; neither side is settled"));
            }

            var awaiting = (int) proposedKnowledge.stream().filter(v -> v.getDomainCodes().contains(domain)).count()
                    + (int) proposedExperiences.stream().filter(v -> v.getDomainCodes().contains(domain)).count()
                    + (int) proposedDecisions.stream().filter(d -> d.getDomainCodes().contains(domain)).count();

            knowledgeItems.sort(Comparator.comparing(Item::id));
            packages.add(new DomainContextPackage(domain, domainState, authorities == null ? List.of() : authorities,
                    List.copyOf(knowledgeItems), List.of(), experiencesHere.size(), List.copyOf(policies.values()),
                    decisionItems, List.copyOf(contradictions), List.copyOf(gaps), List.copyOf(domainCapabilities),
                    awaiting, null, null));
        }

        var capabilityClasses = touched.stream().map(ref -> {
            var c = capabilityByRef.get(ref);
            return new Capability(ref, c.getName(), c.getOwnerFunction(),
                    List.copyOf(governedBy.getOrDefault(ref, new TreeSet<>())));
        }).toList();
        var register = new CapabilityRegister(visibleCapabilities.size(), capabilityClasses.size(),
                "edrak.get_capability_context names what composes any capability; only those this scope touches are listed here");

        return new Governed(scope, constitution, capabilityClasses, register, List.copyOf(packages),
                inScopeExperienceRefs.size(), java.util.Collections.unmodifiableMap(inScopeExperienceRefs));
    }

    /**
     * The area's top open Helix suggestions, for the caller; none when no register is deployed or it cannot answer.
     * For a conversation that moved (ADR-079), those asked under its current topic first, and none its earlier topics
     * brought.
     */
    private PackagedHelixSuggestions helixSuggestionsIn(String domain, CallerIdentity caller, AskedByTopic asked) {
        var registry = helix.getIfAvailable();
        if (registry == null) {
            return PackagedHelixSuggestions.NONE;
        }
        try {
            // A moved conversation's own suggestions may sit behind the area's newest: look further, then order.
            var listed = registry.list(new HelixSuggestionRegister.Filter(domain, null, null, null,
                    asked.none() ? MAX_HELIX_SUGGESTIONS : MAX_HELIX_LOOKED_AT), caller);
            var ordered = asked.none() ? listed : java.util.stream.Stream.concat(
                    listed.stream().filter(s -> asked.current().contains(s.enrichmentRef())),
                    listed.stream().filter(s -> !asked.current().contains(s.enrichmentRef())
                            && !asked.earlier().contains(s.enrichmentRef()))).toList();
            var top = ordered.stream().limit(MAX_HELIX_SUGGESTIONS)
                    .map(s -> new PackagedHelixSuggestion(s.ref(), s.kind() == null ? null : s.kind().name(), s.text(),
                            s.seenIn(), s.enrichmentRef(), s.affirmedBy(), s.declinedBy()))
                    .toList();
            var open = registry.openCountByArea(caller).getOrDefault(domain, top.size());
            return new PackagedHelixSuggestions(Math.max(open, top.size()), top, HELIX_SUGGESTIONS_NOTE);
        } catch (RuntimeException unread) {
            return PackagedHelixSuggestions.NONE;
        }
    }

    /** How many of an area's suggestions are looked at to put a moved conversation's own first. */
    static final int MAX_HELIX_LOOKED_AT = 100;

    private static String refOf(com.isc.edrak.capabilitycontext.CapabilityReference c) {
        return c.getRegistryId() != null ? c.getRegistryId() : c.getPublicId();
    }

    /**
     * The experiences what the session states brings up — ranked, floored,
     * bounded and confirmed — or none, saying why.
     */
    private ExperienceRecall recallFor(Governed governed, String statedIntent, CallerIdentity caller,
                                       SessionTopic topic) {
        var recall = recallFor(governed, statedIntent, caller);
        if (topic == null || !topic.moved() || !"STATED_INTENT".equals(recall.basis())) {
            return recall;
        }
        // The same ranking, said for what it was ranked against: the subject the conversation is on now.
        return new ExperienceRecall(recall.basis(), recall.experiences(), recall.confirmedInScope(),
                "Ranked against what this conversation is about now (\u00ab" + topic.topic().subject()
                        + "\u00bb, topic " + topic.topic().version() + "), not the purpose it opened on. "
                        + recall.note());
    }

    private ExperienceRecall recallFor(Governed governed, String statedIntent, CallerIdentity caller) {
        var confirmedInScope = governed.confirmedInScope();
        if (confirmedInScope == 0) {
            return new ExperienceRecall("NONE_IN_SCOPE", List.of(), 0,
                    "No confirmed experience is filed under these domains.");
        }
        var intent = normalise(statedIntent);
        if (intent.isEmpty()) {
            return new ExperienceRecall("NO_STATED_INTENT", List.of(), confirmedInScope,
                    "This session states no purpose or pain, so no experience is named. When the conversation names "
                            + "one, ask edrak.find_similar_experiences or edrak.recall_experience.");
        }
        var service = recall.getIfAvailable();
        if (service == null) {
            return new ExperienceRecall("UNAVAILABLE", List.of(), confirmedInScope,
                    "Experience recall is not available here; ask edrak.find_similar_experiences when you need precedents.");
        }
        try {
            var found = service.findSimilar(new SimilarExperienceQuery(intent, null, null, null, null, governed.scope(),
                    MAX_RELEVANT_EXPERIENCES, false), caller).stream()
                    .filter(e -> LifecycleState.CONFIRMED.name().equals(e.state()))
                    .filter(e -> governed.ownerByExperienceRef().containsKey(e.canonicalPublicId() + "@" + e.version()))
                    .limit(MAX_RELEVANT_EXPERIENCES)
                    .map(e -> new RelevantExperience(e.canonicalPublicId(), e.name(), e.state(), e.version(),
                            blankToNull(governed.ownerByExperienceRef().get(e.canonicalPublicId() + "@" + e.version())),
                            List.copyOf(e.domainCodes()),
                            Math.round(e.score() * 10_000) / 10_000.0))
                    .toList();
            return new ExperienceRecall("STATED_INTENT", found, confirmedInScope, found.isEmpty()
                    ? "Nothing ISC has confirmed in these domains clears the relevance floor for what this session states. "
                            + "That silence is the answer; ask edrak.find_similar_experiences when the conversation names a pain."
                    : "Ranked against what this session states, best first; at most " + MAX_RELEVANT_EXPERIENCES
                            + ". Ask edrak.recall_experience for any of them in full.");
        } catch (RuntimeException unavailable) {
            return new ExperienceRecall("UNAVAILABLE", List.of(), confirmedInScope,
                    "Experience recall could not answer just now; ask edrak.find_similar_experiences when you need precedents.");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /** The domains a governed change touches, for fan-out; empty when the change is not domain-scoped. */
    @Transactional(readOnly = true)
    public Set<String> domainsOf(String aggregateType, UUID aggregateId) {
        var out = new LinkedHashSet<String>();
        switch (aggregateType) {
            case "KNOWLEDGE" -> knowledge.findByEntryIdOrderByVersionAsc(aggregateId).forEach(v -> out.addAll(v.getDomainCodes()));
            case "EXPERIENCE" -> experiences.findByExperienceIdOrderByVersionAsc(aggregateId).forEach(v -> out.addAll(v.getDomainCodes()));
            case "DECISION" -> decisions.findById(aggregateId).ifPresent(d -> out.addAll(d.getDomainCodes()));
            case "RELATIONSHIP" -> relationships.findById(aggregateId).map(KnowledgeRelationship::getDomainCodes).ifPresent(out::addAll);
            default -> { }
        }
        return out;
    }
}
