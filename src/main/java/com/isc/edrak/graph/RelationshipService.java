package com.isc.edrak.graph;

import com.isc.edrak.capabilitycontext.CapabilityNotFoundException;
import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.decision.DecisionService;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.knowledge.KnowledgeEntryRepository;
import com.isc.edrak.knowledge.KnowledgeNotFoundException;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outcome.OutcomeDefinitionService;
import com.isc.edrak.persona.PersonaService;
import com.isc.edrak.pattern.ExperiencePatternService;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Governed lifecycle for relationships (specification sections 6.1 and 10.3).
 *
 * <p>The same rule as knowledge, for the same reason (ADR-004): an agent may
 * assert that a policy governs a capability, and that assertion is a claim about
 * the enterprise. It is drawn in the graph only when an authority confirms it,
 * so a traversal never crosses an edge nobody agreed to.
 */
@Service
public class RelationshipService {

    static final String ACTION_PROPOSE = "RELATIONSHIP_PROPOSED";
    static final String ACTION_RESOLVE = "RELATIONSHIP_RESOLVED";
    static final String ACTION_CONFIRM = "RELATIONSHIP_CONFIRMED";
    static final String ACTION_REJECT = "RELATIONSHIP_REJECTED";
    static final String OBJECT_RELATIONSHIP = "KNOWLEDGE_RELATIONSHIP";

    private final KnowledgeRelationshipRepository relationshipRepository;
    private final KnowledgeEntryRepository knowledgeRepository;
    private final CapabilityReferenceRepository capabilityRepository;
    private final ExperienceLifecycleService experienceService;
    private final ExperiencePatternService patternService;
    private final PersonaService personaService;
    private final OutcomeDefinitionService outcomeService;
    private final ConstitutionService constitutionService;
    private final DecisionService decisionService;
    private final com.isc.edrak.episode.EpisodeService episodeService;
    private final com.isc.edrak.learning.LearningService learningService;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    private final com.isc.edrak.provenance.CitationService citations;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final com.isc.edrak.experience.ExperienceRepository experienceRepository;
    private final com.isc.edrak.pattern.ExperiencePatternRepository patternRepository;
    private final com.isc.edrak.constitution.ConstitutionPrincipleRepository principleRepository;
    private final com.isc.edrak.decision.DecisionRecordRepository decisionRepository;
    private final com.isc.edrak.episode.EpisodeRepository episodeRepository;
    private final com.isc.edrak.learning.LearningRepository learningRepository;
    private final com.isc.edrak.outcome.OutcomeDefinitionRepository outcomeRepository;
    private final com.isc.edrak.persona.PersonaRepository personaRepository;
    private final Clock clock;

