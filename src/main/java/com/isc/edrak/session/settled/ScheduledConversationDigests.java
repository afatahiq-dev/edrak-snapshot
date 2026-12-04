package com.isc.edrak.session.settled;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The timer that builds the digests whose debounce has passed ({@link ConversationDigests}). Separate from the build,
 * as the unrecorded-words prompt's timer is, so a test calls the build itself without a timer racing it. The build
 * runs on the digests' own threads: the model may be asked, and the shared scheduler must not wait on one.
 */
@Component
@ConditionalOnExpression("${edrak.settled.enabled:true} and ${edrak.settled.scheduled:true}")
public class ScheduledConversationDigests {

    private final ConversationDigests digests;

    public ScheduledConversationDigests(ConversationDigests digests) {
        this.digests = digests;
    }

    @Scheduled(fixedDelayString = "${edrak.settled.tick:PT5S}", initialDelayString = "${edrak.settled.tick:PT5S}")
    void run() {
        digests.buildDue();
    }
}
