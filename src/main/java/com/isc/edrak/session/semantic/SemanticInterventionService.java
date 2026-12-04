package com.isc.edrak.session.semantic;

import com.isc.edrak.common.QuotedData;
import com.isc.edrak.session.intervention.Intervention;
import com.isc.edrak.session.intervention.InterventionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * Evaluator → materiality gate → intervention, phase {@code SEMANTIC}
 * (ARP-001 v1.1 §6.0, WP3). Exists only when a {@link SemanticEvaluator}
 * bean exists, which {@link SemanticEvaluatorConfiguration} permits only
 * behind a signed, pinned qualification.
 *
 * <p>Every finding that passes the gate becomes an intervention that
 * <em>says</em> something — INFO, or ACTION where a human act is the natural
 * answer — and nothing more. CONFIRMATION_REQUIRED here is a suggestion to
 * propose; the proposal itself, with the speaker's verbatim words as
 * evidence, is a later step and a human's or the pen-holder's act (§7.5).
 */
public class SemanticInterventionService {

    private static final Logger log = LoggerFactory.getLogger(SemanticInterventionService.class);

    private final SemanticEvaluator evaluator;
    private final MaterialityGate gate;
    private final InterventionService interventions;
    private final Clock clock;

    public SemanticInterventionService(SemanticEvaluator evaluator, MaterialityGate gate,
                                       InterventionService interventions, Clock clock) {
        this.evaluator = evaluator;
        this.gate = gate;
        this.interventions = interventions;
        this.clock = clock;
    }

    public List<Intervention> evaluate(SemanticContext context) {
        var triggeredAt = clock.instant();
        var outcome = gate.admit(context, evaluator.evaluate(context));
        for (var drop : outcome.dropped()) {
            log.info("semantic finding dropped ({}): {} {}", drop.reason(), drop.finding().type(), drop.finding().claim());
        }
        var raised = new ArrayList<Intervention>();
        for (var finding : outcome.admitted()) {
            var request = new InterventionService.Request(finding.type(), priorityOf(finding), "semantic:" + evaluator.identity(),
                    messageOf(finding), finding.targetObjectIds(), List.of(), null, actionOf(finding), null,
                    List.of(context.turnId()), triggeredAt);
            var intervention = interventions.raise(context.sessionPublicId(), request, Intervention.PHASE_SEMANTIC);
            if (intervention != null) {
                raised.add(intervention);
            }
        }
        return List.copyOf(raised);
    }

    static String priorityOf(SemanticFinding finding) {
        return switch (finding.type()) {
            case "CONTRADICTION", "AMBIGUITY", "CONFIRMATION_REQUIRED" -> InterventionService.ACTION;
            default -> InterventionService.INFO;
        };
    }

    static String actionOf(SemanticFinding finding) {
        return switch (finding.type()) {
            case "CONTRADICTION" -> "RESOLVE_CONTRADICTION";
            case "AMBIGUITY" -> "ANSWER_QUESTION";
            case "CONFIRMATION_REQUIRED" -> "PROPOSE";
            case "RELATIONSHIP_DISCOVERY" -> "PROPOSE_RELATIONSHIP";
            default -> "NONE";
        };
    }

    /** Caps, in code points, on the model's claim and question and on the speaker's words it quotes. */
    static final int CLAIM_CHARS = 500;
    static final int EVIDENCE_CHARS = 500;
    static final int QUESTION_CHARS = 500;

    private static final List<String> BANDS = List.of("HIGH", "MEDIUM", "LOW");

    /**
     * The message is EdrakQi speaking. The claim and the question are the
     * model's words and the evidence is the speaker's, so each goes in as a
     * {@link QuotedData#json} string — one line, inside its quotes, marks
     * neutralised — and only the joining words and the band are EdrakQi's (a
     * band outside the schema's three is quoted too).
     */
    static String messageOf(SemanticFinding finding) {
        var quote = finding.evidenceQuote() == null || finding.evidenceQuote().isBlank() ? ""
                : " — " + QuotedData.json(finding.evidenceQuote().strip(), EVIDENCE_CHARS);
        var question = finding.discriminatingQuestion() == null || finding.discriminatingQuestion().isBlank() ? ""
                : " Question: " + QuotedData.json(finding.discriminatingQuestion().strip(), QUESTION_CHARS);
        var band = BANDS.contains(finding.confidenceBand()) ? finding.confidenceBand() : QuotedData.json(finding.confidenceBand(), 16);
        return QuotedData.json(finding.claim(), CLAIM_CHARS) + quote + question + " [" + band + "]";
    }
}