    public RelationshipService(KnowledgeRelationshipRepository relationshipRepository,
                               KnowledgeEntryRepository knowledgeRepository,
                               CapabilityReferenceRepository capabilityRepository,
                               ExperienceLifecycleService experienceService,
                               ExperiencePatternService patternService,
                               PersonaService personaService,
                               OutcomeDefinitionService outcomeService,
                               ConstitutionService constitutionService,
                               DecisionService decisionService,
                               com.isc.edrak.episode.EpisodeService episodeService,
                               com.isc.edrak.learning.LearningService learningService,
                               AuthorityService authorityService,
                               AuditService auditService,
                               OutboxRecorder outboxRecorder,
                               PublicIdSequence publicIdSequence,
                               com.isc.edrak.provenance.CitationService citations,
                               org.springframework.jdbc.core.JdbcTemplate jdbc,
                               com.isc.edrak.experience.ExperienceRepository experienceRepository,
                               com.isc.edrak.pattern.ExperiencePatternRepository patternRepository,
                               com.isc.edrak.constitution.ConstitutionPrincipleRepository principleRepository,
                               com.isc.edrak.decision.DecisionRecordRepository decisionRepository,
                               com.isc.edrak.episode.EpisodeRepository episodeRepository,
                               com.isc.edrak.learning.LearningRepository learningRepository,
                               com.isc.edrak.outcome.OutcomeDefinitionRepository outcomeRepository,
                               com.isc.edrak.persona.PersonaRepository personaRepository,
                               Clock clock) {
        this.citations = citations;
        this.jdbc = jdbc;
        this.experienceRepository = experienceRepository;
        this.patternRepository = patternRepository;
        this.principleRepository = principleRepository;
        this.decisionRepository = decisionRepository;
        this.episodeRepository = episodeRepository;
        this.learningRepository = learningRepository;
        this.outcomeRepository = outcomeRepository;
        this.personaRepository = personaRepository;
        this.relationshipRepository = relationshipRepository;
        this.knowledgeRepository = knowledgeRepository;
        this.capabilityRepository = capabilityRepository;
        this.experienceService = experienceService;
        this.patternService = patternService;
        this.personaService = personaService;
        this.outcomeService = outcomeService;
        this.constitutionService = constitutionService;
        this.decisionService = decisionService;
        this.episodeService = episodeService;
        this.learningService = learningService;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    /**
     * Asserts a relationship, as a proposal.
     *
     * <p>Both endpoints are resolved before anything is written. A dangling edge
     * would be drawn in the graph as a node with no canonical identity, which is
     * precisely the untraceable state section 10.3 rules out.
     */
    @Transactional
    public KnowledgeRelationship propose(RelationshipType type, String sourcePublicId,
                                         String targetPublicId, List<String> domainCodes,
                                         BigDecimal confidence, CallerIdentity caller) {
        return propose(type, sourcePublicId, targetPublicId, domainCodes, confidence,
                null, List.of(), List.of(), caller);
    }

    /**
     * The same, as first-class memory (ADR-037): with the reason it holds and
     * the evidence it rests on — fragment ids of a document or a sealed
     * conversation, or the speaker's verbatim words, bound at seal.
     */
    @Transactional
    public KnowledgeRelationship propose(RelationshipType type, String sourcePublicId,
                                         String targetPublicId, List<String> domainCodes,
                                         BigDecimal confidence, String rationale,
                                         List<String> sourceFragmentIds, List<String> sourceQuotes,
                                         CallerIdentity caller) {
        requireProposeScope(caller);
        if (!type.isAvailable()) {
            throw new UnavailableRelationshipException(type);
        }
        if (type.isDerivedOnly()) {
            throw new IllegalArgumentException(type + " is drawn from the component or opportunity a person "
                    + "confirmed (ADR-059), never asserted on its own; propose or decide it there.");
        }

        // A type may allow more than one endpoint pair (section 10.2 gives
        // SUPPORTS two). The pair that both endpoints actually resolve against
        // is the one asserted; if none matches, the endpoints are wrong for
        // this relationship and the last resolution failure says why.
        var resolution = resolveEndpoints(type, sourcePublicId, targetPublicId);
        var endpoints = resolution.endpoints();
        var sourceId = resolution.sourceId();
        var targetId = resolution.targetId();
        if (sourceId.equals(targetId)) {
            throw new IllegalArgumentException(
                    "A relationship from an object to itself carries no information.");
        }

        var existing = relationshipRepository
                .findByRelationshipTypeAndSourceObjectIdAndTargetObjectId(type, sourceId, targetId);
        if (existing.isPresent()) {
            // Asserting the same edge twice is the same claim, not a stronger
            // one, so the original is returned rather than duplicated.
            return existing.get();
        }

        var relationship = relationshipRepository.save(new KnowledgeRelationship(
                publicIdSequence.nextRelationshipPublicId(), type, endpoints, sourceId, targetId,
                domainCodes, confidence, rationale == null || rationale.isBlank() ? null : rationale.strip(),
                caller.subject(), clock.instant()));
        citations.cite(com.isc.edrak.provenance.ObjectSourceRef.RELATIONSHIP, relationship.getId(),
                relationship.getPublicId(), null, sourceFragmentIds, sourceQuotes, caller);

        auditService.recordAllowed(caller, ACTION_PROPOSE, OBJECT_RELATIONSHIP,
                relationship.getId(), relationship.getPublicId(), null,
                Map.of("type", type.name(), "source", sourcePublicId, "target", targetPublicId));
        outboxRecorder.record(EventType.RELATIONSHIP_PROPOSED, OutboxRecorder.AGGREGATE_RELATIONSHIP,
                relationship.getId(), relationship.getPublicId(), null,
                Map.of("type", type.name()));
        return relationship;
    }

    /** Confirms a relationship, which is what puts it in the graph. */
    @Transactional
    public KnowledgeRelationship confirm(String publicId, String reason, CallerIdentity caller) {
        var relationship = require(publicId);
        requireValidationAuthority(caller, relationship, ACTION_CONFIRM);

        relationship.transitionTo(RelationshipState.CONFIRMED);
        relationship.recordDecision(caller.subject(), reason, clock.instant());

        auditService.recordAllowed(caller, ACTION_CONFIRM, OBJECT_RELATIONSHIP,
                relationship.getId(), publicId, null,
                Map.of("type", relationship.getRelationshipType().name(),
                        "reason", String.valueOf(reason)));
        outboxRecorder.record(EventType.RELATIONSHIP_CONFIRMED,
                OutboxRecorder.AGGREGATE_RELATIONSHIP, relationship.getId(), publicId, null,
                Map.of("type", relationship.getRelationshipType().name()));
        return relationship;
    }

    @Transactional
    public KnowledgeRelationship reject(String publicId, String reason, CallerIdentity caller) {
        var relationship = require(publicId);
        requireValidationAuthority(caller, relationship, ACTION_REJECT);

        relationship.transitionTo(RelationshipState.REJECTED);
        relationship.recordDecision(caller.subject(), reason, clock.instant());

        auditService.recordAllowed(caller, ACTION_REJECT, OBJECT_RELATIONSHIP,
                relationship.getId(), publicId, null, Map.of("reason", String.valueOf(reason)));
        outboxRecorder.record(EventType.RELATIONSHIP_REJECTED,
                OutboxRecorder.AGGREGATE_RELATIONSHIP, relationship.getId(), publicId, null,
                Map.of("type", relationship.getRelationshipType().name()));
        return relationship;
    }

    /**
     * Resolves a relationship: archived, with the resolution on the record.
     * For a contradiction this is the act that closes it — a superseding
     * version, a scoping decision, a rejected side — named in the reason.
     */
    @Transactional
    public KnowledgeRelationship resolve(String publicId, String reason, CallerIdentity caller) {
        return resolve(publicId, reason, null, caller);
    }

    /** The same, naming the side that stands (a public id of either end), when one does. */
    @Transactional
    public KnowledgeRelationship resolve(String publicId, String reason, String survivorPublicId,
                                         CallerIdentity caller) {
        var relationship = require(publicId);
        requireValidationAuthority(caller, relationship, ACTION_RESOLVE);
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A resolution names what settled it.");
        }
        if (survivorPublicId != null && !survivorPublicId.isBlank()) {
            var survivor = resolveAny(survivorPublicId.strip());
            if (!survivor.equals(relationship.getSourceObjectId()) && !survivor.equals(relationship.getTargetObjectId())) {
                throw new IllegalArgumentException("The surviving side must be one end of " + publicId + ".");
            }
            relationship.resolvedInFavourOf(survivor);
        }
        relationship.transitionTo(RelationshipState.ARCHIVED);
        relationship.recordDecision(caller.subject(), reason, clock.instant());
        auditService.recordAllowed(caller, ACTION_RESOLVE, OBJECT_RELATIONSHIP,
                relationship.getId(), publicId, null,
                Map.of("type", relationship.getRelationshipType().name(), "reason", reason));
        outboxRecorder.record(EventType.RELATIONSHIP_REJECTED,
                OutboxRecorder.AGGREGATE_RELATIONSHIP, relationship.getId(), publicId, null,
                Map.of("type", relationship.getRelationshipType().name(), "resolved", true));
        return relationship;
    }

