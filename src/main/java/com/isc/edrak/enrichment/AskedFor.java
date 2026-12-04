package com.isc.edrak.enrichment;

import com.isc.edrak.security.CallerIdentity;

import java.util.function.Supplier;

/**
 * What an advisor is being asked for, for the duration of the asking: the
 * {@code ENR-} request, its kind, and whose request it is.
 *
 * <p>Only the wire reads it. {@link HelixAdvisorClient} records each exchange
 * with Helix (ADR-073, Track H) and needs to name it — which enrichment, which
 * kind — but {@link ExternalAdvisor#ask} takes a title and a message, and
 * widening that port would change every fake advisor in the tests for the sake
 * of a log of the call. So the worker binds this around the call, the way
 * {@link com.isc.edrak.session.OriginSession} binds a session around an act,
 * and an advisor that does not look is exactly as it was.
 *
 * <p>Absence is allowed: an ask with nothing bound is still recorded, named
 * from its title.
 */
public final class AskedFor {

    private static final ThreadLocal<About> CURRENT = new ThreadLocal<>();

    private AskedFor() {
    }

    /**
     * @param enrichmentRef the {@code ENR-} request
     * @param kind          the enrichment kind, e.g. {@code SIMILAR_EXPERIENCES}
     * @param onBehalfOf    whose request it is: the person who asked, or the automatic agent
     */
    public record About(String enrichmentRef, String kind, CallerIdentity onBehalfOf) {
    }

    /** What the current ask is for, or null when nothing is bound. */
    public static About current() {
        return CURRENT.get();
    }

    /** Runs {@code work} with {@code about} bound, restoring whatever was bound before. */
    public static <T> T in(About about, Supplier<T> work) {
        var previous = CURRENT.get();
        CURRENT.set(about);
        try {
            return work.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }
}
