package com.isc.edrak.learning;

import com.isc.edrak.episode.Episode;
import com.isc.edrak.episode.EpisodeRepository;
import com.isc.edrak.episode.EpisodeStatus;
import com.isc.edrak.episode.OutcomeMeasurement;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/**
 * What the episodes of one assembly version add up to (section 24: "Edrak
 * proposes learning linked to the exact assembly version").
 *
 * <p>This is the part of M10 that most needs restraint. Edrak has runtime
 * evidence and could be made to draw conclusions from it, and almost every
 * conclusion worth drawing is causal — people abandoned this step *because* the
 * register was slow. Nothing here can know that.
 *
 * <p>So the aggregator states only what it counted, and states it as an
 * observation rather than a claim: how many episodes, how they ended, where
 * they stopped, which metrics missed their stated targets. The inference is
 * left to whoever proposes the learning, and the observation travels with it so
 * a validator can see the gap between what was measured and what was concluded.
 *
 * <p>It offers a signal only when there is enough evidence to be worth someone's
 * attention. Two abandoned runs are an anecdote; presenting them as a finding
 * would teach people that Edrak's signals are noise.
 */
@Service
public class EvidenceAggregator {

    /**
     * Below this, the aggregator says nothing. Small enough that a real
     * pattern surfaces early, large enough that one bad afternoon does not
     * become an enterprise learning.
     */
    static final int MINIMUM_EPISODES = 5;

    /**
     * A rate at or above this is worth putting in front of someone. Not a
     * statistical threshold and not presented as one — it is the point at which
     * a human should look.
     */
    private static final BigDecimal NOTABLE_RATE = new BigDecimal("0.30");

    private final EpisodeRepository episodeRepository;

    public EvidenceAggregator(EpisodeRepository episodeRepository) {
        this.episodeRepository = episodeRepository;
    }

    /**
     * Summarises the evidence for one assembly version.
     *
     * <p>Scoped to one version because pooling episodes across compositions
     * produces a signal about nothing in particular: the whole value of section
     * 22's "exact experience/assembly version" is that the evidence and the
     * thing it is evidence about stay attached.
     */
    @Transactional(readOnly = true)
    public EvidenceSummary summarise(UUID assemblyVersionId) {
        var episodes = episodeRepository
                .findByAssemblyVersionIdOrderByStartedAtAsc(assemblyVersionId);
        if (episodes.size() < MINIMUM_EPISODES) {
            return EvidenceSummary.insufficient(episodes.size(), MINIMUM_EPISODES);
        }

        var byStatus = new LinkedHashMap<EpisodeStatus, Integer>();
        var byTerminalStep = new LinkedHashMap<String, Integer>();
        for (var episode : episodes) {
            byStatus.merge(episode.getStatus(), 1, Integer::sum);
            if (!episode.getStatus().isSuccess() && episode.getTerminalStep() != null) {
                byTerminalStep.merge(episode.getTerminalStep(), 1, Integer::sum);
            }
        }

        var total = BigDecimal.valueOf(episodes.size());
        var abandoned = BigDecimal.valueOf(byStatus.getOrDefault(EpisodeStatus.ABANDONED, 0));
        var failed = BigDecimal.valueOf(byStatus.getOrDefault(EpisodeStatus.FAILED, 0));
        var succeeded = BigDecimal.valueOf(byStatus.getOrDefault(EpisodeStatus.SUCCEEDED, 0));

        var signals = new ArrayList<String>();
        var abandonmentRate = abandoned.divide(total, 4, RoundingMode.HALF_UP);
        if (abandonmentRate.compareTo(NOTABLE_RATE) >= 0) {
            var worst = worstStep(byTerminalStep);
            signals.add(worst == null
                    ? "%s of %s observed runs were abandoned."
                            .formatted(abandoned, total)
                    : ("%s of %s observed runs were abandoned; %d of those stopped at step "
                            + "'%s'.").formatted(abandoned, total,
                                    byTerminalStep.get(worst), worst));
        }
        var failureRate = failed.divide(total, 4, RoundingMode.HALF_UP);
        if (failureRate.compareTo(NOTABLE_RATE) >= 0) {
            signals.add("%s of %s observed runs failed.".formatted(failed, total));
        }

        var metrics = summariseMetrics(episodes, signals);

        return new EvidenceSummary(
                true, null,
                episodes.size(),
                succeeded.intValue(),
                byStatus.getOrDefault(EpisodeStatus.FAILED, 0),
                byStatus.getOrDefault(EpisodeStatus.ABANDONED, 0),
                byStatus.getOrDefault(EpisodeStatus.PARTIAL, 0),
                abandonmentRate,
                byTerminalStep,
                metrics,
                signals,
                episodes.stream().map(Episode::getPublicId).toList());
    }

