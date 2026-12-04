package com.isc.edrak.session;

import java.util.List;

/**
 * A relationship has just begun — published after the opening transaction
 * commits, not during it.
 *
 * <p>The distinction is the whole reason this type exists. Anything that wants
 * to speak into a session as it opens has to wait for the session to be
 * readable: {@code InterventionService.raise} runs {@code REQUIRES_NEW}, so a
 * caller inside the opening transaction asks a second transaction about a row
 * that transaction cannot see yet, and gets {@code SessionNotFoundException}
 * for its trouble. A listener on {@code AFTER_COMMIT} sees a session that
 * exists.
 *
 * <p>Carries what a listener needs rather than an entity, so a listener does
 * not re-read the row it was told about.
 */
public record AgentSessionOpened(String sessionPublicId, String agentId, AgentClass agentClass,
                                 List<String> domainScope) {
}
