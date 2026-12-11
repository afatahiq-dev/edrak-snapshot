package com.isc.edrak.experience;

import com.isc.edrak.pain.PainOrigin;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.pain.PainRelationType;
import com.isc.edrak.pain.ProposePainRelationshipCommand;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/**
 * No experience without a pain: the owner's rule of 11 December 2026, "not to be violated".
 *
 * <p>EdrakQi is the cognitive experience memory and the governance of experience manufacturing, and its line starts
 * at a pain: pain, core pain, experience, services, transaction patterns, a negotiated experience built on ISC's
 * capabilities. Nothing comes before the pain. On 11 December 38 of production's 157 live experiences had none on
 * the record: proposed before pains were registered, proposed by an agent or a person who was never asked for one,
 * or composed by EdrakQi from a core pain it then did not link.
 *
 * <p>Every version of an experience is held here before it is filed. It must name the registered pains
 * ({@code PAIN-}, proposed or confirmed) it is manufactured to remove, or belong to an experience that already has a
 * live pain on the record. Each pain named is linked to it, {@link PainRelationType#REMOVES}, in the same
 * transaction. A registered pain is enough to propose; how far it is manufactured still waits on the pain being
 * confirmed and core. Confirming a version is refused the same way, which holds the experiences recorded before
 * this rule until their pain is found.
 *
 * <p>{@code edrak.experience.pain-first.required} (default true) exists for the tests written before the rule, which
 * propose experiences with no pain; production never turns it off.
 */
@Component
public class PainFirst {

    public static final String REFUSAL = "PAIN_REQUIRED";

    private final JdbcTemplate jdbc;
    private final ObjectProvider<PainRegister> pains;
    private final boolean required;

    public PainFirst(JdbcTemplate jdbc, ObjectProvider<PainRegister> pains,
                     @Value("${edrak.experience.pain-first.required:true}") boolean required) {
        this.jdbc = jdbc;
        this.pains = pains;
        this.required = required;
    }

    public boolean required() {
        return required;
    }

    /**
     * Holds a version about to be filed: the pains named must be registered, and the experience must end with at
     * least one live pain. Links each named pain it is not yet linked to.
     */
    void require(Experience experience, ExperienceVersion version, Collection<String> named, CallerIdentity caller) {
        // Only the pains named as removed: the records a draft was composed from may carry pains it only touches.
        var refs = new LinkedHashSet<String>(named == null ? List.of() : named);
        if (!required) {
            link(experience, version, registered(refs, experience), caller);
            return;
        }
        var registered = registered(refs, experience);
        if (registered.isEmpty() && live(experience.getId()) == 0) {
            throw new PainRequiredException(experience.getPublicId(), refs.isEmpty() ? null : List.copyOf(refs));
        }
        link(experience, version, registered, caller);
    }

    /** Refuses to confirm a version of an experience that has no live pain on the record. */
    void requireForConfirm(Experience experience) {
        if (required && live(experience.getId()) == 0) {
            throw PainRequiredException.toConfirm(experience.getPublicId());
        }
    }

    /** Live pains joined to the experience: proposed or confirmed links. */
    public long live(UUID experienceId) {
        var n = jdbc.queryForObject("select count(*) from pain_relationship where experience_id = ?"
                + " and state in ('PROPOSED', 'CONFIRMED')", Long.class, experienceId);
        return n == null ? 0 : n;
    }

    /**
     * The live experiences with no live pain on the record, by public id, that this reader may see: held until their
     * pain is found (the owner's choice, 11 December 2026), and marked so on the experiences page.
     */
    public List<String> withoutPain(CallerIdentity reader) {
        return jdbc.query("""
                select e.public_id, v.classification from experience e
                join lateral (select classification from experience_version
                              where experience_id = e.id and state in ('PROPOSED', 'CONFIRMED')
                              order by version desc limit 1) v on true
                where not exists (select 1 from pain_relationship r where r.experience_id = e.id
                                  and r.state in ('PROPOSED', 'CONFIRMED'))
                order by e.public_id""", (rs, i) -> {
            com.isc.edrak.common.Classification classification;
            try {
                classification = com.isc.edrak.common.Classification.valueOf(rs.getString(2));
            } catch (RuntimeException unknown) {
                classification = com.isc.edrak.common.Classification.RESTRICTED;
            }
            return reader != null && reader.mayRead(classification) ? rs.getString(1) : "";
        }).stream().filter(ref -> !ref.isEmpty()).toList();
    }

