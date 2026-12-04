package com.isc.edrak.source;

/** What a source artifact is (ADR-036): a document the institution wrote, or a conversation its people had. */
public enum SourceKind {

    /** A filed document; evidence is a span of it. */
    DOCUMENT,

    /** A sealed conversation; evidence is a statement somebody made in it. */
    CONVERSATION,

    /**
     * An authorised capability's answer to one call; evidence is what it
     * returned, carrying which capability was asked, through what, and when.
     *
     * <p>The owner's rule of 4 October 2026: an authority inside the enterprise
     * may be a person or a capability. A machine's answer is not a speaker's
     * statement — nobody was in the room — and not a document span. Giving it a
     * kind of its own is what lets a validator weigh it as what it is.
     */
    CAPABILITY
}
