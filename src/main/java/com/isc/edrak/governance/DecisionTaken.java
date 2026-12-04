package com.isc.edrak.governance;

import java.time.Instant;
import java.util.UUID;

/**
 * A confirm or a reject was saved (ADR-095 §2, Phase 1): what the decision's evidence record is built from, once the
 * deciding transaction commits. Carries the validation record's own fields, nothing the record does not hold.
 *
 * @param validationRecordId the {@code validation_record} row it announces
 * @param underRuleRef       the standing rule it was taken under (ADR-075); null when a person decided directly
 */
public record DecisionTaken(UUID validationRecordId, UUID objectId, String objectType, ValidationDecision decision,
                            String reason, String decidedBy, Instant decidedAt, String correlationId,
                            String underRuleRef) {
}
