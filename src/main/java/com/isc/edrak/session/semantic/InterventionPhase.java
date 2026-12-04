package com.isc.edrak.session.semantic;

import com.isc.edrak.session.intervention.Intervention;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * What this deployment tells every agent on first contact (§4
 * {@code interventionPhase}): {@code SEMANTIC} if and only if a qualified
 * evaluator is wired, {@code DETERMINISTIC} otherwise. The self-definition
 * cannot claim more than the deployment can do.
 */
@Component
public class InterventionPhase {

    private final ObjectProvider<SemanticEvaluator> evaluator;

    public InterventionPhase(ObjectProvider<SemanticEvaluator> evaluator) {
        this.evaluator = evaluator;
    }

    public String current() {
        return evaluator.getIfAvailable() == null ? Intervention.PHASE_DETERMINISTIC : Intervention.PHASE_SEMANTIC;
    }
}
