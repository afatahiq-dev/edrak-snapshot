package com.isc.edrak.ingestion;

import com.isc.edrak.governance.LifecycleState;
import java.util.EnumSet;
import java.util.Set;

/**
 * Ingestion job lifecycle (specification section 8.2):
 *
 * <pre>
 * RECEIVED -> VALIDATED -> EXTRACTED -> INTERPRETED -> PROPOSED -> ROUTED -> COMPLETED
 *          \-> FAILED / PARTIAL / QUARANTINED
 * </pre>
 *
 * <p>Like {@link com.isc.edrak.governance.LifecycleState}, the transition table
 * is a pure function of the enum so it is testable without infrastructure and
 * cannot be restated differently by a service.
 *
 * <p>QUARANTINED is reachable only from RECEIVED: a document is quarantined
 * because of what it is, which is decided before anything parses it. Once
 * content has been handed to a parser the failure mode is FAILED, not
 * quarantine.
 */
public enum IngestionState {

    RECEIVED {
        @Override
        public Set<IngestionState> allowedTransitions() {
            return EnumSet.of(VALIDATED, QUARANTINED, FAILED);
        }
    },
    VALIDATED {
        @Override
        public Set<IngestionState> allowedTransitions() {
            return EnumSet.of(EXTRACTED, FAILED);
        }
    },
    EXTRACTED {
        @Override
        public Set<IngestionState> allowedTransitions() {
            return EnumSet.of(INTERPRETED, PARTIAL, FAILED);
        }
    },
    INTERPRETED {
        @Override
        public Set<IngestionState> allowedTransitions() {
            return EnumSet.of(PROPOSED, PARTIAL, FAILED);
        }
    },
    PROPOSED {
        @Override
        public Set<IngestionState> allowedTransitions() {
            return EnumSet.of(ROUTED, PARTIAL, FAILED);
        }
    },
    ROUTED {
        @Override
        public Set<IngestionState> allowedTransitions() {
            return EnumSet.of(COMPLETED, PARTIAL);
        }
    },
    /** Some proposals were produced, some stage did not fully succeed. */
    PARTIAL {
        @Override
        public Set<IngestionState> allowedTransitions() {
            return EnumSet.of(COMPLETED, FAILED);
        }
    },
    COMPLETED {
        @Override
        public Set<IngestionState> allowedTransitions() {
            return EnumSet.noneOf(IngestionState.class);
        }
    },
    FAILED {
        @Override
        public Set<IngestionState> allowedTransitions() {
            return EnumSet.noneOf(IngestionState.class);
        }
    },
    /** Refused on type or security grounds before any parsing (section 17). */
    QUARANTINED {
        @Override
        public Set<IngestionState> allowedTransitions() {
            return EnumSet.noneOf(IngestionState.class);
        }
    };

    public abstract Set<IngestionState> allowedTransitions();

    public boolean canTransitionTo(IngestionState target) {
        return allowedTransitions().contains(target);
    }

    public boolean isTerminal() {
        return allowedTransitions().isEmpty();
    }

    /** Whether the pipeline stopped without producing usable proposals. */
    public boolean isUnsuccessful() {
        return this == FAILED || this == QUARANTINED;
    }
}
