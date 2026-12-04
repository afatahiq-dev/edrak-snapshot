package com.isc.edrak.governance;

import java.util.EnumSet;
import java.util.Set;

/**
 * The lifecycle every governed object moves through (section 6.2):
 *
 * <pre>
 * PROPOSED -> CONFIRMED -> SUPERSEDED -> ARCHIVED
 *          \-> REJECTED
 *          \-> WITHDRAWN
 * </pre>
 *
 * <p>WITHDRAWN (ADR-081) is terminal beside REJECTED, and is not a judgement:
 * the agent that proposed the version took it back because the person did,
 * quoting them. Only the six registers ADR-081 names (services, transaction
 * patterns, solutions, pains, experiences, knowledge) write it; their state
 * constraints allow it (V125), the other objects' do not.
 *
 * <p>The transition table lives here, as a pure function of the enum, so that
 * it is testable without a database and cannot be restated differently by a
 * service or a controller.
 *
 * <p>One table for knowledge, experiences, patterns, Constitution principles
 * and decisions alike. They are governed by the same rule — an agent may
 * propose, only an authority confirms (ADR-004) — and a second copy of these
 * transitions would eventually disagree with this one. Which object is being
 * governed changes who may confirm it, never what the states are.
 */
public enum LifecycleState {

    PROPOSED {
        @Override
        public Set<LifecycleState> allowedTransitions() {
            return EnumSet.of(CONFIRMED, REJECTED, WITHDRAWN);
        }
    },
    CONFIRMED {
        @Override
        public Set<LifecycleState> allowedTransitions() {
            return EnumSet.of(SUPERSEDED, ARCHIVED);
        }
    },
    SUPERSEDED {
        @Override
        public Set<LifecycleState> allowedTransitions() {
            return EnumSet.of(ARCHIVED);
        }
    },
    ARCHIVED {
        @Override
        public Set<LifecycleState> allowedTransitions() {
            return EnumSet.noneOf(LifecycleState.class);
        }
    },
    REJECTED {
        @Override
        public Set<LifecycleState> allowedTransitions() {
            return EnumSet.noneOf(LifecycleState.class);
        }
    },
    WITHDRAWN {
        @Override
        public Set<LifecycleState> allowedTransitions() {
            return EnumSet.noneOf(LifecycleState.class);
        }
    };

    public abstract Set<LifecycleState> allowedTransitions();

    public boolean canTransitionTo(LifecycleState target) {
        return allowedTransitions().contains(target);
    }

    public boolean isTerminal() {
        return allowedTransitions().isEmpty();
    }

    /**
     * Section 6.2: default agent recall sees CONFIRMED and currently effective
     * versions only. Anything else takes explicit query intent and
     * authorization — and it is also what a projection may hold, since the
     * index and the graph must not surface what recall would refuse.
     */
    public boolean isDefaultRecallVisible() {
        return this == CONFIRMED;
    }
}
