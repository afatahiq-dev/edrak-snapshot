package com.isc.edrak.session;

import com.isc.edrak.security.CallerIdentity;

import java.util.List;
import java.util.Map;

/**
 * What a profile seals with a session's transcript (BAIP-001 §5.2: "at close,
 * the map is attached to the session's record and sealed with the
 * transcript"; ADR-055).
 *
 * <p>A profile that holds more than the turns implements this. Its lines are
 * written into the transcript after the turns and before the trailer, so the
 * seal's sha256 covers them. They are never statements: nothing a quote can
 * bind to comes from here.
 */
public interface TranscriptAttachments {

    /**
     * Lines to seal inside the transcript of this session, in order; empty when
     * the profile holds nothing for it. May refuse the seal by throwing.
     */
    List<Map<String, Object>> attachmentsFor(String sessionPublicId);

    /** The seal happened: the transcript is the conversation source {@code sourcePublicId}. */
    void sealed(String sessionPublicId, String sourcePublicId, CallerIdentity by);
}
