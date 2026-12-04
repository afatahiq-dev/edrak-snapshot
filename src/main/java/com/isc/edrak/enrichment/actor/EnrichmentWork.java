package com.isc.edrak.enrichment.actor;

import java.util.List;
import java.util.UUID;

/**
 * What the actors do, and nothing about how: the port between the actor
 * system and the record. Every method blocks (JDBC, and for {@link #run} the
 * advisor's HTTP call), which is why each is only ever called from an actor
 * on a dispatcher meant for blocking — never from a request thread.
 */
public interface EnrichmentWork {

    /**
     * Runs one request to its end: PENDING → RUNNING, the advisor asked, the
     * answer read and proposed, ANSWERED or FAILED. A request no longer
     * PENDING is left alone. Records its own failures; throws only when the
     * record itself cannot be written.
     */
    void run(UUID requestId);

    /** A PENDING request that will never run (the queue was full): FAILED with this cause. */
    void reject(UUID requestId, String why);

    /**
     * Decides whether an experience version that was just proposed or
     * confirmed is asked about automatically, and records each request it
     * decides on: PENDING (returned, to be queued), REFUSED above the ceiling,
     * or FAILED past the hourly limit. Nothing for an external agent's version
     * (no Helix-on-Helix), and nothing twice for the same version and kind.
     *
     * @param window the hourly allowance, owned by the calling actor
     */
    List<UUID> admitAutomatic(UUID experienceId, long version, RateWindow window);

    /**
     * Decides whether a pain brought that is not on the list is weighed
     * automatically (ADR-053 amendment 2), under the ceiling and the pains'
     * own hourly allowance: PENDING (returned), REFUSED, or FAILED "automatic
     * limit reached" — which waits, and is asked again by
     * {@link #admitWaitingPainWeights}. Nothing for an external agent's pain,
     * nothing twice for one pain, and nothing for a pain worded like one of its
     * area weighed lately: none of those is recorded.
     *
     * @param window the pains' hourly allowance, owned by the calling actor
     */
    List<UUID> admitPainWeight(String painRef, long version, RateWindow window);

    /**
     * The same, on a basis (ADR-090): NEW (or null) as above; CONFIRMED when a person confirmed the pain, CATCHUP for a
     * confirmed pain never weighed with the world view, DEMAND:n when the people who met it grew to n. Each is asked at
     * most once per pain version.
     */
    default List<UUID> admitPainWeight(String painRef, long version, String basis, RateWindow window) {
        return basis == null || "NEW".equals(basis) ? admitPainWeight(painRef, version, window) : List.of();
    }

    /**
     * Decides whether the confirmed pains competing with {@code painRef} — for an experience it is felt in, else in its
     * area — are ranked by the advisor (PAIN_RANK, ADR-090), under the pains' allowance, once per cohort.
     */
    default List<UUID> admitPainRank(String painRef, RateWindow window) {
        return List.of();
    }

    /**
     * Decides whether Helix is asked to suggest the persona {@code personaCode} that held back the confirmation of
     * {@code painRef} (PERSONA_DEFINITION; the owner, 9 November 2026), under the ceiling and the personas' own hourly
     * allowance: PENDING (returned) or REFUSED. Nothing for a persona that is confirmed, unknown, or whose newest
     * version is Helix's own suggestion awaiting a decision; nothing twice for one persona version (a failed ask is
     * asked again after a day, a few times). Past the allowance nothing is recorded: the hourly catch-up asks again.
     *
     * @param window the personas' hourly allowance, owned by the calling actor
     */
    default List<UUID> admitPersonaDefinition(String personaCode, String painRef, long painVersion,
                                              RateWindow window) {
        return List.of();
    }

    /**
     * A pain Helix weighed real and core (ADR-103 amendment 2, P3): ask how experiences elsewhere that failed their
     * people the same way were repaired or replaced (REPAIRED_EXPERIENCES), once per pain version, under
     * {@code window}; the requests to run.
     */
    default List<UUID> admitRepairs(String painRef, long painVersion, RateWindow window) {
        return List.of();
    }

