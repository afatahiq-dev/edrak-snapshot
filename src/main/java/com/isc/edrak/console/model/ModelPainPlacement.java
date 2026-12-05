package com.isc.edrak.console.model;

import com.anthropic.models.messages.MessageParam;
import com.isc.edrak.composition.PainPlacement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * The placement asked of EdrakQi's configured model (ADR-107, A): one plain request, no tools, the steps and the
 * pains as data. The composer holds the answer to what was offered before anything is kept
 * ({@link PainPlacement#held}). It lives with the console's models and implements the port the composer owns.
 */
@Component
public class ModelPainPlacement implements PainPlacement {

    private static final Logger log = LoggerFactory.getLogger(ModelPainPlacement.class);

    public static final String SYSTEM = """
            You place pains on the steps of a journey that is designed to remove them.
            You are given the journey's steps (id, who acts, what they do, what they bring about) and the pains,
            each with its reference and the words it was said in.
            For each step that removes one or more of the pains, say which, and how: one or two sentences on what
            changes for the person and why the pain no longer arises, in the language the pain was said in.
            Use only the step ids and pain references given. Leave a pain out when no step removes it; do not
            stretch a step to cover it. A step may remove several pains; a pain may be removed by one step only.
            Answer with JSON only, an array: [{"step": "<id>", "pains": ["PAIN-…"], "how": "…"}].""";

    private final ObjectProvider<ConversationModel> model;
    private final ObjectMapper json;
    private com.isc.edrak.console.OutboundChatCeiling ceiling;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void ceiling(com.isc.edrak.console.OutboundChatCeiling ceiling) {
        this.ceiling = ceiling;
    }

    public ModelPainPlacement(ObjectProvider<ConversationModel> model, ObjectMapper json) {
        this.model = model;
        this.json = json;
    }

    @Override
    public boolean available() {
        var client = model.getIfAvailable();
        return client != null && client.configured();
    }

    /**
     * Pains above the conversation model's ceiling are not sent to it when it runs outside ISC (F-014): nothing is
     * placed, and the composition says no step was found to remove them, as it does when no model answers.
     * Unclassified is not "public": under a ceiling it is not sent either.
     */
    @Override
    public List<Placed> place(String experienceName, List<StepView> steps, List<PainView> pains,
                              com.isc.edrak.common.Classification classification) {
        var held = ceiling == null ? null : ceiling.now();
        if (held != null && (classification == null || !held.isAtLeastAsSensitiveAs(classification))) {
            log.info("Pains of {} ({}) were not sent to the conversation model to be placed: it runs outside ISC and its "
                    + "ceiling is {}", experienceName, classification, held);
            return List.of();
        }
        return place(experienceName, steps, pains);
    }

    @Override
    public List<Placed> place(String experienceName, List<StepView> steps, List<PainView> pains) {
        if (steps.isEmpty() || pains.isEmpty() || !available()) {
            return List.of();
        }
        try {
            var data = new LinkedHashMap<String, Object>();
            data.put("experience", experienceName);
            data.put("steps", steps);
            data.put("pains", pains);
            var message = model.getObject().complete(new ConversationModel.Request(SYSTEM,
                    List.of(MessageParam.builder().role(MessageParam.Role.USER)
                            .content(json.writeValueAsString(data)).build()),
                    List.of(), 4_000, "low", false), e -> { });
            var text = new StringBuilder();
            message.content().forEach(b -> b.text().ifPresent(t -> text.append(t.text())));
            return PainPlacement.held(parse(text.toString()), steps, pains);
        } catch (RuntimeException failure) {
            log.warn("Pains were not placed on the steps of {}: {}", experienceName, failure.getMessage());
            return List.of();
        }
    }

    private List<Placed> parse(String answer) {
        var start = answer.indexOf('[');
        var end = answer.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return List.of();
        }
        JsonNode tree = json.readTree(answer.substring(start, end + 1));
        var out = new ArrayList<Placed>();
        for (var node : tree) {
            var refs = new ArrayList<String>();
            node.path("pains").forEach(p -> refs.add(p.asString()));
            out.add(new Placed(node.path("step").asString(), refs, node.path("how").asString()));
        }
        return out;
    }
}
