package com.isc.edrak.assembly;

import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads an EAL document (specification section 14).
 *
 * <p>Parsing is separated from validation on purpose. The parser's only job is
 * to decide whether this text is an EAL document at all; whether the assembly
 * it describes is sound is section 14.1's question, and it needs the capability
 * registry and the Constitution to answer. Keeping them apart means a
 * syntactically broken document fails with a message about syntax rather than a
 * list of consequential validation errors that all trace back to one missing
 * colon.
 *
 * <p>{@link SafeConstructor} rather than the default: EAL documents arrive from
 * agents over MCP, and SnakeYAML's default constructor will instantiate
 * arbitrary Java classes named in the document. That is a remote code execution
 * primitive, and an assembly language has no legitimate need for it.
 */
@Component
public class EalParser {

    /**
     * A ceiling on document size. An assembly is a composition of capabilities
     * — the section 14 example has four steps — so anything approaching this is
     * not an assembly, and parsing it would only give an attacker a cheap way
     * to spend memory.
     */
    private static final int MAX_DOCUMENT_BYTES = 256 * 1024;

    public EalDocument parse(String text) {
        if (text == null || text.isBlank()) {
            throw new EalParseException("The EAL document is empty.");
        }
        if (text.length() > MAX_DOCUMENT_BYTES) {
            throw new EalParseException(
                    "The EAL document exceeds %d bytes; an assembly is a composition of "
                            + "capabilities, not a data file.".formatted(MAX_DOCUMENT_BYTES));
        }

        Map<String, Object> root;
        try {
            var options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setCodePointLimit(MAX_DOCUMENT_BYTES);
            var parsed = new Yaml(new SafeConstructor(options)).load(text);
            if (!(parsed instanceof Map<?, ?> map)) {
                throw new EalParseException(
                        "An EAL document is a mapping with an experience, an assembly and a "
                                + "success condition.");
            }
            @SuppressWarnings("unchecked")
            var typed = (Map<String, Object>) map;
            root = typed;
        } catch (EalParseException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new EalParseException("The EAL document is not valid YAML: "
                    + failure.getMessage(), failure);
        }

        var experience = requireText(root, "experience");
        var version = requireLong(root, "version");
        var intent = optionalText(root, "intent");

        var steps = new ArrayList<EalDocument.Step>();
        for (var entry : list(root.get("assembly"))) {
            if (!(entry instanceof Map<?, ?> step)) {
                throw new EalParseException(
                        "Each assembly entry is a mapping with an id and a capability.");
            }
            @SuppressWarnings("unchecked")
            var typedStep = (Map<String, Object>) step;
            steps.add(new EalDocument.Step(
                    requireText(typedStep, "id"),
                    requireText(typedStep, "capability"),
                    Boolean.TRUE.equals(typedStep.get("gap")),
                    strings(typedStep.get("requires")),
                    strings(typedStep.get("produces")),
                    interaction(typedStep.get("interaction")),
                    pains(typedStep.get("removes")),
                    removesHow(typedStep)));
        }
        if (steps.isEmpty()) {
            throw new EalParseException(
                    "An EAL document with no assembly steps composes nothing.");
        }

        var success = root.get("success");
        if (success != null && !(success instanceof Map<?, ?>)) {
            // An integrator's natural first guess is a bare list. Left to fall
            // through, the document parsed and the assembly was then faulted
            // for declaring no success condition at all — a finding that
            // pointed at the wrong thing.
            throw new EalParseException(
                    "'success' must name what the experience requires, as 'success:' then "
                            + "'requires: [outcome, ...]'. Found a bare value instead.");
        }
        var successRequires = success instanceof Map<?, ?> successMap
                ? strings(successMap.get("requires"))
                : List.<String>of();

        return new EalDocument(
                experience,
                version,
                intent,
                strings(root.get("constitution")),
                strings(root.get("preconditions")),
                steps,
                successRequires);
    }

    /**
     * The interaction block, when a step declares one.
     *
     * <p>A missing block means the step asks nothing of the person. That is not
     * the same as a step that asks something and omits to say so, and the
     * critic distinguishes them — but only the author can, so the parser's job
     * is to read what was written without inferring the rest.
     */
    private static EalDocument.Interaction interaction(Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new EalParseException(
                    "A step's 'interaction' is a mapping with a cost and a justification.");
        }
        @SuppressWarnings("unchecked")
        var typed = (Map<String, Object>) map;

