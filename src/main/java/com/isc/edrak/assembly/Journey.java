package com.isc.edrak.assembly;

import org.springframework.ai.mcp.annotation.McpToolParam;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A journey told as steps: who acts, in which chapter, what they do, and the
 * states each step needs and brings about. EdrakQi writes the EAL from it, so
 * nobody has to write EAL by hand, and keeps the storyboard (actor, chapter,
 * the action in a sentence) beside it.
 *
 * <p>The manufacturing audit of 25 October 2026 (finding 3) found the blueprint
 * could not be finished by any agent. Feasibility needs every step
 * storyboarded, and only the console chat wrote a storyboard; over MCP an agent
 * had to send an EAL document, and all three of Labeeb's attempts were refused
 * (prose in Arabic, then YAML with keys the language does not have). The
 * console and {@code edrak.propose_assembly} now take the same steps and write
 * through this one class.
 */
public final class Journey {

    /** Why the person must act at a step that costs them something. */
    public enum Justification { STATE_CHANGE, CONSENT, DISAMBIGUATION }

    /**
     * One interaction point. {@code capability} is the registry id when the
     * capability identified itself; leave it out, or mark {@code gap}, when none
     * did, and the step is declared a capability gap, which is what it is.
     */
    public record Step(
            @McpToolParam(description = "snake_case key, unique in the journey, e.g. owner_lists.") String id,
            @McpToolParam(description = "Who acts: the persona in the person's words (Holder, Seeker, Merchant), "
                    + "ISC when the system acts alone, or a partner's name.") String actor,
            @McpToolParam(description = "The chapter, two or three words (Listing, Finding, Paying). Consecutive "
                    + "steps share one.", required = false) String phase,
            @McpToolParam(description = "The action in one plain sentence, actor first, at most ten words.")
            String label,
            @McpToolParam(description = "The capability's registry id when it identified itself "
                    + "(edrak.get_capability_context). Leave it out when none did: the step is then a declared gap.",
                    required = false) String capability,
            @McpToolParam(description = "True when no capability by that id is in ISC's register.",
                    required = false) Boolean gap,
            @McpToolParam(description = "States that must hold before this step, snake_case.", required = false)
            List<String> requires,
            @McpToolParam(description = "States this step brings about, snake_case.") List<String> produces,
            @McpToolParam(description = "Deliberate actions asked of the person here; 0 when none.",
                    required = false) Integer cost,
            @McpToolParam(description = "Why the person must act here when cost > 0: STATE_CHANGE, CONSENT or "
                    + "DISAMBIGUATION.", required = false) Justification justification,
            @McpToolParam(description = "The flows of the transaction pattern this step carries (ADR-087): "
                    + "TXP-…#<order>, or #<order> when the journey names its transactionPattern. EdrakQi also "
                    + "counts a flow covered when this step's actor is the flow's and its label holds the flow's "
                    + "action.", required = false) List<String> covers,
            @McpToolParam(description = "The pains this step removes for the person, by public id (PAIN-…): the "
                    + "confirmed pains of the experience the design answers (ADR-103 amendment 2, P5). The evidence "
                    + "chain shows each pain against the steps that remove it, and a pain no step removes. Each "
                    + "must be a pain tied to the experience; name how the step removes them in removesHow.",
                    required = false) List<String> removes,
            @McpToolParam(description = "Required with removes: the mechanism by which this step removes those "
                    + "pains, one or two sentences (what changes for the person, and why the pain no longer arises). "
                    + "It is the design's intention; it is never read as the pain measured removed.",
                    required = false) String removesHow) {

        /** A step citing pains without the mechanism (the P5 form): refused when it names any pain. */
        public Step(String id, String actor, String phase, String label, String capability, Boolean gap,
                    List<String> requires, List<String> produces, Integer cost, Justification justification,
                    List<String> covers, List<String> removes) {
            this(id, actor, phase, label, capability, gap, requires, produces, cost, justification, covers, removes,
                    null);
        }

        /** A step that cites no pain it removes (the form before ADR-103 amendment 2, P5). */
        public Step(String id, String actor, String phase, String label, String capability, Boolean gap,
                    List<String> requires, List<String> produces, Integer cost, Justification justification,
                    List<String> covers) {
            this(id, actor, phase, label, capability, gap, requires, produces, cost, justification, covers, null,
                    null);
        }

        /** A step that says no flow of a pattern it carries (the form before ADR-087). */
        public Step(String id, String actor, String phase, String label, String capability, Boolean gap,
                    List<String> requires, List<String> produces, Integer cost, Justification justification) {
            this(id, actor, phase, label, capability, gap, requires, produces, cost, justification, null);
        }

        public Step {
            id = snake(required(id, "A step needs its id."));
            if (id.isEmpty()) {
                throw new IllegalArgumentException("A step id is snake_case in Latin letters or digits, e.g. owner_lists.");
            }
            actor = required(actor, "Step '" + id + "' names no one who acts.");
            phase = phase == null ? "" : phase.strip();
            label = required(label, "Step '" + id + "' says nothing it does (label).");
            capability = capability == null || capability.isBlank() ? null : capability.strip();
            gap = capability == null || Boolean.TRUE.equals(gap);
            if (capability == null) {
                capability = "gap." + id;
            }
            requires = snakes(requires);
            produces = snakes(produces);
            if (produces.isEmpty()) {
                throw new IllegalArgumentException("Step '" + id + "' brings nothing about: produces names the states it "
                        + "makes true, snake_case in Latin letters, e.g. space_booked.");
            }
            cost = cost == null || cost < 0 ? 0 : cost;
            covers = covers == null ? List.of()
                    : covers.stream().filter(c -> c != null && !c.isBlank()).map(String::strip).distinct().toList();
            removes = removes == null ? List.of()
                    : removes.stream().filter(c -> c != null && !c.isBlank()).map(c -> c.strip()
                            .toUpperCase(Locale.ROOT)).distinct().toList();
            for (var pain : removes) {
                if (!pain.matches("PAIN-[0-9]{8}")) {
                    throw new IllegalArgumentException("Step '" + id + "' removes \"" + pain + "\": name each pain "
                            + "by its public id, like PAIN-00001019.");
                }
            }
            removesHow = removesHow == null || removesHow.isBlank() ? null : removesHow.strip();
            if (!removes.isEmpty() && removesHow == null) {
                throw new IllegalArgumentException("Step '" + id + "' says it removes " + String.join(", ", removes)
                        + " but not how: removesHow says the mechanism by which the step removes them.");
            }
        }

        /** The same step, its {@code covers} written in full against the pattern the journey names. */
        public Step coveringIn(String patternRef) {
            var full = covers.stream().map(c -> PatternJourney.key(c, patternRef)).filter(java.util.Objects::nonNull)
                    .distinct().toList();
            return new Step(id, actor, phase, label, capability.equals("gap." + id) ? null : capability, gap, requires,
                    produces, cost, justification, full, removes, removesHow);
        }
    }

