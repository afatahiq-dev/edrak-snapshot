package com.isc.edrak.profile;

import com.isc.edrak.session.semantic.SemanticEvaluator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What this deployment can actually do, faculty by faculty — computed from
 * the declared profile and from what is wired, never merely declared (ARP-001
 * v1.2 §4). The self-definition carries the result to every agent; the
 * entry points of a disabled faculty ask here before doing anything.
 */
@Component
public class ProductionProfileService {

    public static final String DOCUMENT_INGESTION = "document_ingestion";
    public static final String SEMANTIC_INTERVENTIONS = "semantic_interventions";
    public static final String CAPABILITY_NEGOTIATION = "capability_negotiation";

    private final ProductionProfile profile;
    private final boolean candidateSelected;
    private final ObjectProvider<SemanticEvaluator> evaluator;

    public ProductionProfileService(@Value("${edrak.production-profile:}") String profile,
                                    @Value("${edrak.ingestion.extractor.candidate:}") String candidate,
                                    @Value("${edrak.ingestion.extractor.selected-by:}") String selectedBy,
                                    ObjectProvider<SemanticEvaluator> evaluator) {
        this.profile = ProductionProfile.parse(profile);
        this.candidateSelected = !candidate.isBlank() && !selectedBy.isBlank();
        this.evaluator = evaluator;
    }

    public ProductionProfile profile() {
        return profile;
    }

    /** Documents may enter here: never in P1; in P2/P3 only through a candidate Architecture selected after C1; in development, always. */
    public boolean documentIngestionEnabled() {
        return switch (profile) {
            case DEVELOPMENT -> true;
            case P1_CONVERSATIONAL_INSTITUTIONAL_COGNITION -> false;
            case P2_SEMANTIC_INSTITUTIONAL_COGNITION, P3_EXPERIENCE_FACTORY_COGNITION -> candidateSelected;
        };
    }

    /** A semantic intervention can arrive here if and only if an evaluator passed the gate of §6.3. */
    public boolean semanticInterventionsEnabled() {
        return evaluator.getIfAvailable() != null;
    }

    /** Phase 3 is not built; no deployment negotiates with capability agents. */
    public boolean capabilityNegotiationEnabled() {
        return false;
    }

    /**
     * An integration test may open a session here only in development (ADR-082; the owner, 25 October 2026): on a
     * deployment with a production profile its output would wait for people as if someone had said it.
     */
    public boolean testRunsAllowed() {
        return profile == ProductionProfile.DEVELOPMENT;
    }

    public void requireDocumentIngestion() {
        if (!documentIngestionEnabled()) {
            throw new FacultyDisabledException(DOCUMENT_INGESTION, profile);
        }
    }

    /** The §0.1 faculty map as this deployment actually stands. */
    public Map<String, String> faculties() {
        var m = new LinkedHashMap<String, String>();
        m.put("business_agent_relationships", "enabled");
        m.put("governed_memory", "enabled");
        m.put("conversational_acquisition", "enabled");
        m.put("deterministic_interventions", "enabled");
        m.put("constitution", "enabled");
        m.put(DOCUMENT_INGESTION, state(documentIngestionEnabled()));
        m.put(SEMANTIC_INTERVENTIONS, state(semanticInterventionsEnabled()));
        m.put(CAPABILITY_NEGOTIATION, state(capabilityNegotiationEnabled()));
        return m;
    }

    private static String state(boolean enabled) {
        return enabled ? "enabled" : "disabled";
    }
}
