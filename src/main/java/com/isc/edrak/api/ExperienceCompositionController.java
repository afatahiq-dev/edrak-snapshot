package com.isc.edrak.api;

import com.isc.edrak.outcome.OutcomeCompositionService;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which experiences produce the outcome that this experience requires.
 *
 * <p>Nothing here is declared. The answer is computed from what the confirmed
 * assemblies already say their steps require and produce, resolved through the
 * outcome register — so a composition that stops being true stops being
 * reported, which a hand-drawn pointer between two experiences never does.
 *
 * <p>The reply lists every requirement, including the words no outcome could
 * be found for. That is deliberate: an answer about composition is only as
 * complete as the vocabulary it managed to place, and hiding the rest would
 * make a partial reading look like a whole one.
 */
@RestController
@RequestMapping("/api/v1/experiences")
public class ExperienceCompositionController {

    private final OutcomeCompositionService composition;

    public ExperienceCompositionController(OutcomeCompositionService composition) {
        this.composition = composition;
    }

    /**
     * An experience with no confirmed flow has no composition, and that is an
     * answer rather than an absence: it was returning 404, which reads as "no
     * such experience" to anyone who did not write it. Most experiences on a
     * young instance have no assembly yet, so the common case was an error.
     */
    @GetMapping("/{reference}/composition")
    public OutcomeCompositionService.CompositionReading composition(
            @PathVariable String reference) {
        return composition.readingIfAssembled(reference)
                .orElseGet(() -> new OutcomeCompositionService.CompositionReading(
                        reference, reference, null, 0, List.of()));
    }
}
