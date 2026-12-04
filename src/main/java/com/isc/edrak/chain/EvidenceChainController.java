package com.isc.edrak.chain;

import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * An experience's cognitive evidence chain over REST (ADR-103 amendment 2, P5):
 * {@code GET /api/v1/experiences/{ref}/evidence-chain} — per pain, the seven links from the expressed pain to the
 * capabilities the design needs, and where the chain breaks. A person holding {@code edrak.read} who may read the
 * experience reads it; an agent never does.
 */
@RestController
public class EvidenceChainController {

    private final EvidenceChain chains;
    private final CallerIdentityResolver callerResolver;

    public EvidenceChainController(EvidenceChain chains, CallerIdentityResolver callerResolver) {
        this.chains = chains;
        this.callerResolver = callerResolver;
    }

    @GetMapping("/api/v1/experiences/{reference}/evidence-chain")
    public EvidenceChain.Chain chain(@PathVariable String reference) {
        return chains.read(reference, callerResolver.current());
    }
}
