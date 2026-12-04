package com.isc.edrak.capabilitycontext;

/**
 * What the enterprise has found about composing two capabilities (CC-8).
 *
 * <p>Three values rather than a boolean, because the interesting case is the
 * third. Most real findings are not "these never work together" but "these work
 * together provided something holds", and a model with only two values forces
 * that into whichever neighbour is less wrong — usually COMPATIBLE, since
 * nobody wants to block a composition that does work. The condition is then
 * lost, and rediscovered by whoever violates it.
 */
public enum CompatibilityKind {

    /**
     * Composed successfully, and the enterprise says so. Worth recording
     * separately from silence: section 13 asks authors to prefer proven
     * compositions, and an absence of complaints is not proof.
     */
    COMPATIBLE,

    /** Cannot be composed. An assembly that does so is refused. */
    INCOMPATIBLE,

    /** Composable while the stated conditions hold; the assembly is warned. */
    CONDITIONAL;

    public boolean blocksAssembly() {
        return this == INCOMPATIBLE;
    }
}