    private Journey() {
    }

    /** Steps from loose input, the console model's tool call: the same rules as the typed form. */
    public static List<Step> steps(Object input) {
        if (input == null || input instanceof List<?> none && none.isEmpty()) {
            return List.of();
        }
        if (!(input instanceof List<?> list)) {
            throw new IllegalArgumentException("A journey needs at least one step.");
        }
        var out = new ArrayList<Step>();
        for (var o : list) {
            if (!(o instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("Each step is an object.");
            }
            out.add(new Step(text(m.get("id")), text(m.get("actor")), text(m.get("phase")), text(m.get("label")),
                    text(m.get("capability")), m.get("gap") instanceof Boolean b ? b : null,
                    strings(m.get("requires")), strings(m.get("produces")),
                    m.get("cost") instanceof Number n ? n.intValue() : null,
                    m.get("justification") == null ? null
                            : Justification.valueOf(text(m.get("justification")).toUpperCase(Locale.ROOT)),
                    m.get("covers") instanceof String one ? List.of(one) : strings(m.get("covers")),
                    m.get("removes") instanceof String pain ? List.of(pain) : strings(m.get("removes")),
                    text(m.get("removesHow"))));
        }
        return out;
    }

    /** Text from loose input: null stays null. */
    public static List<String> strings(Object input) {
        if (!(input instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(java.util.Objects::nonNull).map(String::valueOf).toList();
    }

    /**
     * The EAL document, written from the steps. YAML by hand, every value
     * quoted, so nothing but these keys can appear and no word a person said
     * can break the document.
     */
    public static String eal(String experienceCode, long experienceVersion, String intent, List<String> principles,
                             List<String> preconditions, List<Step> steps, List<String> success) {
        if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("A journey needs at least one step.");
        }
        var seen = new java.util.HashSet<String>();
        for (var s : steps) {
            if (!seen.add(s.id())) {
                throw new IllegalArgumentException("Two steps share the id '" + s.id() + "'.");
            }
        }
        var sb = new StringBuilder();
        sb.append("experience: ").append(yaml(experienceCode)).append('\n');
        sb.append("version: ").append(experienceVersion).append('\n');
        if (intent != null && !intent.isBlank()) {
            sb.append("intent: ").append(yaml(intent.strip().toLowerCase(Locale.ROOT)
                    .replaceAll("[^\\p{L}\\p{N}]+", "-").replaceAll("^-|-$", ""))).append('\n');
        }
        if (principles != null && !principles.isEmpty()) {
            sb.append("constitution:\n");
            for (var p : principles) {
                sb.append("  - ").append(yaml(p.strip())).append('\n');
            }
        }
        var before = snakes(preconditions);
        if (!before.isEmpty()) {
            sb.append("preconditions: [").append(join(before)).append("]\n");
        }
        sb.append("assembly:\n");
        for (var s : steps) {
            sb.append("  - id: ").append(yaml(s.id())).append('\n');
            sb.append("    capability: ").append(yaml(s.capability())).append('\n');
            if (s.gap()) {
                sb.append("    gap: true\n");
            }
            sb.append("    requires: [").append(join(s.requires())).append("]\n");
            sb.append("    produces: [").append(join(s.produces())).append("]\n");
            if (!s.removes().isEmpty()) {
                sb.append("    removes: [").append(join(s.removes())).append("]\n");
                sb.append("    removes_how: ").append(yaml(s.removesHow())).append('\n');
            }
            if (s.cost() > 0) {
                sb.append("    interaction:\n      cost: ").append(s.cost()).append('\n');
                sb.append("      justification: ")
                        .append(s.justification() == null ? Justification.STATE_CHANGE : s.justification()).append('\n');
            }
        }
        sb.append("success:\n  requires: [").append(join(snakes(success))).append("]\n");
        return sb.toString();
    }

    /** The storyboard input {@code StoryboardStore.save} keeps: per step, who acts, the chapter, the sentence. */
    public static Map<String, Object> storyboard(String intent, List<Step> steps) {
        var out = new LinkedHashMap<String, Object>();
        out.put("intent", intent == null ? "" : intent);
        out.put("steps", steps.stream().map(s -> s.covers().isEmpty()
                ? Map.<String, Object>of("id", s.id(), "actor", s.actor(), "phase", s.phase(), "label", s.label())
                : Map.<String, Object>of("id", s.id(), "actor", s.actor(), "phase", s.phase(), "label", s.label(),
                        "covers", s.covers())).toList());
        return out;
    }

    static String snake(String s) {
        return s.strip().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
    }

    private static List<String> snakes(List<String> in) {
        if (in == null) {
            return List.of();
        }
        return in.stream().filter(x -> x != null && !x.isBlank()).map(Journey::snake).filter(x -> !x.isEmpty())
                .distinct().toList();
    }

    private static String join(List<String> list) {
        return String.join(", ", list.stream().map(Journey::yaml).toList());
    }

    private static String yaml(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String required(String s, String message) {
        if (s == null || s.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        return s.strip();
    }

    private static String text(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
