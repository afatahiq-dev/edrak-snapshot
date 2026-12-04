package com.isc.edrak.persona;

/**
 * What kind of participant a persona is (section 12: "human, organization and
 * agent participants").
 *
 * <p>Recorded because the Constitution's principles do not mean the same thing
 * for each. Identity First asks that a person not be made to re-declare what is
 * already known about them; applied to an agent holding a service credential it
 * is a statement about token reuse, and applied to an organization it is a
 * statement about not re-collecting a registration the enterprise already has.
 * A design reviewed as though every actor were a person will be wrong about two
 * of the three.
 */
public enum ActorType {

    /** A person being served. */
    HUMAN,

    /** A company, agency or other legal entity acting through a representative. */
    ORGANIZATION,

    /** A software agent or service participating on someone's behalf. */
    AGENT
}