    /** The refs that name a registered pain; any other refuses the whole proposal, naming it. */
    private List<String> registered(Collection<String> refs, Experience experience) {
        if (refs.isEmpty()) {
            return List.of();
        }
        var found = jdbc.query(con -> {
            var ps = con.prepareStatement("select p.public_id from pain p where p.public_id = any(?)"
                    + " and exists (select 1 from pain_version v where v.pain_id = p.id"
                    + " and v.state in ('PROPOSED', 'CONFIRMED'))");
            ps.setArray(1, con.createArrayOf("text", refs.toArray()));
            return ps;
        }, (rs, i) -> rs.getString(1));
        var unknown = refs.stream().filter(r -> !found.contains(r)).toList();
        if (required && !unknown.isEmpty()) {
            throw PainRequiredException.unregistered(experience.getPublicId(), unknown);
        }
        return refs.stream().filter(found::contains).toList();
    }

    private void link(Experience experience, ExperienceVersion version, List<String> refs, CallerIdentity caller) {
        var register = pains.getIfAvailable();
        if (register == null || refs.isEmpty()) {
            return;
        }
        for (var pain : refs) {
            var linked = jdbc.queryForObject("""
                    select count(*) from pain_relationship r join pain p on p.id = r.pain_id
                    where p.public_id = ? and r.experience_id = ? and r.relation_type = 'REMOVES'
                      and r.state in ('PROPOSED', 'CONFIRMED')""", Long.class, pain, experience.getId());
            if (linked != null && linked > 0) {
                continue;
            }
            register.proposeRelationship(new ProposePainRelationshipCommand(PainRelationType.REMOVES, pain,
                    experience.getPublicId(), quote(pain), null, List.of(), origin(version, caller),
                    originRef(experience, version)), caller);
        }
    }

    /** The pain in its own words: a quote it was registered with, else its statement. */
    public String quote(String pain) {
        var quotes = jdbc.queryForList("""
                select q.quote from object_source_ref q join pain_version v on v.id = q.object_id
                join pain p on p.id = v.pain_id
                where q.object_type = 'PAIN_VERSION' and p.public_id = ? and q.quote is not null
                order by v.version desc, q.created_at limit 1""", String.class, pain);
        if (!quotes.isEmpty() && !quotes.getFirst().isBlank()) {
            return quotes.getFirst();
        }
        return jdbc.queryForObject("""
                select v.statement from pain_version v join pain p on p.id = v.pain_id
                where p.public_id = ? and v.state in ('PROPOSED', 'CONFIRMED')
                order by (v.state = 'CONFIRMED') desc, v.version desc limit 1""", String.class, pain);
    }

    private static PainOrigin origin(ExperienceVersion version, CallerIdentity caller) {
        if (version.getOrigin() == ExperienceOrigin.COMPOSED) {
            return PainOrigin.COMPOSITION;
        }
        return caller.isAgent() ? PainOrigin.AGENT_CONVERSATION : PainOrigin.CONVERSATION;
    }

    private static String originRef(Experience experience, ExperienceVersion version) {
        if (version.getOrigin() == ExperienceOrigin.COMPOSED && version.getOriginRef() != null) {
            return version.getOriginRef();
        }
        var session = com.isc.edrak.session.OriginSession.current();
        return session != null ? session : experience.getPublicId() + "@" + version.getVersion();
    }

    /** Refused: an experience with no pain on the record. A 409 over HTTP, a refusal the agent reads over MCP. */
    public static class PainRequiredException extends RuntimeException {

        private final List<String> unregistered;

        public PainRequiredException(String experienceRef, List<String> named) {
            super(message(experienceRef));
            this.unregistered = named == null ? List.of() : named;
        }

        private PainRequiredException(String message, List<String> unregistered, boolean ignored) {
            super(message);
            this.unregistered = unregistered;
        }

        static PainRequiredException unregistered(String experienceRef, List<String> refs) {
            return new PainRequiredException(("%s: %s does not name a registered pain. EdrakQi manufactures no "
                    + "experience before its pain is on the record: register the pain first (edrak.propose_pain, in "
                    + "the person's words), then name its PAIN- reference in painRefs.")
                    .formatted(REFUSAL, String.join(", ", refs)), new ArrayList<>(refs), true);
        }

        static PainRequiredException toConfirm(String experienceRef) {
            return new PainRequiredException(("%s: %s cannot be confirmed: no pain is on the record for it. "
                    + "EdrakQi manufactures no experience without a pain; it is held until its pain is found, "
                    + "registered and linked to it.").formatted(REFUSAL, experienceRef), List.of(), true);
        }

        private static String message(String experienceRef) {
            return ("%s: EdrakQi manufactures no experience before its pain is on the record%s. Find the pain with the "
                    + "person, register it in their words (edrak.propose_pain), and name its PAIN- reference in "
                    + "painRefs; the experience is linked to it as the experience that removes it.")
                    .formatted(REFUSAL, experienceRef == null ? "" : " (" + experienceRef + " has none)");
        }

        public List<String> getUnregistered() {
            return unregistered;
        }
    }
}
