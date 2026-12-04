package com.isc.edrak.outbox;

import com.isc.edrak.graph.GraphProjector;
import com.isc.edrak.semantic.SemanticProjector;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Applies one event's projections in a transaction of their own (section 18).
 *
 * <p>This exists so a failing projection cannot take the handler's record of
 * the failure with it. A projector joining the handler's transaction marks it
 * rollback-only when it throws, so the {@code markFailed} that follows — the
 * attempt count and the error text an operator needs to see why an event is
 * stuck — is discarded at commit, and the commit itself fails. The event would
 * then retry forever, reporting attempt 1 and no reason.
 *
 * <p>Only the outbox path is isolated this way. A projector called directly —
 * by a rebuild, or by a test — keeps the caller's transaction, because there it
 * must see canonical writes the caller has not committed yet.
 */
@Service
public class ProjectionApplier {

    private final SemanticProjector semanticProjector;
    private final GraphProjector graphProjector;

    public ProjectionApplier(SemanticProjector semanticProjector, GraphProjector graphProjector) {
        this.semanticProjector = semanticProjector;
        this.graphProjector = graphProjector;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void apply(String aggregateType, UUID aggregateId) {
        // One event, every projection that cares about it. A knowledge change
        // moves both the semantic index and the graph, and both read canonical
        // state rather than the event, so neither can disagree with the other
        // about what changed.
        switch (aggregateType) {
            case OutboxRecorder.AGGREGATE_KNOWLEDGE -> {
                semanticProjector.project(aggregateId);
                graphProjector.projectKnowledge(aggregateId);
            }
            case OutboxRecorder.AGGREGATE_CAPABILITY -> graphProjector.projectCapability(aggregateId);
            case OutboxRecorder.AGGREGATE_RELATIONSHIP ->
                    graphProjector.projectRelationship(aggregateId);
            case OutboxRecorder.AGGREGATE_EXPERIENCE -> {
                semanticProjector.projectExperience(aggregateId);
                graphProjector.projectExperience(aggregateId);
            }
            case OutboxRecorder.AGGREGATE_PATTERN -> graphProjector.projectPattern(aggregateId);
            case OutboxRecorder.AGGREGATE_PERSONA -> graphProjector.projectPersona(aggregateId);
            case OutboxRecorder.AGGREGATE_OUTCOME -> graphProjector.projectOutcome(aggregateId);
            case OutboxRecorder.AGGREGATE_PRINCIPLE -> {
                // The Constitution is findable by meaning now, so the two or
                // three principles that bear on a matter can be handed to a
                // conversation instead of all nineteen in every prompt.
                semanticProjector.projectPrinciple(aggregateId);
                graphProjector.projectPrinciple(aggregateId);
            }
            case OutboxRecorder.AGGREGATE_DECISION -> graphProjector.projectDecision(aggregateId);
            case OutboxRecorder.AGGREGATE_ASSEMBLY -> graphProjector.projectAssembly(aggregateId);
            case OutboxRecorder.AGGREGATE_EPISODE -> graphProjector.projectEpisode(aggregateId);
            case OutboxRecorder.AGGREGATE_LEARNING -> graphProjector.projectLearning(aggregateId);
            // ADR-059: a component with its PART_OF and COMPOSES edges (its
            // compositions' events name the component), and a qualified
            // opportunity with its RESTS_ON edges.
            case OutboxRecorder.AGGREGATE_COMPONENT -> graphProjector.projectComponent(aggregateId);
            case OutboxRecorder.AGGREGATE_OPPORTUNITY -> graphProjector.projectOpportunity(aggregateId);
            // ADR-106: a pain an agent revealed, with REVEALED_BY and FELT_IN.
            case com.isc.edrak.pain.revelation.PainRevelations.AGGREGATE -> graphProjector.projectRevelation(aggregateId);
            default -> { }
        }
        if (!OutboxRecorder.AGGREGATE_RELATIONSHIP.equals(aggregateType)) {
            // A node has just been projected, so any confirmed relationship
            // that was waiting for it can now be drawn. Edges are drawn only
            // between projected endpoints, and the relationship's own event has
            // already been published and will never be reprocessed - so
            // without this, an edge confirmed before its endpoint existed was
            // lost permanently (2 October 2026). Excluded for relationships
            // themselves: projectRelationship has just drawn that edge.
            graphProjector.redrawEdgesTouching(aggregateId);
        }
    }
}