    /** Resolved contradictions touching one object, either end (ADR-039). */
    @Transactional(readOnly = true)
    public List<KnowledgeRelationship> resolvedContradictionsOf(UUID objectId) {
        var out = new java.util.ArrayList<KnowledgeRelationship>();
        out.addAll(relationshipRepository.findByStateAndSourceObjectId(RelationshipState.ARCHIVED, objectId));
        out.addAll(relationshipRepository.findByStateAndTargetObjectId(RelationshipState.ARCHIVED, objectId));
        return out.stream().filter(r -> r.getRelationshipType() == RelationshipType.CONTRADICTS).toList();
    }

    /** Open contradictions touching one object: confirmed CONTRADICTS on either end (ADR-038). */
    @Transactional(readOnly = true)
    public List<KnowledgeRelationship> openContradictionsOf(UUID objectId) {
        return confirmedOf(objectId).stream()
                .filter(r -> r.getRelationshipType() == RelationshipType.CONTRADICTS)
                .toList();
    }

    /** Relationships in a state, oldest first — the review list when PROPOSED, the memory when CONFIRMED. */
    @Transactional(readOnly = true)
    public List<KnowledgeRelationship> inState(RelationshipState state) {
        return relationshipRepository.findByState(state).stream()
                .sorted(java.util.Comparator.comparing(KnowledgeRelationship::getCreatedAt))
                .toList();
    }