    /**
     * Per-metric means, and whether the mean met the stated target.
     *
     * <p>A mean, not a distribution: the aggregator's job is to say something
     * checkable and let a person look further, and a mean with the episode
     * count beside it is honest about how much it rests on.
     */
    private List<MetricSummary> summariseMetrics(List<Episode> episodes, List<String> signals) {
        var sums = new LinkedHashMap<String, BigDecimal>();
        var counts = new LinkedHashMap<String, Integer>();
        var missed = new LinkedHashMap<String, Integer>();
        var units = new LinkedHashMap<String, String>();
        var targets = new LinkedHashMap<String, BigDecimal>();

        // Which definition versions each metric was judged against. A mean is
        // a statement about one standard; pooling runs measured against two
        // different targets produces a pass rate about nothing, and before CC-3
        // there was no way to even detect that it had happened.
        var definitionVersions = new LinkedHashMap<String, java.util.SortedSet<Long>>();

        for (var episode : episodes) {
            for (var measurement : episode.getMeasurements()) {
                var code = measurement.getMetricCode();
                sums.merge(code, measurement.getValue(), BigDecimal::add);
                counts.merge(code, 1, Integer::sum);
                units.putIfAbsent(code, measurement.getUnit());
                definitionVersions
                        .computeIfAbsent(code, key -> new java.util.TreeSet<>())
                        .add(measurement.getOutcomeDefinitionVersion());
                if (measurement.getTargetValue() != null) {
                    targets.putIfAbsent(code, measurement.getTargetValue());
                }
                measurement.meetsTarget().ifPresent(met -> {
                    if (!met) {
                        missed.merge(code, 1, Integer::sum);
                    }
                });
            }
        }

        var summaries = new ArrayList<MetricSummary>();
        for (var entry : sums.entrySet()) {
            var code = entry.getKey();
            var count = counts.get(code);
            var mean = entry.getValue().divide(BigDecimal.valueOf(count), 4, RoundingMode.HALF_UP);
            var missedCount = missed.getOrDefault(code, 0);
            var versions = definitionVersions.getOrDefault(code, new java.util.TreeSet<>());
            summaries.add(new MetricSummary(code, count, mean, units.get(code),
                    targets.get(code), missedCount, List.copyOf(versions)));

            if (versions.size() > 1) {
                signals.add(("Metric '%s' was judged against %d different definitions of itself "
                        + "(versions %s). The mean below pools measurements taken under "
                        + "different targets or units, so treat it as a prompt to look, not as "
                        + "a finding.")
                        .formatted(code, versions.size(), versions));
            }

            if (missedCount > 0 && missedCount * 2 >= count) {
                signals.add(("Metric '%s' missed its target in %d of %d measured runs "
                        + "(mean %s%s).").formatted(code, missedCount, count, mean,
                                units.get(code) == null ? "" : " " + units.get(code)));
            }
        }
        return summaries;
    }

    private static String worstStep(java.util.Map<String, Integer> byTerminalStep) {
        return byTerminalStep.entrySet().stream()
                .max(java.util.Map.Entry.comparingByValue())
                .map(java.util.Map.Entry::getKey)
                .orElse(null);
    }

    /**
     * What was counted, and nothing beyond it.
     *
     * @param sufficient whether there was enough evidence to say anything
     * @param signals    observations worth a person's attention, each stated as
     *                   a count rather than a cause
     * @param episodeRefs the evidence, so a learning drawn from this cites it
     */
    public record EvidenceSummary(
            boolean sufficient,
            String insufficientReason,
            int episodes,
            int succeeded,
            int failed,
            int abandoned,
            int partial,
            BigDecimal abandonmentRate,
            java.util.Map<String, Integer> terminalSteps,
            List<MetricSummary> metrics,
            List<String> signals,
            List<String> episodeRefs) {

        static EvidenceSummary insufficient(int found, int needed) {
            return new EvidenceSummary(false,
                    ("%d episode(s) recorded against this assembly version; %d are needed "
                            + "before a signal is worth acting on. Two abandoned runs are an "
                            + "anecdote.").formatted(found, needed),
                    found, 0, 0, 0, 0, BigDecimal.ZERO, java.util.Map.of(), List.of(),
                    List.of(), List.of());
        }

        /** Whether there is anything here a person should look at. */
        public boolean hasSignal() {
            return sufficient && !signals.isEmpty();
        }
    }

    /** @param missedTarget runs where this metric did not meet its stated target */
    /**
     * @param definitionVersions which versions of the metric's definition these
     *                           measurements were judged against. More than one
     *                           means the mean pools runs held to different
     *                           standards, which the summary says out loud
     *                           rather than averaging away.
     */
    public record MetricSummary(String metricCode, int measurements, BigDecimal mean,
                                String unit, BigDecimal target, int missedTarget,
                                List<Long> definitionVersions) {
    }
}
