package com.isc.edrak.chain;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * An experience's manufacturing chain over REST (ADR-100 part D). A person holding {@code edrak.read} who may read the
 * experience reads it; an agent never does, its own conversations included.
 *
 * <ul>
 *   <li>{@code GET /api/v1/experiences/{ref}/manufacturing-chain}: the links in time order, each with its causes, and
 *       the check ({@code chain}): how many causes, how many resolve, and the broken links;</li>
 *   <li>{@code ?session=SES-…}: only the links of that conversation (their causes still resolved against the whole
 *       chain and the record);</li>
 *   <li>{@code ?format=evidence}: the same as one flat evidence pack.</li>
 * </ul>
 */
@RestController
public class ManufacturingChainController {

    private final ManufacturingChain chains;
    private final CallerIdentityResolver callerResolver;

    public ManufacturingChainController(ManufacturingChain chains, CallerIdentityResolver callerResolver) {
        this.chains = chains;
        this.callerResolver = callerResolver;
    }

    @GetMapping("/api/v1/experiences/{reference}/manufacturing-chain")
    public Object chain(@PathVariable String reference, @RequestParam(required = false) String session,
                        @RequestParam(required = false) String format) {
        if (format != null && !format.isBlank() && !"evidence".equals(format) && !"chain".equals(format)) {
            throw new RefusedException("UNKNOWN_FORMAT", 400, "format is evidence, or left out; got " + format + ".",
                    "Leave it out for the chain, or ask for format=evidence.");
        }
        var chain = chains.read(reference, session == null || session.isBlank() ? null : session,
                callerResolver.current());
        return "evidence".equals(format) ? chains.evidence(chain) : chain;
    }
}
