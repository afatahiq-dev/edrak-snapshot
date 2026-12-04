package com.isc.edrak.session.intervention;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The timer that looks at the sessions whose debounce has passed ({@link UnrecordedWordsPrompt}). Separate from the
 * look, as the wind-down's timer is, so a test calls the look itself without a timer racing it. The look runs on the
 * prompt's own threads: the finder may ask a model, and the shared scheduler must not wait on one.
 */
@Component
@ConditionalOnExpression("${edrak.unrecorded-words.enabled:true} and ${edrak.unrecorded-words.prompt.enabled:true}")
public class ScheduledUnrecordedWordsPrompt {

    private final UnrecordedWordsPrompt prompt;

    public ScheduledUnrecordedWordsPrompt(UnrecordedWordsPrompt prompt) {
        this.prompt = prompt;
    }

    @Scheduled(fixedDelayString = "${edrak.unrecorded-words.prompt.tick:PT5S}",
            initialDelayString = "${edrak.unrecorded-words.prompt.tick:PT5S}")
    void run() {
        prompt.lookAtDue();
    }
}