    /**
     * Relationships in one state with this object at the source end.
     *
     * <p>Separate from {@link #confirmedOf(UUID)} because a proposal is
     * directional in a way a confirmed memory is not: "this experience
     * remedies that one" and "that one remedies this" are opposite claims,
     * and a reader deciding whether to confirm needs to know which was made.
     */
    @Transactional(readOnly = true)
    public List<KnowledgeRelationship> sourcedAt(UUID objectId, RelationshipState state) {
        return relationshipRepository.findByStateAndSourceObjectId(state, objectId);
    }

    /** The same, with this object at the target end. */
    @Transactional(readOnly = true)
    public List<KnowledgeRelationship> targetedAt(UUID objectId, RelationshipState state) {
        return relationshipRepository.findByStateAndTargetObjectId(state, objectId);
    }

    /** Every confirmed relationship touching one object, either end. */
    @Transactional(readOnly = true)
    public List<KnowledgeRelationship> confirmedOf(UUID objectId) {
        var out = new java.util.ArrayList<>(relationshipRepository
                .findByStateAndSourceObjectId(RelationshipState.CONFIRMED, objectId));
        out.addAll(relationshipRepository.findByStateAndTargetObjectId(RelationshipState.CONFIRMED, objectId));
        return List.copyOf(out);
    }

    /** {@link #inState(RelationshipState)}, keeping only the edges this caller may see. */
    @Transactional(readOnly = true)
    public List<KnowledgeRelationship> inState(RelationshipState state, CallerIdentity caller) {
        return visibleTo(inState(state), caller);
    }

    /** {@link #confirmedOf(UUID)}, keeping only the edges this caller may see. */
    @Transactional(readOnly = true)
    public List<KnowledgeRelationship> confirmedOf(UUID objectId, CallerIdentity caller) {
        return visibleTo(confirmedOf(objectId), caller);
    }

    /**
     * One relationship, for a caller who may see it.
     *
     * <p>Refused the way an out-of-clearance knowledge read is refused, with
     * a 403 that says nothing about what was withheld: the edge exists, but
     * its type, its ends and its rationale are statements about objects the
     * caller may not read.
     */
    @Transactional(readOnly = true)
    public KnowledgeRelationship requireReadable(String publicId, CallerIdentity caller) {
        var relationship = require(publicId);
        if (relationship.getState() == RelationshipState.PROPOSED && !caller.mayReadProposals()) {
            throw new NotAuthorizedException("Reading proposed relationships needs the propose or validate scope.");
        }
        if (!visibleTo(relationship, caller)) {
            throw new NotAuthorizedException("Caller is not cleared to read both ends of this relationship.");
        }
        return relationship;
    }

    /** The edges of a list this caller may see, each endpoint looked up once. */
    @Transactional(readOnly = true)
    public List<KnowledgeRelationship> visibleTo(List<KnowledgeRelationship> relationships, CallerIdentity caller) {
        var seen = new java.util.HashMap<UUID, Boolean>();
        return relationships.stream().filter(r -> visibleTo(r, caller, seen)).toList();
    }

