package com.isc.edrak.session.attribution;

import java.time.Instant;
import java.util.List;

/**
 * Whose testimony a business agent's session is (ADR-097): computed from the record every time it is read.
 *
 * @param status        {@code TEST} (the ADR-082 mark), {@code EXPERT} (a person) or {@code UNATTRIBUTED}
 * @param source        how it is known: {@code TEST_FLAG}; for EXPERT {@code PERSON} (a person attributed it),
 *                      {@code DECLARED_AT_OPEN} (the agent named its expert through a linked handle),
 *                      {@code ACTING_FOR} (the human it acts for) or {@code SPEAKER} (the linked speaker of its
 *                      turns); null when unattributed
 * @param personSub     the expert's sign-in subject; null unless EXPERT, and never shown to an agent
 * @param personName    the expert's name where EdrakQi knows one; never shown to an agent
 * @param areaExpert    the expert is a live named expert (area_expert) of one of the session's areas
 * @param expertAreas   the session's areas the person is named expert of
 * @param areas         the session's areas (its domain scope)
 * @param by            who said so: the person who attributed it or marked the test run; null when read from the
 *                      record (a test run that said so at open, a declared, acting-for or speaker expert)
 * @param reason        why, as the person gave it (or the test run's reason)
 * @param recordedUnattributedAt when it was recorded as nobody's attributed testimony (audit
 *                      {@code SESSION_UNATTRIBUTED}), once; it stays after the session is attributed
 */
public record SessionAttribution(String sessionId, String agentId, String sessionState, String status, String source,
                                 String personSub, String personName, boolean areaExpert, List<String> expertAreas,
                                 List<String> areas, String by, Instant at, String reason,
                                 Instant recordedUnattributedAt) {

    public static final String TEST = "TEST";
    public static final String EXPERT = "EXPERT";
    public static final String UNATTRIBUTED = "UNATTRIBUTED";

    public static final String SOURCE_TEST_FLAG = "TEST_FLAG";
    public static final String SOURCE_PERSON = "PERSON";
    public static final String SOURCE_DECLARED = "DECLARED_AT_OPEN";
    public static final String SOURCE_ACTING_FOR = "ACTING_FOR";
    public static final String SOURCE_SPEAKER = "SPEAKER";

    public static final List<String> STATUSES = List.of(TEST, EXPERT, UNATTRIBUTED);

    public boolean unattributed() {
        return UNATTRIBUTED.equals(status);
    }

    /** As an agent may read it about its own session: the status and how it is known, never who or why. */
    public SessionAttribution forAgent() {
        return new SessionAttribution(sessionId, agentId, sessionState, status, source, null, null, areaExpert,
                List.of(), areas, null, at, null, recordedUnattributedAt);
    }
}
