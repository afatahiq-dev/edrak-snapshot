package com.isc.edrak.source;

/** Fragment locator kinds (section 7: page/section/heading/paragraph/JSON pointer/row). */
public enum LocatorType {
    PAGE,
    SECTION,
    HEADING,
    PARAGRAPH,
    JSON_POINTER,
    ROW,
    /** A statement in a conversation transcript (ADR-036): {@code statement:<sequence>}. */
    STATEMENT,

    /** A capability's answer to one call. */
    RESPONSE
}
