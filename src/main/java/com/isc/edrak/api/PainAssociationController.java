package com.isc.edrak.api;

import com.isc.edrak.pain.association.PainAssociations;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The associations proposed between a pain and other pains on the record (V176), for a person: each with its kind,
 * score, signals and the evidence it stands on. PROPOSED — none is a merge, none says two pains are the same. Clearance
 * as the register's: a pain above the caller's clearance is not found, an association to one is left out. Agents are
 * refused.
 */
@RestController
@RequestMapping("/api/v1/pains")
public class PainAssociationController {

    private final PainAssociations associations;
    private final CallerIdentityResolver callerResolver;

    public PainAssociationController(PainAssociations associations, CallerIdentityResolver callerResolver) {
        this.associations = associations;
        this.callerResolver = callerResolver;
    }

    @GetMapping("/{ref}/associations")
    public List<PainAssociations.Association> associations(@PathVariable String ref) {
        return associations.of(ref, callerResolver.current());
    }
}
