package com.isc.edrak.aspectauthority;

import com.isc.edrak.security.CallerIdentity;

import java.util.Objects;
import java.util.UUID;

/**
 * What {@link AspectAuthorityService} found when it allowed one caller to decide one knowledge version as one aspect
 * of one experience (ADR-068).
 *
 * <p>Only that service makes one — the constructor is package-private — so the knowledge lifecycle can accept a grant
 * as the authority for a confirmation without being able to be handed one by anybody else. It authorizes exactly the
 * version and the caller it was made for, and nothing outlives the transaction that asked for it.
 *
 * @param path             {@code CAPABILITY} or {@code FALLBACK}
 * @param boundBy          {@code TAG} (the version carries {@code experience:<ref>}) or {@code CITED}
 * @param registryId       the capability's registry id on the capability path, null on the fallback
 * @param signatorySubject who the validation record names: the registry id, or the person
 * @param signatoryFunction the function the validation record names
 */
public final class AspectGrant {

    public static final String PATH_CAPABILITY = "CAPABILITY";
    public static final String PATH_FALLBACK = "FALLBACK";
    public static final String BOUND_BY_TAG = "TAG";
    public static final String BOUND_BY_CITED = "CITED";

    private final UUID knowledgeVersionId;
    private final String callerSubject;
    private final String facet;
    private final String experienceRef;
    private final String boundBy;
    private final String path;
    private final String capabilityClass;
    private final String registryId;
    private final String signatorySubject;
    private final String signatoryFunction;
    private final String mapRef;

    AspectGrant(UUID knowledgeVersionId, String callerSubject, String facet, String experienceRef, String boundBy,
                String path, String capabilityClass, String registryId, String signatorySubject,
                String signatoryFunction, String mapRef) {
        this.knowledgeVersionId = Objects.requireNonNull(knowledgeVersionId);
        this.callerSubject = Objects.requireNonNull(callerSubject);
        this.facet = facet;
        this.experienceRef = experienceRef;
        this.boundBy = boundBy;
        this.path = path;
        this.capabilityClass = capabilityClass;
        this.registryId = registryId;
        this.signatorySubject = signatorySubject;
        this.signatoryFunction = signatoryFunction;
        this.mapRef = mapRef;
    }

    /** Whether this grant is the authority for {@code caller} acting on the version {@code versionId}. */
    public boolean authorizes(UUID versionId, CallerIdentity caller) {
        return knowledgeVersionId.equals(versionId) && caller != null && callerSubject.equals(caller.subject());
    }

    public UUID knowledgeVersionId() { return knowledgeVersionId; }
    public String facet() { return facet; }
    public String experienceRef() { return experienceRef; }
    public String boundBy() { return boundBy; }
    public String path() { return path; }
    public String capabilityClass() { return capabilityClass; }
    public String registryId() { return registryId; }
    public String signatorySubject() { return signatorySubject; }
    public String signatoryFunction() { return signatoryFunction; }
    public String mapRef() { return mapRef; }
}
