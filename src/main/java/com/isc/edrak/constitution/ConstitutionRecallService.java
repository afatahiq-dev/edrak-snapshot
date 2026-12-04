package com.isc.edrak.constitution;

import com.isc.edrak.common.Classification;
import com.isc.edrak.semantic.EmbeddingModel;
import com.isc.edrak.semantic.SemanticIndex;
import com.isc.edrak.semantic.SemanticSearchFilter;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The principles that bear on what is being discussed.
 *
 * <p>The Constitution used to be reachable two ways: fetch all of it, or wait
 * for a critique to judge a finished design. Carrying all of it costs its
 * tokens on every call — and ISC's own model caches nothing, so that is paid
 * every time — while a conversation about a merchant waiting two weeks for a
 * card needs three of the nineteen, not all of them.
 *
 * <p>So the confirmed principles are in the semantic index, and this asks
 * which of them a sentence is about. It is guidance, never a verdict: what a
 * design must satisfy is decided mechanically by the checks, which read every
 * confirmed principle and cannot be steered by a similarity score. Nothing
 * here can excuse a principle from applying, and nothing here can invent one.
 */
@Service
public class ConstitutionRecallService {

    private static final Logger log = LoggerFactory.getLogger(ConstitutionRecallService.class);

    private final ConstitutionService constitution;
    private final SemanticIndex index;
    private final EmbeddingModel embeddingModel;
    private final Clock clock;

    public ConstitutionRecallService(ConstitutionService constitution, SemanticIndex index,
                                     EmbeddingModel embeddingModel, Clock clock) {
        this.constitution = constitution;
        this.index = index;
        this.embeddingModel = embeddingModel;
        this.clock = clock;
    }

    /** One principle, as much of it as a designer needs while drawing. */
    public record Bearing(String code, String title, String normativeTest, double closeness) {
    }

    /**
     * The principles closest in meaning to what was said.
     *
     * <p>Returns nothing rather than guessing when the index cannot answer: a
     * conversation that loses its semantic guidance still has the whole
     * Constitution named in its prompt and every check still runs, so the
     * failure costs relevance and never correctness.
     *
     * @param about what the person or the conversation is talking about
     * @param most  how many to bring back; a handful, not the shelf
     */
    @Transactional(readOnly = true)
    public List<Bearing> bearingOn(String about, int most, CallerIdentity caller) {
        if (about == null || about.isBlank() || most <= 0) {
            return List.of();
        }
        try {
            var filter = new SemanticSearchFilter(null, Classification.INTERNAL, List.of(),
                    LocalDate.ofInstant(clock.instant(), java.time.ZoneOffset.UTC)).forPrinciples();
            var found = index.search(embeddingModel.embedQuery(about), filter, most);
            if (found.isEmpty()) {
                return List.of();
            }
            // The index says which; the register says what. A principle's words
            // come from canonical truth, never from the copy in the vector.
            var byPublicId = constitution.confirmedPrinciples().stream()
                    .collect(java.util.stream.Collectors.toMap(
                            version -> version.getPrinciple().getPublicId(), version -> version, (a, b) -> a));
            var out = new ArrayList<Bearing>();
            for (var candidate : found) {
                var version = byPublicId.get(candidate.canonicalPublicId());
                if (version == null) {
                    // Indexed but no longer confirmed: the standard was retired
                    // and the projection has not caught up. Not guidance.
                    continue;
                }
                out.add(new Bearing(version.getPrinciple().getCode(), version.getTitle(),
                        version.getNormativeTest(), candidate.score()));
            }
            return List.copyOf(out);
        } catch (RuntimeException unavailable) {
            log.debug("The Constitution could not be searched: {}", unavailable.getMessage());
            return List.of();
        }
    }
}
