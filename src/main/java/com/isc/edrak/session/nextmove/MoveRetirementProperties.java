package com.isc.edrak.session.nextmove;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Instant;

/**
 * The loop ends on a recorded outcome, not by rotation (Architecture's implementation audit, 2 November 2026, item 6
 * part B; {@link MoveRetirement}). Each max-shows is how many delivered {@code EDRAKQI_TURN} agendas of one
 * conversation may carry the same move before it retires for the rest of it; 0 sets no cap for that kind (it still
 * retires on its outcome).
 *
 * @param enabled                       on unless set false ({@code EDRAK_SESSION_MOVES_RETIRE_ENABLED}); off, the
 *                                      moves rotate as before and nothing is retired or recorded
 * @param helixSuggestsMaxShows         one Helix suggestion (SUG-), default 3; also one INVESTIGATE (ADR-100 part A)
 * @param helixEnrichmentMaxShows       all the suggestions of one enrichment request (ENR-) together, default 3:
 *                                      SES-00001231 rotated through SUG-00001674..1679 for an hour
 * @param proposeExperienceMaxShows     one PROPOSE_EXPERIENCE object (a pain, or Helix's SUG-), default 3
 * @param recogniseSimilarPainMaxShows  one RECOGNISE_SIMILAR_PAIN pain, default 3
 * @param landscapeMaxShows             one LANDSCAPE gap, default 3
 * @param resolveContradictionMaxShows  one RESOLVE_CONTRADICTION (its first turn), default 3
 * @param fillFacetMaxShows             one FILL_FACET (experience and facet), default 0: ADR-088's facet-rounds
 *                                      already bound the insistence
 * @param countFrom                     the first moment whose delivered agendas count as shows
 *                                      ({@code edrak.session.moves.retire.count-from}, an ISO instant); unset, the
 *                                      moment retirement was installed on this database — when the migration that
 *                                      created {@code move_retirement} ran — or, failing that, the application's
 *                                      start. A long-lived conversation's history before it never counts, so the
 *                                      first deploy does not retire at once every move that stood in three past
 *                                      agendas
 * @param maxSessions                   how many conversations' tallies are kept in memory, least recently used
 *                                      dropped first; default 10,000. A dropped tally is rebuilt from the record on
 *                                      its next sync
 * @param judgeAlternativesMaxShows     one JUDGE_ALTERNATIVES (ADR-100 part C; its first DAL-), default 3: an ask of
 *                                      the expert like the others; it also leaves once a person chooses, since the
 *                                      experience is then no longer waiting
 */
@ConfigurationProperties(prefix = "edrak.session.moves.retire")
public record MoveRetirementProperties(Boolean enabled, Integer helixSuggestsMaxShows, Integer helixEnrichmentMaxShows,
                                       Integer proposeExperienceMaxShows, Integer recogniseSimilarPainMaxShows,
                                       Integer landscapeMaxShows, Integer resolveContradictionMaxShows,
                                       Integer fillFacetMaxShows, Instant countFrom, Integer maxSessions,
                                       Integer judgeAlternativesMaxShows) {

    public static final int DEFAULT_MAX_SHOWS = 3;
    public static final int DEFAULT_MAX_SESSIONS = 10_000;

    @ConstructorBinding
    public MoveRetirementProperties {
        enabled = enabled == null || enabled;
        helixSuggestsMaxShows = orDefault(helixSuggestsMaxShows, DEFAULT_MAX_SHOWS);
        helixEnrichmentMaxShows = orDefault(helixEnrichmentMaxShows, DEFAULT_MAX_SHOWS);
        proposeExperienceMaxShows = orDefault(proposeExperienceMaxShows, DEFAULT_MAX_SHOWS);
        recogniseSimilarPainMaxShows = orDefault(recogniseSimilarPainMaxShows, DEFAULT_MAX_SHOWS);
        landscapeMaxShows = orDefault(landscapeMaxShows, DEFAULT_MAX_SHOWS);
        resolveContradictionMaxShows = orDefault(resolveContradictionMaxShows, DEFAULT_MAX_SHOWS);
        fillFacetMaxShows = orDefault(fillFacetMaxShows, 0);
        judgeAlternativesMaxShows = orDefault(judgeAlternativesMaxShows, DEFAULT_MAX_SHOWS);
        maxSessions = maxSessions == null || maxSessions < 1 ? DEFAULT_MAX_SESSIONS : maxSessions;
    }

    /** All defaults, on or off. */
    public MoveRetirementProperties(boolean enabled) {
        this(enabled, null, null, null, null, null, null, null);
    }

    /** The caps given, counting from when retirement was installed, the tallies bounded by default. */
    public MoveRetirementProperties(Boolean enabled, Integer helixSuggestsMaxShows, Integer helixEnrichmentMaxShows,
                                    Integer proposeExperienceMaxShows, Integer recogniseSimilarPainMaxShows,
                                    Integer landscapeMaxShows, Integer resolveContradictionMaxShows,
                                    Integer fillFacetMaxShows) {
        this(enabled, helixSuggestsMaxShows, helixEnrichmentMaxShows, proposeExperienceMaxShows,
                recogniseSimilarPainMaxShows, landscapeMaxShows, resolveContradictionMaxShows, fillFacetMaxShows, null,
                null, null);
    }

    /** The same caps, counting from {@code from} and keeping at most {@code sessions} tallies. */
    public MoveRetirementProperties with(Instant from, Integer sessions) {
        return new MoveRetirementProperties(enabled, helixSuggestsMaxShows, helixEnrichmentMaxShows,
                proposeExperienceMaxShows, recogniseSimilarPainMaxShows, landscapeMaxShows,
                resolveContradictionMaxShows, fillFacetMaxShows, from, sessions, judgeAlternativesMaxShows);
    }

    /** How many delivered agendas a move of this kind may stand in; 0 when uncapped or not a kind that retires. */
    int maxShows(String kind) {
        return switch (kind) {
            // ADR-100 part A: Helix's challenge put to the expert is a Helix suggestion's move, with its cap.
            case SyncNextMove.HELIX_SUGGESTS, SyncNextMove.INVESTIGATE -> helixSuggestsMaxShows;
            case SyncNextMove.PROPOSE_EXPERIENCE -> proposeExperienceMaxShows;
            case SyncNextMove.RECOGNISE_SIMILAR_PAIN, SyncNextMove.RESOLVED_ELSEWHERE, SyncNextMove.STRENGTHEN_PAIN,
                 SyncNextMove.CONFIRM_PERSONA ->
                    recogniseSimilarPainMaxShows;
            case SyncNextMove.LANDSCAPE -> landscapeMaxShows;
            case SyncNextMove.RESOLVE_CONTRADICTION -> resolveContradictionMaxShows;
            case SyncNextMove.FILL_FACET -> fillFacetMaxShows;
            case SyncNextMove.JUDGE_ALTERNATIVES -> judgeAlternativesMaxShows;
            default -> 0;
        };
    }

    private static int orDefault(Integer given, int fallback) {
        return given == null || given < 0 ? fallback : given;
    }
}
