package com.isc.edrak.governance;

import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.Optional;

/**
 * Configuration-backed {@link AuthorityService} (Sprint 1 item 8).
 *
 * <p>Superseded by {@link PersistentAuthorityService}, which reads the same
 * decisions from canonical memory (CC-1). Kept, and kept tested, for two
 * reasons: it is the reference for what the contract means without a database
 * behind it, and a deployment that has not yet migrated its authority table can
 * still stand the service up by selecting it.
 *
 * <p>It is not the primary bean. Selecting it means accepting that who may
 * confirm what is deployment configuration with no provenance, no time bounds
 * and no record of change.
 */
@Service
public class ConfigAuthorityService implements AuthorityService {

    private final GovernanceProperties properties;

    public ConfigAuthorityService(GovernanceProperties properties) {
        this.properties = properties;
    }

    @Override
    public boolean canValidate(CallerIdentity caller, Collection<String> domainCodes) {
        if (caller.isAgent() && properties.agentWriteMode() == AgentWriteMode.PROPOSE_ONLY) {
            return false;
        }
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return false;
        }
        var authority = authorityFor(caller);
        if (authority.isEmpty()) {
            return false;
        }
        // Knowledge spanning several domains needs authority over all of them:
        // partial authority must not confirm a claim it only partly owns.
        return domainCodes != null
                && !domainCodes.isEmpty()
                && domainCodes.stream().allMatch(domain -> authority.get().covers(domain));
    }

    @Override
    public int authorityLevelOf(CallerIdentity caller) {
        return authorityFor(caller)
                .map(GovernanceProperties.Authority::authorityLevel)
                .orElse(0);
    }

    @Override
    public Optional<String> owningFunction(Collection<String> domainCodes) {
        if (domainCodes == null || domainCodes.isEmpty()) {
            return Optional.empty();
        }
        // Prefer the most specific owner: a function that names the domains
        // outranks the wildcard knowledge office, which is the fallback owner
        // rather than the default one.
        return properties.authorities().stream()
                .filter(authority -> !authority.domains().contains(GovernanceProperties.WILDCARD_DOMAIN))
                .filter(authority -> domainCodes.stream().allMatch(authority::covers))
                .map(GovernanceProperties.Authority::function)
                .findFirst()
                .or(() -> properties.authorities().stream()
                        .filter(authority -> domainCodes.stream().allMatch(authority::covers))
                        .map(GovernanceProperties.Authority::function)
                        .findFirst());
    }

    private Optional<GovernanceProperties.Authority> authorityFor(CallerIdentity caller) {
        if (caller.function() == null) {
            return Optional.empty();
        }
        return properties.authorities().stream()
                .filter(authority -> authority.function().equalsIgnoreCase(caller.function()))
                .findFirst();
    }

    /**
     * Always empty. Configuration can say who may confirm; it cannot make
     * anyone answerable, because an obligation with no provenance, no time
     * bound and no record of who imposed it is not an obligation anybody can
     * be held to. A deployment running on this bean commissions requests with
     * no addressee and says so, which is the honest answer.
     */
    @Override
    public Optional<String> answersFor(Collection<String> domainCodes) {
        return Optional.empty();
    }
}
