package com.isc.edrak.directed;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * One line on the utterance stream (BAIP-001 §9.1, §9.3): an utterance,
 * partial or final, or one of the agent's events.
 *
 * <table>
 *   <tr><th>type</th><th>carries</th></tr>
 *   <tr><td>{@code utterance}</td><td>{@code final}, {@code speaker} EXPERT | AGENT, {@code speakerFunction},
 *       {@code language}, {@code spokenAt}, {@code turnRef}, {@code text}; an agent's names the
 *       {@code directive} it voices; {@code classification} when the agent marks the turn</td></tr>
 *   <tr><td>{@code barge_in}</td><td>the expert interrupted; the directive in force is dropped</td></tr>
 *   <tr><td>{@code directive_ack}</td><td>{@code directive}</td></tr>
 *   <tr><td>{@code directive_declined}</td><td>{@code directive}, {@code reason} from the closed list of §7.3</td></tr>
 *   <tr><td>{@code constitution_conflict}</td><td>{@code reason}: an operator instruction declined (EOC-001 art. 2)</td></tr>
 *   <tr><td>{@code expert_stop}</td><td>the explicit stop signal from the agent's UI (§8.3)</td></tr>
 *   <tr><td>{@code consent_withdrawn}</td><td>the explicit withdrawal signal (§12.4)</td></tr>
 *   <tr><td>{@code media_gap}</td><td>{@code seconds}: the audio dropped</td></tr>
 * </table>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record UtteranceLine(String type,
                            @JsonProperty("final") Boolean isFinal,
                            String speaker,
                            String speakerFunction,
                            String language,
                            String spokenAt,
                            String turnRef,
                            String text,
                            String directive,
                            String reason,
                            Integer seconds,
                            String classification) {

    public static final String UTTERANCE = "utterance";
    public static final String BARGE_IN = "barge_in";
    public static final String DIRECTIVE_ACK = "directive_ack";
    public static final String DIRECTIVE_DECLINED = "directive_declined";
    public static final String CONSTITUTION_CONFLICT = "constitution_conflict";
    public static final String EXPERT_STOP = "expert_stop";
    public static final String CONSENT_WITHDRAWN = "consent_withdrawn";
    public static final String MEDIA_GAP = "media_gap";

    public boolean finalUtterance() {
        return Boolean.TRUE.equals(isFinal);
    }
}
