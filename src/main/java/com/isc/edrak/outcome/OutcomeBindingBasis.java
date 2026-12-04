package com.isc.edrak.outcome;

/**
 * How an assembly's word came to be bound to a canonical outcome.
 *
 * <p>Kept on the row because a reader deciding whether to trust a composition
 * needs to know whether anyone ever looked at it. A binding reached by
 * comparing spellings and a binding a person stated outright are both
 * bindings, and they are not equally strong evidence.
 */
public enum OutcomeBindingBasis {

    /** The word is the register's own code, spelling aside. */
    CODE,

    /** The word is an alias someone settled earlier. */
    ALIAS,

    /** A person said so, against no matching word at all. */
    STATED
}