    /**
     * A REPAIRED_EXPERIENCES answer was filed ({@code repairsRef}, its ENR-): ask how its strongest case adapts here
     * (ADAPTATION), once per answer, under {@code window}.
     */
    default List<UUID> admitAdaptation(String repairsRef, RateWindow window) {
        return List.of();
    }

    /**
     * Asks again the weighings that waited for the allowance, oldest first, as
     * far as {@code window} has room: each a retry naming the one that waited,
     * PENDING (returned). One that a weighing since made needless — of the same
     * pain, or of one worded like it — is left as it is.
     *
     * @param window the pains' hourly allowance, owned by the calling actor
     */
    default List<UUID> admitWaitingPainWeights(RateWindow window) {
        return List.of();
    }

    /**
     * One kind EdrakQi asked about to fill a gap in a draft it composed (fix 4,
     * ADR-074): the request that answers it, whether it was asked just now or
     * already stood, and its status.
     *
     * @param requestId the request's row
     * @param publicId  its {@code ENR-}
     * @param kind      the enrichment kind's name
     * @param status    PENDING, RUNNING, ANSWERED, FAILED or REFUSED
     * @param admitted  true when it was recorded PENDING now, to be queued
     */
    record Asked(UUID requestId, String publicId, String kind, String status, boolean admitted) {
    }

    /**
     * Fills the gaps of a composed draft (fix 4, ADR-074): for each kind, in
     * order, the automatic request that stands for this experience version and
     * kind if one does — once per version and kind is the rule, so a draft
     * never asks twice what the automatic enrichment already asked — else a new
     * one, under the same ceiling and hourly allowance as every automatic
     * request: PENDING, REFUSED or FAILED. Nothing for an external agent's
     * version (no Helix-on-Helix).
     *
     * <p>Kinds travel by name so this port does not depend on the enrichment
     * package that implements it.
     *
     * @param window the hourly allowance, owned by the calling actor
     */
    default List<Asked> admitGaps(UUID experienceId, long version, List<String> kinds, RateWindow window) {
        return List.of();
    }

    /**
     * The manufacturing engine's ask (ADR-093): the FACET_DRAFT request that stands for this experience version and
     * facet set if one does — once per version and set is the rule — else a new one, under the same ceiling and hourly
     * allowance as every automatic request: PENDING, REFUSED or FAILED. Nothing for an external agent's version (no
     * Helix-on-Helix).
     *
     * @param facets           the facet codes to draft, and {@code outcome-metric} and {@code principles} when they
     *                         are wanted; sorted by the caller, as the set is the request's once-key
     * @param principleChoices ISC's confirmed principles to choose from, {@code {code, title}} each
     * @param window           the hourly allowance, owned by the calling actor
     */
    default List<Asked> admitFacetDraft(UUID experienceId, long version, List<String> facets,
                                        List<java.util.Map<String, String>> principleChoices, RateWindow window) {
        return List.of();
    }

    /**
     * Decides what EdrakQi asks Helix in the background of one conversation (ADR-053 amendment 3), and records each
     * request it decides on: the facets it presses for in the conversation, an experience matched in it, or — the
     * person having spoken often enough with no experience in focus — the conversation's area and purpose. Each takes
     * from {@code window} and, within it, from {@code background}; an ask either has no room for is not recorded (a
     * later look asks it). Above the ceiling it is recorded REFUSED, as every automatic request is.
     *
     * @param window     the hourly allowance, owned by the calling actor
     * @param background the background share of it, owned by the same actor; null when there is no share
     * @return the requests recorded PENDING, to be queued
     */
    default List<UUID> admitBackground(String sessionPublicId, RateWindow window, RateWindow background) {
        return List.of();
    }
}