    /**
     * Whether this caller may see this edge at all.
     *
     * <p>A relationship has no classification of its own, and is not given
     * one: "KN-7 contradicts KN-9", with the reason, says something about both
     * ends, so it is exactly as sensitive as the more sensitive of the two,
     * and a stored label would only be a second copy that could drift from
     * them when either is reclassified. So the edge is visible when the caller
     * may read both ends, and a proposed edge only to a caller entitled to
     * proposals, as a proposed knowledge version is.
     */
    @Transactional(readOnly = true)
    public boolean visibleTo(KnowledgeRelationship relationship, CallerIdentity caller) {
        return visibleTo(relationship, caller, new java.util.HashMap<>());
    }

    private boolean visibleTo(KnowledgeRelationship relationship, CallerIdentity caller,
                              Map<UUID, Boolean> seen) {
        if (relationship.getState() == RelationshipState.PROPOSED && !caller.mayReadProposals()) {
            return false;
        }
        return endpointReadable(relationship.getSourceObjectType(), relationship.getSourceObjectId(), caller, seen)
                && endpointReadable(relationship.getTargetObjectType(), relationship.getTargetObjectId(), caller, seen);
    }

    /**
     * Whether this caller may read the object at one end of an edge, for a
     * reader that has the ends but not the edge — a batch read that went to
     * the table directly. The same rule {@link #visibleTo} applies to each end.
     */
    @Transactional(readOnly = true)
    public boolean endpointVisibleTo(CanonicalObjectType type, UUID id, CallerIdentity caller) {
        return endpointReadable(type, id, caller);
    }

    private boolean endpointReadable(CanonicalObjectType type, UUID id, CallerIdentity caller,
                                     Map<UUID, Boolean> seen) {
        return seen.computeIfAbsent(id, key -> endpointReadable(type, key, caller));
    }

    /**
     * Whether the caller may read the object at one end of an edge.
     *
     * <p>The object is what its confirmed version says it is, so when one
     * exists its classification decides. When none does, the object is not yet
     * institutional truth: only a caller entitled to proposals sees it, and
     * only if cleared for every version on file, because which draft is "the"
     * draft is not a question this check should have to answer. Episodes and
     * capabilities are records rather than proposals and carry one
     * classification each. An end that cannot be found, or whose label is not
     * one we know, is unreadable: an edge we cannot account for is withheld,
     * not shown.
     */
    private boolean endpointReadable(CanonicalObjectType type, UUID id, CallerIdentity caller) {
        var sql = switch (type.resolvesAs()) {
            case KNOWLEDGE -> "select state, classification from knowledge_version where knowledge_id = ?";
            case EXPERIENCE -> "select state, classification from experience_version where experience_id = ?";
            case EXPERIENCE_PATTERN -> "select state, classification from experience_pattern_version where pattern_id = ?";
            case CONSTITUTION_PRINCIPLE -> "select state, classification from constitution_version where principle_id = ?";
            case DECISION -> "select state, classification from decision_record where id = ?";
            case LEARNING -> "select state, classification from learning_version where learning_id = ?";
            case OUTCOME -> "select state, classification from outcome_definition_version where outcome_id = ?";
            case PERSONA -> "select state, classification from persona_version where persona_id = ?";
            case EPISODE -> "select 'CONFIRMED' as state, classification from episode where id = ?";
            case CAPABILITY -> "select 'CONFIRMED' as state, classification from capability_reference where id = ?";
            default -> null;
        };
        if (sql == null) {
            return false;
        }
        var rows = jdbc.queryForList(sql, id);
        if (rows.isEmpty()) {
            return false;
        }
        var confirmed = rows.stream().filter(row -> "CONFIRMED".equals(row.get("state"))).toList();
        if (confirmed.isEmpty() && !caller.mayReadProposals()) {
            return false;
        }
        for (var row : confirmed.isEmpty() ? rows : confirmed) {
            Classification classification;
            try {
                classification = Classification.valueOf(String.valueOf(row.get("classification")));
            } catch (IllegalArgumentException unknown) {
                return false;
            }
            if (!caller.mayRead(classification)) {
                return false;
            }
        }
        return true;
    }

