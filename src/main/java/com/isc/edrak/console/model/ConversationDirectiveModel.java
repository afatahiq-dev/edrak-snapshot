package com.isc.edrak.console.model;

import com.anthropic.models.messages.MessageParam;
import com.isc.edrak.directed.DirectiveModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Consumer;

/**
 * The directed session's {@link DirectiveModel}, served by the conversation's
 * model (ADR-045, ADR-047, ADR-056): whichever provider and model a person chose
 * for the console chat writes directives too, through the same adapters, with
 * their streaming. Not configured when the chat has no model or no credential.
 */
@Component
public class ConversationDirectiveModel implements DirectiveModel {

    private final ObjectProvider<ConversationModel> models;

    public ConversationDirectiveModel(ObjectProvider<ConversationModel> models) {
        this.models = models;
    }

    @Override
    public String provider() {
        var m = models.getIfAvailable();
        return m == null ? "none" : m.provider();
    }

    @Override
    public String modelName() {
        var m = models.getIfAvailable();
        return m == null ? "none" : m.modelName();
    }

    @Override
    public boolean configured() {
        var m = models.getIfAvailable();
        return m != null && m.configured();
    }

    @Override
    public String write(String system, String user, int maxTokens, Consumer<String> pieces) {
        var model = models.getIfAvailable();
        if (model == null) {
            throw new IllegalStateException("no conversation model is configured");
        }
        var streamed = new StringBuilder();
        var answer = model.complete(new ConversationModel.Request(system,
                List.of(MessageParam.builder().role(MessageParam.Role.USER).content(user).build()), List.of(),
                maxTokens, "low", false), event -> {
            if ("delta".equals(event.type()) && event.data().get("text") instanceof String text) {
                streamed.append(text);
                pieces.accept(text);
            }
        });
        var text = answer == null ? "" : ConversationModelText.of(answer);
        return text.isBlank() ? streamed.toString() : text;
    }
}
