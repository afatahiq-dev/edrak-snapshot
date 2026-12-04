package com.isc.edrak.api;

import com.isc.edrak.attention.AttentionService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** What needs a person, before they ask (ADR-041). */
@RestController
@RequestMapping("/api/v1/attention")
public class AttentionController {

    private final AttentionService attention;
    private final CallerIdentityResolver callerResolver;

    public AttentionController(AttentionService attention, CallerIdentityResolver callerResolver) {
        this.attention = attention;
        this.callerResolver = callerResolver;
    }

    @GetMapping
    public AttentionService.Attention current() {
        var caller = callerResolver.current();
        if (!caller.mayReadProposals()) {
            throw new NotAuthorizedException("Attention reads proposals and reviews; it needs the propose or validate scope.");
        }
        return attention.forCaller(caller);
    }
}
