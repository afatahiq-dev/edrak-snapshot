package com.isc.edrak.governance;

/**
 * What an authority grant entitles its holder to.
 *
 * <p>Two kinds, and the distinction is load-bearing. {@link #CONFIRM} is the
 * right to decide that something is true — every grant before 3 October was
 * this, and it is the only kind any caller-facing authority check will accept.
 * {@link #SUPPLY} is an obligation rather than a right: the function owes
 * answers for a domain, so EdrakQi can address a request to somebody instead of
 * to the room.
 *
 * <p>A SUPPLY grant confers <strong>no</strong> right to confirm. If it did,
 * making a business owner answerable for a question would also let them sign
 * their own answer, and the separation this system protects everywhere else —
 * agents carry the pen, humans sign; an agent may never confirm — would have a
 * hole in it exactly where the money and the obligations are.
 */
public enum AuthorityKind {

    /** May decide a claim covering the domain is true. */
    CONFIRM,

    /** Owes answers for the domain, and may confirm nothing. */
    SUPPLY
}