        var cost = typed.get("cost");
        if (!(cost instanceof Number number)) {
            throw new EalParseException(
                    "A step's interaction needs a numeric 'cost': how many deliberate "
                            + "actions it asks of the person.");
        }
        if (number.intValue() < 0) {
            throw new EalParseException("An interaction cost cannot be negative.");
        }

        var justification = typed.get("justification");
        if (justification == null) {
            if (number.intValue() == 0) {
                // "This step asks the person for nothing", said out loud. It is
                // a different statement from saying nothing at all, and the
                // critic distinguishes them, so the language has to let an
                // author make it without inventing a justification for a
                // deliberate action that does not happen (ADR-020).
                return new EalDocument.Interaction(0, null);
            }
            throw new EalParseException(
                    "A step's interaction needs a 'justification': section 13 permits a "
                            + "deliberate action only to change state, express consent, or "
                            + "resolve ambiguity.");
        }
        if (number.intValue() == 0) {
            throw new EalParseException(
                    "Step interaction has a cost of zero and a justification of '%s'. A "
                            .formatted(justification)
                            + "justification says what a deliberate action earns its existence "
                            + "by doing, and this step asks for none. Drop the justification, "
                            + "or state the cost the step actually has.");
        }
        try {
            return new EalDocument.Interaction(number.intValue(),
                    EalDocument.Justification.valueOf(
                            String.valueOf(justification).trim().toUpperCase(java.util.Locale.ROOT)
                                    .replace('-', '_')));
        } catch (IllegalArgumentException failure) {
            throw new EalParseException(
                    "'%s' is not a justification. Section 13 permits state-change, consent "
                            .formatted(justification) + "or disambiguation.", failure);
        }
    }

    private static String requireText(Map<String, Object> map, String key) {
        var value = map.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new EalParseException("The EAL document has no '%s'.".formatted(key));
        }
        return String.valueOf(value).trim();
    }

    private static String optionalText(Map<String, Object> map, String key) {
        var value = map.get(key);
        return value == null ? null : String.valueOf(value).trim();
    }

    private static long requireLong(Map<String, Object> map, String key) {
        var value = map.get(key);
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException failure) {
            throw new EalParseException(
                    "The EAL document's '%s' is not a number.".formatted(key), failure);
        }
    }

    private static List<?> list(Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof List<?> list) {
            return list;
        }
        throw new EalParseException("Expected a list, found %s."
                .formatted(value.getClass().getSimpleName()));
    }

    /**
     * A list of strings, tolerating a single scalar where a list was expected.
     *
     * <p>{@code requires: identity_verified} is what an author writes when
     * there is one of them, and refusing it would be pedantry about YAML rather
     * than a statement about the assembly.
     */
    /**
     * The pains a step says it removes (ADR-103 amendment 2, P5): {@code removes: [PAIN-…]}, each a pain's public id,
     * each once. Optional; a step citing none is as before.
     */
    private static List<String> pains(Object value) {
        var out = new java.util.LinkedHashSet<String>();
        for (var ref : strings(value)) {
            if (!ref.matches("PAIN-[0-9]{8}")) {
                throw new EalParseException("removes lists the pains a step removes by their public id, like "
                        + "PAIN-00001019; \"" + ref + "\" is not one.");
            }
            out.add(ref);
        }
        return List.copyOf(out);
    }

    /**
     * How a step removes the pains it names ({@code removes_how}): the mechanism, required with {@code removes}
     * (stage 2, the owner's goal of 11 November 2026: "a design step that claims to remove pain must explain its
     * mechanism"). An intended removal, never a measured one.
     */
    private static String removesHow(Map<String, Object> step) {
        var how = step.get("removes_how");
        var words = how == null ? null : String.valueOf(how).strip();
        if (!pains(step.get("removes")).isEmpty() && (words == null || words.isEmpty())) {
            throw new EalParseException("Step '" + step.get("id") + "' says it removes " + pains(step.get("removes"))
                    + " but not how: removes_how says the mechanism by which the step removes them.");
        }
        return words == null || words.isEmpty() ? null : words;
    }

    private static List<String> strings(Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof List<?> list) {
            var strings = new ArrayList<String>(list.size());
            for (var item : list) {
                if (item == null || String.valueOf(item).isBlank()) {
                    throw new EalParseException("A list in the EAL document has a blank entry.");
                }
                strings.add(String.valueOf(item).trim());
            }
            return strings;
        }
        return List.of(String.valueOf(value).trim());
    }
}
