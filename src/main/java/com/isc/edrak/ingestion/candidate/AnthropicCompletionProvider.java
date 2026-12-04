package com.isc.edrak.ingestion.candidate;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonValue;
import com.anthropic.errors.AnthropicException;
import com.anthropic.models.messages.JsonOutputFormat;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;

import java.util.Locale;
import java.util.Map;

/**
 * Claude, through the official SDK, answering under structured output.
 *
 * <p>The schema goes to the API as {@code output_config.format}, so the
 * answer is constrained to the contract's shape at decoding time rather than
 * asked for and hoped for. Effort is fixed by configuration and named in the
 * candidate's roster entry. No sampling temperature is sent: the current
 * models refuse the parameter, and the determinism the protocol asks for is
 * the fixed prompt, the fixed schema and the fixed effort. Adaptive thinking
 * is left at the model's default, the one setting the roster records as such.
 *
 * <p>A response cut at {@code max_tokens} or ended by a refusal is refused
 * here: a truncated JSON document is not the candidate's answer, and parsing
 * what survived would silently score a partial reading.
 */
public class AnthropicCompletionProvider implements CompletionProvider {

    private final AnthropicClient client;
    private final ExtractorProperties.Anthropic settings;

    public AnthropicCompletionProvider(AnthropicClient client, ExtractorProperties.Anthropic settings) {
        this.client = client;
        this.settings = settings;
    }

    @Override
    public String name() {
        return "anthropic";
    }

    @Override
    public String model() {
        return settings.model();
    }

    @Override
    public String complete(String system, String user, String schemaName, Map<String, Object> schema) {
        var schemaBuilder = JsonOutputFormat.Schema.builder();
        schema.forEach((key, value) -> schemaBuilder.putAdditionalProperty(key, JsonValue.from(value)));
        var params = MessageCreateParams.builder()
                .model(settings.model())
                .maxTokens(settings.maxTokens())
                .outputConfig(OutputConfig.builder()
                        .effort(OutputConfig.Effort.of(settings.effort().toLowerCase(Locale.ROOT)))
                        .format(JsonOutputFormat.builder().schema(schemaBuilder.build()).build())
                        .build())
                .system(system)
                .addUserMessage(user)
                .build();
        try {
            var response = client.messages().create(params);
            var stop = response.stopReason().orElse(StopReason.END_TURN);
            if (stop.equals(StopReason.MAX_TOKENS)) {
                throw new CandidateResponseException("The model's answer reached the output ceiling of "
                        + settings.maxTokens() + " tokens and was cut short; it is not accepted as an answer.");
            }
            if (stop.equals(StopReason.REFUSAL)) {
                throw new CandidateResponseException("The model declined to read the document: "
                        + response.stopDetails().map(d -> d.category() + ": " + d.explanation())
                        .orElse("no reason given"));
            }
            var text = new StringBuilder();
            response.content().forEach(block -> block.text().ifPresent(t -> text.append(t.text())));
            return text.toString();
        } catch (AnthropicException failure) {
            throw new CandidateCallException("The Anthropic call failed: " + failure.getMessage(), failure);
        }
    }
}
