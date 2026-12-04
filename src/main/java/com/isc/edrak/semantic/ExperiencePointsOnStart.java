package com.isc.edrak.semantic;

import com.isc.edrak.experience.Experience;
import com.isc.edrak.experience.ExperienceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Once the process is ready, brings every experience's points up to the
 * current {@link ExperienceSemanticDocument}. An experience whose projection
 * record already matches its version, hash, profile and representation is
 * left alone without an embedding call; one recorded under an older
 * representation is re-embedded. Without this, a new representation would
 * reach only the experiences that changed after it, and the index would mix
 * two meanings of the same field until an administrator's full rebuild.
 */
@Component
@ConditionalOnProperty(prefix = "edrak.semantic", name = "reproject-experiences-on-start", havingValue = "true",
        matchIfMissing = true)
class ExperiencePointsOnStart {

    private static final Logger log = LoggerFactory.getLogger(ExperiencePointsOnStart.class);

    private final ExperienceRepository experiences;
    private final SemanticProjector projector;

    ExperiencePointsOnStart(ExperienceRepository experiences, SemanticProjector projector) {
        this.experiences = experiences;
        this.projector = projector;
    }

    @EventListener(ApplicationReadyEvent.class)
    void reproject() {
        var changed = 0;
        var failed = 0;
        for (var id : experiences.findAll().stream().map(Experience::getId).toList()) {
            try {
                if (projector.projectExperience(id)) {
                    changed++;
                }
            } catch (RuntimeException failure) {
                failed++;
                log.warn("Experience {} was not re-projected: {}", id, failure.getMessage());
            }
        }
        log.info("Experience points brought to {}: {} projections touched, {} failed.",
                ExperienceSemanticDocument.VERSION, changed, failed);
    }
}