    @Transactional(readOnly = true)
    public java.util.Optional<KnowledgeRelationship> findById(UUID id) {
        return relationshipRepository.findById(id);
    }

    /** The public id of an endpoint, whichever table it lives in. */
    @Transactional(readOnly = true)
    public String publicIdOf(CanonicalObjectType type, UUID id) {
        if (type.resolvesAs() == CanonicalObjectType.CAPABILITY) {
            return capabilityRepository.findById(id)
                    .map(c -> c.getRegistryId() != null ? c.getRegistryId() : c.getPublicId())
                    .orElse(id.toString());
        }
        var table = switch (type.resolvesAs()) {
            case KNOWLEDGE -> "knowledge_entry";
            case EXPERIENCE -> "experience";
            case EXPERIENCE_PATTERN -> "experience_pattern";
            case CONSTITUTION_PRINCIPLE -> "constitution_principle";
            case DECISION -> "decision_record";
            case EPISODE -> "episode";
            case LEARNING -> "learning";
            case OUTCOME -> "outcome_definition";
            case PERSONA -> "persona";
            default -> null;
        };
        if (table == null) {
            return id.toString();
        }
        var rows = jdbc.queryForList("select public_id from " + table + " where id = ?", String.class, id);
        return rows.isEmpty() ? id.toString() : rows.getFirst();
    }

    /** An object's id from any governed public id or capability registry id, by prefix. */
    @Transactional(readOnly = true)
    public UUID resolveAny(String publicId) {
        for (var kind : List.of(CanonicalObjectType.KNOWLEDGE, CanonicalObjectType.CAPABILITY,
                CanonicalObjectType.EXPERIENCE, CanonicalObjectType.EXPERIENCE_PATTERN,
                CanonicalObjectType.CONSTITUTION_PRINCIPLE, CanonicalObjectType.DECISION,
                CanonicalObjectType.EPISODE, CanonicalObjectType.LEARNING, CanonicalObjectType.OUTCOME,
                CanonicalObjectType.PERSONA)) {
            var found = tryResolve(kind, publicId);
            if (found.isPresent()) {
                return found.get();
            }
        }
        throw new IllegalArgumentException("No governed object is named " + publicId + ".");
    }

    @Transactional(readOnly = true)
    public KnowledgeRelationship require(String publicId) {
        return relationshipRepository.findByPublicId(publicId)
                .orElseThrow(() -> new RelationshipNotFoundException(publicId));
    }

    /** One resolved assertion: which pair it matched, and the two canonical ids. */
    private record Resolution(RelationshipType.Endpoints endpoints, UUID sourceId, UUID targetId) {
    }

    /**
     * Finds the endpoint pair both ids resolve under, looking each up without
     * throwing. Probing pairs by catching a not-found from a transactional
     * lookup marked the surrounding transaction rollback-only, which surfaced
     * only when the matching pair was not the first.
     */
    private Resolution resolveEndpoints(RelationshipType type, String sourcePublicId,
                                        String targetPublicId) {
        var available = type.availableEndpoints();
        if (available.isEmpty()) {
            throw new UnavailableRelationshipException(type);
        }
        RelationshipType.Endpoints nearest = available.getFirst();
        for (var endpoints : available) {
            var source = tryResolve(endpoints.source(), sourcePublicId);
            var target = tryResolve(endpoints.target(), targetPublicId);
            if (source.isPresent() && target.isPresent()) {
                return new Resolution(endpoints, source.get(), target.get());
            }
            if (source.isPresent() || target.isPresent()) {
                nearest = endpoints;
            }
        }
        // Nothing fit. Name the end that is missing, with the typed not-found the
        // caller expects; we are leaving the transaction anyway.
        resolve(nearest.source(), sourcePublicId);
        resolve(nearest.target(), targetPublicId);
        throw new IllegalArgumentException(type + " cannot hold between " + sourcePublicId + " and " + targetPublicId
                + ": it holds between " + available.stream().map(e -> e.source() + " → " + e.target()).toList() + ".");
    }

