package com.isc.edrak.session.delivery;

/** One way of reaching a connected agent. Returns true only when the event left the process on that channel. */
public interface DeliverySink {

    String channel();

    boolean send(EdrakEvent event);

    /** A keep-alive; false when the sink is gone. */
    default boolean heartbeat() {
        return true;
    }

    /**
     * Whether a successful send on this sink discharges the event.
     *
     * <p>True for every channel that reaches the agent, which is what delivery
     * means: the actor holds an event pending until some channel takes it. An
     * <em>observer</em> — a human watching the conversation from the console —
     * is not a channel to the agent and must answer false, or watching would
     * discharge delivery on the agent's behalf and the agent would never
     * receive what a validator happened to be looking at. Added 4 October 2026,
     * when the console was about to be pointed at the agent's own stream.
     */
    default boolean counts() {
        return true;
    }
}
