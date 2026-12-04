package com.isc.edrak.critic;

import com.isc.edrak.assembly.AssemblyVersion;
import com.isc.edrak.experience.ExperienceVersion;

import java.util.List;

/**
 * What a critique is about: an experience, the assembly that delivers it, and
 * who asked.
 *
 * <p>Both are exact versions. A critique of "merchant onboarding" that did not
 * say which version could not be acted on — the finding may already have been
 * fixed, or may belong to a composition nobody uses any more.
 *
 * <p>The assembly may be absent. An experience can be proposed before anyone
 * has composed it, and the checks that need an assembly say so rather than
 * reporting nothing found: an unassembled experience has not passed the
 * interaction budget check, it has merely not taken it.
 *
 * <p>The caller travels with the subject so that a check which reads other
 * canonical objects reads them as the person who asked. A critic reading with
 * more clearance than its caller would leak the existence of experiences
 * through the findings it produced.
 *
 * @param decisionCount confirmed decisions recorded for this experience, which
 *                      is what "Explain and Preserve Trust" has to work with
 */
public record CritiqueSubject(
        ExperienceVersion experience,
        AssemblyVersion assembly,
        List<String> confirmedPrincipleCodes,
        int decisionCount,
        com.isc.edrak.security.CallerIdentity caller) {

    public boolean hasAssembly() {
        return assembly != null;
    }
}
