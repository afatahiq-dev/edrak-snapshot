package com.isc.edrak.profile;

/** An entry point of a faculty the deployment's production profile disables (ARP-001 v1.2 §0.1). */
public class FacultyDisabledException extends RuntimeException {

    private final String faculty;
    private final ProductionProfile profile;

    public FacultyDisabledException(String faculty, ProductionProfile profile) {
        super(faculty + " is disabled in this deployment: production profile " + profile.name()
                + " (ARP-001 v1.2 §0.1). The self-definition at /api/v1/sessions/self lists every faculty's state.");
        this.faculty = faculty;
        this.profile = profile;
    }

    public String faculty() {
        return faculty;
    }

    public ProductionProfile profile() {
        return profile;
    }
}
