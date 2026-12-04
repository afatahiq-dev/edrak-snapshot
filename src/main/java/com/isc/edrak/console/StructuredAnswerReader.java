package com.isc.edrak.console;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The shape EdrakQi asks a model for, and the reading of what comes back
 * (ADR-048, stage 2).
 *
 * <p>Two halves of one contract. {@link #schema} is the JSON Schema handed to
 * an endpoint that can hold an answer to one — Labeeb's {@code responseSchema}
 * checks it, retries once with the exact mismatches, and then returns an error,
 * so malformed output is a hard failure rather than something EdrakQi has to
 * guess at. {@link #read} is the reading, written to be just as strict when no
 * endpoint enforced anything.
 *
 * <p>A model is never allowed to name an act this conversation did not offer.
 * That is the whole security of the path: the wire changed, the authority did
 * not.
 */
@Component
public class StructuredAnswerReader {

    private static final Logger log = LoggerFactory.getLogger(StructuredAnswerReader.class);
    /** Enough for a turn; a model asking for more has lost the thread, not found a shortcut. */
    static final int MAX_ACTS = 8;

    private final ObjectMapper json;

    public StructuredAnswerReader(ObjectMapper json) {
        this.json = json;
    }

    /**
     * The schema for one turn, naming the acts this conversation offers.
     *
     * <p>Every property is required and nothing else is allowed, which is the
     * shape a provider can enforce natively; an empty {@code acts} list is a
     * valid answer, because a turn that only speaks is a normal turn.
     */
    public Map<String, Object> schema(List<String> offeredTools) {
        return Map.of(
                "type", "object",
                "required", List.of("say", "acts"),
                "additionalProperties", false,
                "properties", Map.of(
                        "say", Map.of("type", "string",
                                "description", "What the person reads, in their language. Empty only when the turn is acts alone."),
                        "acts", Map.of(
                                "type", "array",
                                "maxItems", MAX_ACTS,
                                "description", "What EdrakQi should do, in order. Empty when the turn only speaks.",
                                "items", Map.of(
                                        "type", "object",
                                        "required", List.of("tool", "input"),
                                        "additionalProperties", false,
                                        "properties", Map.of(
                                                "tool", Map.of("type", "string", "enum", offeredTools,
                                                        "description", "One of the acts this conversation offers. No other name is accepted."),
                                                "input", Map.of("type", "object",
                                                        "description", "The act's arguments, as its own description requires."))))));
    }

    /**
     * Read what came back. Never throws: an unreadable answer is a refusal
     * carrying its reasons, which the caller shows the model so it can answer
     * again — the same courtesy a failed tool call already gets.
     */
    public StructuredAnswer read(String text, List<String> offeredTools) {
        if (text == null || text.isBlank()) {
            return StructuredAnswer.refused("the answer was empty");
        }
        JsonNode root;
        try {
            root = json.readTree(carve(text));
        } catch (RuntimeException notJson) {
            return StructuredAnswer.refused("the answer was not JSON: " + notJson.getMessage());
        }
        if (root == null || !root.isObject()) {
            return StructuredAnswer.refused("the answer was not a JSON object with \"say\" and \"acts\"");
        }
        var problems = new ArrayList<String>();
        var say = root.path("say").isTextual() ? root.path("say").asString() : "";
        var acts = new ArrayList<ModelAct>();
        var asked = root.path("acts");
        if (!asked.isMissingNode() && !asked.isNull() && !asked.isArray()) {
            problems.add("\"acts\" must be an array");
        } else if (asked.isArray()) {
            var at = 0;
            for (var node : asked) {
                at++;
                var tool = node.path("tool").isTextual() ? node.path("tool").asString().strip() : "";
                if (tool.isEmpty()) {
                    problems.add("act " + at + " names no tool");
                    continue;
                }
                if (acts.size() >= MAX_ACTS) {
                    problems.add("more than " + MAX_ACTS + " acts in one turn");
                    break;
                }
                // Naming what was not offered is the one thing that is never
                // negotiated: the model is told what it may name, not given it.
                // The gate is ModelAct's, so both wires pass through the same one.
                var act = ModelAct.validated("act_" + at, tool, fields(node.path("input")), offeredTools);
                if (act.isEmpty()) {
                    problems.add("act " + at + " names \"" + tool + "\", which this conversation does not offer");
                    continue;
                }
                acts.add(act.get());
            }
        }
        if (!problems.isEmpty()) {
            log.debug("A structured answer could not be used: {}", problems);
            return new StructuredAnswer(say, List.of(), List.copyOf(problems));
        }
        if (say.isBlank() && acts.isEmpty()) {
            return StructuredAnswer.refused("the answer neither said anything nor asked for anything");
        }
        return new StructuredAnswer(say, List.copyOf(acts), List.of());
    }

    /**
     * The JSON inside the answer. An endpoint holding the schema returns the
     * object alone; one that does not may wrap it in a fence or a sentence, and
     * refusing that would punish the person for the endpoint's manners.
     */
    private String carve(String text) {
        var t = text.strip();
        if (t.startsWith("```")) {
            var firstBreak = t.indexOf('\n');
            var close = t.lastIndexOf("```");
            if (firstBreak > 0 && close > firstBreak) {
                t = t.substring(firstBreak + 1, close).strip();
            }
        }
        if (t.startsWith("{")) {
            return t;
        }
        var open = t.indexOf('{');
        var close = t.lastIndexOf('}');
        return open >= 0 && close > open ? t.substring(open, close + 1) : t;
    }

    private Map<String, Object> fields(JsonNode input) {
        if (input == null || !input.isObject()) {
            return Map.of();
        }
        var out = new LinkedHashMap<String, Object>();
        input.propertyStream().forEach(entry -> out.put(entry.getKey(), plain(entry.getValue())));
        return out;
    }

    private Object plain(JsonNode node) {
        if (node.isTextual()) {
            return node.asString();
        }
        if (node.isNumber()) {
            return node.numberValue();
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isNull()) {
            return null;
        }
        if (node.isArray()) {
            var out = new ArrayList<Object>();
            node.forEach(item -> out.add(plain(item)));
            return out;
        }
        if (node.isObject()) {
            return fields(node);
        }
        return node.asString();
    }
}
