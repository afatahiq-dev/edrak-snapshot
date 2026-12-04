package com.isc.edrak.ingestion;

import java.util.EnumSet;
import java.util.Set;

/**
 * Lifecycle of one extracted proposal.
 *
 * <pre>
 * PENDING -> ROUTED -> CONFIRMED
 *         \         \-> REJECTED
 *          \-> REJECTED / DUPLICATE
 * </pre>
 *
 * <p>CONFIRMED here means "promoted into canonical memory": the proposal itself
 * never becomes truth, it produces a {@code KnowledgeVersion} that then goes
 * through the knowledge lifecycle of section 6.2.
 */
public enum ProposalState {

    PENDING {
        @Override
        public Set<ProposalState> allowedTransitions() {
            return EnumSet.of(ROUTED, REJECTED, DUPLICATE);
        }
    },
    ROUTED {
        @Override
        public Set<ProposalState> allowedTransitions() {
            return EnumSet.of(CONFIRMED, REJECTED, DUPLICATE);
        }
    },
    CONFIRMED {
        @Override
        public Set<ProposalState> allowedTransitions() {
            return EnumSet.noneOf(ProposalState.class);
        }
    },
    REJECTED {
        @Override
        public Set<ProposalState> allowedTransitions() {
            return EnumSet.noneOf(ProposalState.class);
        }
    },
    /** Screening found the identical claim already in canonical memory. */
    DUPLICATE {
        @Override
        public Set<ProposalState> allowedTransitions() {
            return EnumSet.noneOf(ProposalState.class);
        }
    };

    public abstract Set<ProposalState> allowedTransitions();

    public boolean canTransitionTo(ProposalState target) {
        return allowedTransitions().contains(target);
    }

    public boolean isTerminal() {
        return allowedTransitions().isEmpty();
    }

    /** Whether this proposal is still waiting on a human decision. */
    public boolean isAwaitingDecision() {
        return this == PENDING || this == ROUTED;
    }
}
