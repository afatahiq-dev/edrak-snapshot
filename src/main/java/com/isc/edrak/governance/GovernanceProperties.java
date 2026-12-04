package com.isc.edrak.governance;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Configuration-driven governance rules (Sprint 1 item 8).
 *
 * <p>This is the first implementation of the authority model. It is replaced by
 * the {@code authority_assignment} aggregate in a later milestone without
 * changing the {@link AuthorityService} contract, which is why no rule here is
 * expressed in a controller.
 *
 * @param agentWriteMode what an agent caller is permitted to do
 * @param authorities    which function validates which domains, at what level
 */
@ConfigurationProperties(prefix = "edrak.governance")
public record GovernanceProperties(AgentWriteMode agentWriteMode, List<Authority> authorities) {

    public static final String WILDCARD_DOMAIN = "*";

    public GovernanceProperties {
        agentWriteMode = agentWriteMode == null ? AgentWriteMode.PROPOSE_ONLY : agentWriteMode;
        authorities = authorities == null ? List.of() : List.copyOf(authorities);
    }

    /**
     * @param function       owning business function, matched against the caller's function claim
     * @param authorityLevel authority weight used for ranking and for validation gates
     * @param domains        domain codes this function may validate, or {@code *} for all
     */
    public record Authority(String function, int authorityLevel, List<String> domains) {

        public Authority {
            function = function == null ? "" : function.trim().toUpperCase();
            domains = domains == null ? List.of() : List.copyOf(domains);
        }

        public boolean covers(String domainCode) {
            return domains.stream()
                    .anyMatch(domain -> WILDCARD_DOMAIN.equals(domain)
                            || domain.equalsIgnoreCase(domainCode));
        }
    }
}
