package com.isc.edrak.ecosystem;

import com.isc.edrak.capabilitycontext.CapabilityReference;
import com.isc.edrak.capabilitycontext.CapabilityState;
import com.isc.edrak.capabilitycontext.IscCapabilityService;
import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * A capability server's tools as Qi's capabilities (ADR-105; owner, 21 November 2026: "let EdrakQi add MCP servers
 * for capabilities directly, so that it refers to them first and then asks LabeebLLM for others". From now on ISC and
 * Qi name the same thing).
 *
 * <p>A person registers an MCP server of kind CAPABILITY and discovers it. Here they file its tools in Qi's
 * capability register, naming the function of Qi that answers for them, and tick the tools that are real capabilities
 * (the owner's middle option, 22 November 2026):
 * <ul>
 *   <li>every discovered tool is filed as a PROPOSED Qi capability, its source the server ({@code mcp:<id>});</li>
 *   <li>a ticked tool is confirmed there and then, by the same person act as ever ({@link IscCapabilityService#confirm}):
 *       only a person of the owner function or the Knowledge Office may, so a person of another function who ticks
 *       it leaves it PROPOSED, and is told so;</li>
 *   <li>an unticked tool stays PROPOSED: a health check or an admin tool is not a capability until a person says it
 *       is;</li>
 *   <li>a tool the server no longer offers is reported, never retired here: retiring takes a person's reason.</li>
 * </ul>
 * Filing again is safe: what is filed is not filed twice, and ticking a filed tool confirms it.
 */
@Service
public class CapabilityServerService {

    /** The source a Qi capability carries when a capability server offered it. */
    public static final String SOURCE_PREFIX = "mcp:";
    /** How many of a server's tools one filing reads. */
    static final int TOOLS_FILED = 100;

    /** One tool and what it is in Qi's register. */
    public record Filed(String tool, String publicId, String registryId, String name, String state,
                        String ownerFunction, String outcome) {
    }

    /** A server's tools as Qi's register holds them. */
    public record Filing(UUID endpoint, String endpointName, String ownerFunction, List<Filed> tools) {
    }

    public static final String NOT_FILED = "NOT_FILED";
    public static final String FILED = "FILED";
    public static final String PROPOSED = "PROPOSED";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String NOT_YOURS = "NOT_YOURS_TO_CONFIRM";
    public static final String NO_LONGER_OFFERED = "NO_LONGER_OFFERED";

    private final McpEndpointStore store;
    private final IscCapabilityService register;
    private final AuditService audit;
    /** Each tool is filed in its own transaction; the audit row of the whole filing in one more. */
    private final TransactionTemplate tx;

    public CapabilityServerService(McpEndpointStore store, IscCapabilityService register, AuditService audit,
                                   PlatformTransactionManager transactions) {
        this.store = store;
        this.register = register;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
    }

    public static String sourceOf(UUID endpoint) {
        return SOURCE_PREFIX + endpoint;
    }

    /** {@code isc.<server>.<tool>}: the server keeps two servers' {@code status} tools apart. */
    public static String registryIdOf(String server, String tool) {
        var id = "isc." + slug(server) + "." + slug(tool);
        return id.length() > 160 ? id.substring(0, 160) : id;
    }

    /** What the server's tools are in Qi's register now; nothing is changed. */
    public Filing filing(UUID id, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Caller lacks the " + CallerIdentity.SCOPE_READ + " scope.");
        }
        var e = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        return read(e, Map.of());
    }

    /**
     * Files the server's discovered tools as Qi capabilities owned by {@code ownerFunction}, and confirms those in
     * {@code confirm} where this person may.
     */
    public Filing file(UUID id, String ownerFunction, List<String> confirm, CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Filing a capability server's tools as Qi capabilities is a person's act "
                    + "under the " + CallerIdentity.SCOPE_VALIDATE + " scope.");
        }
        var e = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        if (e.kind() != McpEndpoint.Kind.CAPABILITY) {
            throw new RefusedException("MCP_NOT_A_CAPABILITY_SERVER", 422, e.name() + " is registered as "
                    + e.kind() + ", not as a capability server.",
                    "Change its kind to CAPABILITY if its tools are capabilities Qi provides.", "kind");
        }
        var tools = tools(e);
        if (tools.isEmpty()) {
            throw new RefusedException("MCP_NOT_DISCOVERED", 422, e.name() + " has offered no tools yet.",
                    "Test it so EdrakQi discovers its tools, then file them.");
        }
        var source = sourceOf(e.id());
        var held = byTool(e, register.offeredBy(source));
        var owner = ownerFunction == null || ownerFunction.isBlank()
                ? held.values().stream().map(CapabilityReference::getOwnerFunction).filter(o -> o != null).findFirst().orElse(null)
                : ownerFunction.strip().toUpperCase(Locale.ROOT);
        if (owner == null) {
            throw new RefusedException("ISC_CAPABILITY_OWNER_REQUIRED", 422,
                    "A Qi capability names the function of Qi that provides it and answers for it.",
                    "Send ownerFunction, e.g. PLATFORM or COMPLIANCE; a person of that function confirms its tools.",
                    "ownerFunction");
        }
        var ticked = new LinkedHashSet<>(confirm == null ? List.<String>of() : confirm);
        var version = server(e, "version");
        var outcomes = new LinkedHashMap<String, String>();
        for (var tool : tools) {
            var name = (String) tool.get("name");
            var row = held.get(name);
            if (row == null) {
                var description = text(tool.get("description"));
                try {
                    row = register.proposeOffered(new IscCapabilityService.ProposeIscCapabilityCommand(title(tool),
                                    description, description, owner, Classification.INTERNAL),
                            registryIdOf(e.name(), name), source, version, caller);
                } catch (RefusedException refused) {
                    // e.g. the same id filed from a server registered before under this name: said, not hidden.
                    outcomes.put(name, refused.code() + ": " + refused.getMessage());
                    continue;
                }
                held.put(name, row);
                outcomes.put(name, PROPOSED);
            }
            if (ticked.contains(name) && row.getState() == CapabilityState.PROPOSED) {
                if (register.mayDecide(caller, row)) {
                    row = register.confirm(row.getPublicId(), "Ticked as a Qi capability when filing the tools of "
                            + e.name() + ".", caller);
                    held.put(name, row);
                    outcomes.put(name, CONFIRMED);
                } else {
                    outcomes.put(name, NOT_YOURS);
                }
            }
        }
        var filing = read(e, outcomes);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("ownerFunction", owner);
        detail.put("proposed", outcomes.entrySet().stream().filter(x -> PROPOSED.equals(x.getValue())).map(Map.Entry::getKey).toList());
        detail.put("confirmed", outcomes.entrySet().stream().filter(x -> CONFIRMED.equals(x.getValue())).map(Map.Entry::getKey).toList());
        detail.put("notYours", outcomes.entrySet().stream().filter(x -> NOT_YOURS.equals(x.getValue())).map(Map.Entry::getKey).toList());
        tx.executeWithoutResult(status -> audit.recordAllowed(caller, "MCP_CAPABILITIES_FILED",
                McpDirectoryService.OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null, detail));
        return filing;
    }

    private Filing read(McpEndpoint e, Map<String, String> outcomes) {
        var held = byTool(e, register.offeredBy(sourceOf(e.id())));
        var out = new ArrayList<Filed>();
        var offered = new LinkedHashSet<String>();
        for (var tool : tools(e)) {
            var name = (String) tool.get("name");
            offered.add(name);
            var row = held.get(name);
            out.add(row == null ? new Filed(name, null, null, title(tool), null, null, outcomes.getOrDefault(name, NOT_FILED))
                    : filed(name, row, outcomes.getOrDefault(name, FILED)));
        }
        held.forEach((name, row) -> {
            if (!offered.contains(name)) {
                out.add(filed(name, row, NO_LONGER_OFFERED));
            }
        });
        var owner = held.values().stream().map(CapabilityReference::getOwnerFunction).filter(o -> o != null)
                .findFirst().orElse(null);
        return new Filing(e.id(), e.name(), owner, out);
    }

    private static Filed filed(String tool, CapabilityReference row, String outcome) {
        return new Filed(tool, row.getPublicId(), row.getRegistryId(), row.getName(), row.getState().name(),
                row.getOwnerFunction(), outcome);
    }

    /** The filed rows by the tool they were filed for: the registry id ends in the tool's slug. */
    private static Map<String, CapabilityReference> byTool(McpEndpoint e, List<CapabilityReference> rows) {
        var out = new LinkedHashMap<String, CapabilityReference>();
        var names = new ArrayList<String>();
        tools(e).forEach(t -> names.add((String) t.get("name")));
        for (var row : rows) {
            var tool = names.stream().filter(n -> row.getRegistryId().endsWith("." + slug(n))).findFirst()
                    // A tool no longer offered: named by what follows the server in its registry id.
                    .orElse(row.getRegistryId().substring(row.getRegistryId().lastIndexOf('.') + 1));
            out.putIfAbsent(tool, row);
        }
        return out;
    }

    private static List<Map<String, Object>> tools(McpEndpoint e) {
        var out = new ArrayList<Map<String, Object>>();
        if (e.discovery() != null && e.discovery().get("tools") instanceof List<?> discovered) {
            for (var t : discovered) {
                if (out.size() >= TOOLS_FILED) {
                    break;
                }
                if (t instanceof Map<?, ?> m && m.get("name") instanceof String n && !n.isBlank()) {
                    @SuppressWarnings("unchecked") var tool = (Map<String, Object>) m;
                    out.add(tool);
                }
            }
        }
        return out;
    }

    private static String server(McpEndpoint e, String key) {
        if (e.discovery() != null && e.discovery().get("server") instanceof Map<?, ?> s && s.get(key) instanceof String v
                && !v.isBlank()) {
            return v.length() > 64 ? v.substring(0, 64) : v;
        }
        return null;
    }

    /** A tool's title, or its name in words: {@code verify_merchant} is "Verify merchant". */
    static String title(Map<String, Object> tool) {
        var title = text(tool.get("title"));
        if (title != null) {
            return title.length() > 256 ? title.substring(0, 256) : title;
        }
        var words = String.valueOf(tool.get("name")).replaceAll("([a-z])([A-Z])", "$1 $2").replaceAll("[_\\-.]+", " ")
                .strip().toLowerCase(Locale.ROOT);
        return words.isEmpty() ? String.valueOf(tool.get("name"))
                : Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    private static String text(Object o) {
        return o instanceof String s && !s.isBlank() ? s.strip() : null;
    }

    static String slug(String s) {
        return s == null ? "" : s.strip().toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "_")
                .replaceAll("^_|_$", "");
    }
}
