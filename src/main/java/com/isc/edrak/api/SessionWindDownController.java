package com.isc.edrak.api;

import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.winddown.SessionWindDown;
import com.isc.edrak.session.winddown.SessionWindDownProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** The session wind-down (ADR-067): what it is set to, what it last did, and a run on request. */
@RestController
@RequestMapping("/api/v1/admin/session-wind-down")
public class SessionWindDownController {

    private final SessionWindDown windDown;
    private final SessionWindDownProperties properties;
    private final CallerIdentityResolver callerResolver;

    public SessionWindDownController(SessionWindDown windDown, SessionWindDownProperties properties,
                                     CallerIdentityResolver callerResolver) {
        this.windDown = windDown;
        this.properties = properties;
        this.callerResolver = callerResolver;
    }

    @GetMapping
    public Map<String, Object> status() {
        validator();
        var out = new LinkedHashMap<String, Object>();
        out.put("enabled", properties.enabled());
        out.put("dryRun", properties.dryRun());
        out.put("interval", properties.interval().toString());
        out.put("thresholds", windDown.configured().asMap());
        out.put("lastReport", windDown.lastReport());
        return out;
    }

    /**
     * One run now, with the configured thresholds. {@code dryRun=true} (the
     * default) plans, logs and audits and changes nothing; a live run is
     * EdrakQi's own act, as on the schedule, and its audit row says who asked.
     */
    @PostMapping("/run")
    public SessionWindDown.Report run(@RequestParam(defaultValue = "true") boolean dryRun) {
        var caller = validator();
        return windDown.run(windDown.configured(dryRun), "requested by " + caller.subject());
    }

    private CallerIdentity validator() {
        var caller = callerResolver.current();
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("The session wind-down is a person's to inspect and run; it needs the validate scope.");
        }
        return caller;
    }
}