    /** A lookup that answers empty instead of throwing, so pairs can be tried inside one transaction. */
    private java.util.Optional<UUID> tryResolve(CanonicalObjectType type, String publicId) {
        return switch (type.resolvesAs()) {
            case KNOWLEDGE -> knowledgeRepository.findByPublicId(publicId).map(k -> k.getId());
            case CAPABILITY -> capabilityRepository.findByPublicId(publicId)
                    .or(() -> capabilityRepository.findByRegistryId(publicId)).map(c -> c.getId());
            case EXPERIENCE -> experienceRepository.findByPublicId(publicId)
                    .or(() -> experienceRepository.findByCode(publicId)).map(e -> e.getId());
            case EXPERIENCE_PATTERN -> patternRepository.findByPublicId(publicId)
                    .or(() -> patternRepository.findByCode(publicId)).map(x -> x.getId());
            case CONSTITUTION_PRINCIPLE -> principleRepository.findByPublicId(publicId)
                    .or(() -> principleRepository.findByCode(publicId)).map(x -> x.getId());
            case DECISION -> decisionRepository.findByPublicId(publicId).map(x -> x.getId());
            case EPISODE -> episodeRepository.findByPublicId(publicId).map(x -> x.getId());
            case LEARNING -> learningRepository.findByPublicId(publicId).map(x -> x.getId());
            case OUTCOME -> outcomeRepository.findByPublicId(publicId)
                    .or(() -> outcomeRepository.findByCode(publicId)).map(x -> x.getId());
            case PERSONA -> personaRepository.findByPublicId(publicId)
                    .or(() -> personaRepository.findByCode(publicId)).map(x -> x.getId());
            default -> java.util.Optional.empty();
        };
    }


    private UUID resolve(CanonicalObjectType type, String publicId) {
        return switch (type.resolvesAs()) {
            case KNOWLEDGE -> knowledgeRepository.findByPublicId(publicId)
                    .orElseThrow(() -> new KnowledgeNotFoundException(publicId))
                    .getId();
            case CAPABILITY -> capabilityRepository.findByPublicId(publicId)
                    .or(() -> capabilityRepository.findByRegistryId(publicId))
                    .orElseThrow(() -> new CapabilityNotFoundException(publicId))
                    .getId();
            case EXPERIENCE -> experienceService.require(publicId).getId();
            case EXPERIENCE_PATTERN -> patternService.require(publicId).getId();
            case CONSTITUTION_PRINCIPLE -> constitutionService.require(publicId).getId();
            case DECISION -> decisionService.require(publicId).getId();
            case EPISODE -> episodeService.require(publicId).getId();
            case LEARNING -> learningService.require(publicId).getId();
            // Canonical since CC-3, so an edge to an outcome points at the
            // definition that says what the metric means rather than at a hash
            // of whatever string the caller typed.
            case OUTCOME -> outcomeService.require(publicId).getId();
            // Canonical since CC-2. Resolving by code or public id means a
            // mistyped persona is refused here with a 404 rather than
            // accepted and then silently drawing no edge, which is the
            // failure this aggregate was added to end.
            case PERSONA -> personaService.require(publicId).getId();
            default -> throw new UnavailableRelationshipException(RelationshipType.RELATES_TO);
        };
    }

    private void requireProposeScope(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_PROPOSE, OBJECT_RELATIONSHIP,
                    null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
    }

    private void requireValidationAuthority(CallerIdentity caller, KnowledgeRelationship relationship,
                                            String action) {
        if (authorityService.canValidate(caller, relationship.getDomainCodes())) {
            return;
        }
        auditService.recordDenied(caller, action, OBJECT_RELATIONSHIP,
                relationship.getId(), relationship.getPublicId(), null,
                Map.of("function", String.valueOf(caller.function()),
                        "domains", relationship.getDomainCodes()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may assert relationships but never confirm them "
                            + "(agent-write-mode is PROPOSE_ONLY).");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), relationship.getDomainCodes()));
    }
}
