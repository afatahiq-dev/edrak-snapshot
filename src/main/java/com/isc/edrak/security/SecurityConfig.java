package com.isc.edrak.security;

import com.isc.edrak.accounts.ConsoleAccountProperties;
import com.isc.edrak.accounts.ConsoleAccounts;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.JwkSetUriJwtDecoderBuilderCustomizer;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.StringUtils;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

import static com.isc.edrak.security.CallerIdentity.SCOPE_PROPOSE;
import static com.isc.edrak.security.CallerIdentity.SCOPE_READ;
import static com.isc.edrak.security.CallerIdentity.SCOPE_VALIDATE;

/**
 * Resource server configuration (section 17).
 *
 * <p>Scopes gate the coarse capability; the governance layer decides authority
 * over a specific domain. Both must pass: a caller holding
 * {@code edrak.validate} still cannot confirm knowledge outside the domains its
 * function owns.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    /*
     * Routes that began under /api/v1/console/ and now have a neutral canonical
     * route keep the old one as an alias on the same handler. Every rule below
     * names the canonical path and its alias in the same matcher, so the two
     * cannot drift apart: an alias carries exactly the rule of its canonical
     * route, refusals included.
     */
    @Bean
    SecurityFilterChain apiFilterChain(HttpSecurity http, ConsoleCors consoleCors,
                                       ConsoleAccountProperties consoleAccounts,
                                       AgentAccessDenials agentDenials) throws Exception {
        if (consoleAccounts.enabled()) {
            // ADR-051 §5: a token whose password must change reaches identity and change-password, nothing else.
            http.addFilterAfter(MustChangePasswordFilter.forApi(), BearerTokenAuthenticationFilter.class);
        }
        http
                .securityMatcher("/api/**")
                .csrf(csrf -> csrf.disable())
                // A console hosted on another origin (edrak.console.allowed-origins).
                // Unset, there is no CORS at all, as there never was; set, the
                // filter answers a preflight from a named origin ahead of the
                // bearer check and refuses one from anywhere else.
                .cors(cors -> {
                    if (consoleCors.enabled()) {
                        cors.configurationSource(consoleCors.source());
                    } else {
                        cors.disable();
                    }
                })
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> {
                    if (consoleAccounts.enabled()) {
                        requests
                                // Signing in with a console account (ADR-051): before anyone is identified.
                                .requestMatchers(HttpMethod.POST, "/api/v1/console/session/password",
                                        "/api/v1/console/session/google").permitAll()
                                // Any signed-in caller, whatever its scopes: the
                                // person whose password must change holds a token
                                // that may do nothing else.
                                .requestMatchers(HttpMethod.POST, "/api/v1/console/session/change-password")
                                    .authenticated()
                                // Who may sign in is the super admin's alone, and
                                // edrak.admin implies neither read nor propose: so
                                // this sits above the GET and POST catch-alls,
                                // which would otherwise ask for those instead.
                                .requestMatchers("/api/v1/admin/console-accounts", "/api/v1/admin/console-accounts/**")
                                    .hasAuthority("SCOPE_" + ConsoleAccounts.SCOPE_ADMIN);
                    }
                    requests
                        // Where identity lives, so the console can send a person to sign in (Constitution: identity first).
                        .requestMatchers(HttpMethod.GET, "/api/v1/identity", "/api/v1/console/identity").permitAll()
                        // Activating an account granted through an agent (ADR-049 amendment 2, decision 9): the
                        // person holds only the single-use link, never a credential. Rate-limited per address in
                        // the controller, and an unknown, used or expired link answers the same 404.
                        .requestMatchers(HttpMethod.POST, "/api/v1/activation", "/api/v1/activation/lookup")
                            .permitAll()
                        // Deciding access requests is edrak.admin's, or a Knowledge Office validator's; neither
                        // implies the read or propose scope the catch-alls below ask for, so any signed-in caller
                        // passes here and the service decides, refusing agents always (decision 7).
                        .requestMatchers("/api/v1/access-requests", "/api/v1/access-requests/**").authenticated()
                        // Geometry capture holds the exact text of real
                        // questions, so reading it is not an ordinary read.
                        // Ahead of the GET rule below on purpose: the first
                        // matcher wins, and the read scope must not reach it.
                        .requestMatchers("/api/v1/admin/geometry/**")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // An agent's conversation with EdrakQi is one
                        // principal's, read by somebody who does not act for
                        // it. Ahead of the GET rule for the same reason as
                        // geometry: the read scope must not reach it, and the
                        // service refuses it a second time (ADR-049).
                        .requestMatchers(HttpMethod.GET, "/api/v1/console/agent-conversations/**")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // A person's conversation, read by a validator who is
                        // not that person (ADR-049 amendment 1). Same height
                        // and same reason; the service refuses a second time
                        // unless the caller is a human cleared for RESTRICTED,
                        // and audits every reading before serving it.
                        .requestMatchers(HttpMethod.GET, "/api/v1/console/people-conversations",
                                "/api/v1/console/people-conversations/**")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // Following an MCP conversation live, for the same
                        // reason and at the same height. The read scope must
                        // not reach a conversation held with another principal
                        // merely because it is a GET, and the service refuses
                        // it a second time.
                        .requestMatchers(HttpMethod.GET, "/api/v1/traffic", "/api/v1/traffic/**",
                                "/api/v1/console/traffic", "/api/v1/console/traffic/**")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // The wire: both sides of every exchange, across every
                        // principal. The most revealing surface EdrakQi has, so
                        // it sits at the same height, where the read scope
                        // cannot reach it. Since ADR-092 it is read by a
                        // validator or by a person given the wire of named
                        // agents, a grant the record holds and no token
                        // carries: so the chain lets a person through and
                        // keeps every agent out, and the service decides who
                        // reads how much, from the record, on every request.
                        .requestMatchers(HttpMethod.GET, "/api/v1/wire", "/api/v1/wire/**",
                                "/api/v1/console/wire", "/api/v1/console/wire/**")
                            .access(aPerson())
                        // What of the wire the caller holds, for the console to
                        // show the page. Their own grant, never anyone else's;
                        // above the GET catch-all for the same reason.
                        .requestMatchers(HttpMethod.GET, "/api/v1/me/wire-access")
                            .access(aPerson())
                        // The activity log: every act by every principal, as
                        // the audit record holds it. A validator's reading;
                        // the service also requires a person with RESTRICTED
                        // clearance, and refuses everyone else a second time.
                        .requestMatchers(HttpMethod.GET, "/api/v1/activity", "/api/v1/activity/**")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // The own-proposal watch (ADR-095 Phase 1): rows of the
                        // same record, naming who decided what. Same height and
                        // the same second refusal in the service.
                        .requestMatchers(HttpMethod.GET, "/api/v1/governance/own-proposals/**")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // What recall did (ADR-099): evidence about the
                        // agents, read by a validator. Above the GET catch-all
                        // so the read scope cannot reach it; the controller
                        // refuses agents a second time.
                        .requestMatchers(HttpMethod.GET, "/api/v1/recall/value")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // What each decision had in front of it (ADR-095 §2):
                        // who decided, their reason and what Helix said, across
                        // every classification. Read as the activity log is,
                        // and refused in the service a second time.
                        .requestMatchers(HttpMethod.GET, "/api/v1/decision-records")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // The hand-offs past the constitutional gate (ADR-068
                        // amendment 1): each override with the person's reason,
                        // for the monthly report (ADR-095 §3). A validator's
                        // reading, refused to agents in the controller again.
                        .requestMatchers(HttpMethod.GET, "/api/v1/handovers/overrides")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // The authority shadow (ADR-095 Phase 2): who decided each
                        // item next to who map v2 says would have. The same
                        // record, named by person, so the same height, and the
                        // service refuses a second time as it does above.
                        .requestMatchers(HttpMethod.GET, "/api/v1/authority-shadow/report",
                                "/api/v1/authority-shadow/comparisons")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // Comparing past decisions writes the shadow's record for
                        // all of them: the super admin's act, which implies
                        // neither read nor propose, so above the POST catch-alls.
                        // The service refuses agents a second time.
                        .requestMatchers(HttpMethod.POST, "/api/v1/authority-shadow/backfill")
                            .hasAuthority("SCOPE_" + com.isc.edrak.accounts.ConsoleAccounts.SCOPE_ADMIN)
                        // Opening Helix's contests over the pains already weighed
                        // (ADR-090 amendment 2): the super admin's act, at the same
                        // height for the same reason. The service refuses agents.
                        .requestMatchers(HttpMethod.POST, "/api/v1/pain-contests/backfill")
                            .hasAuthority("SCOPE_" + com.isc.edrak.accounts.ConsoleAccounts.SCOPE_ADMIN)
                        // Closing the acquisition requests the record already
                        // answers (ADR-093 amendment 2): the super admin's act,
                        // at the same height. The service refuses agents.
                        .requestMatchers(HttpMethod.POST, "/api/v1/manufacturing/reconcile-acquisitions")
                            .hasAuthority("SCOPE_" + com.isc.edrak.accounts.ConsoleAccounts.SCOPE_ADMIN)
                        // Putting a parked callback to the builder back in the
                        // queue (ADR-101): the super admin's act, at the same
                        // height. The service refuses agents.
                        .requestMatchers(HttpMethod.POST, "/api/v1/builder-callbacks/*/retry")
                            .hasAuthority("SCOPE_" + com.isc.edrak.accounts.ConsoleAccounts.SCOPE_ADMIN)
                        // Judging the quotes that wait for a seal (ADR-036
                        // amendment 2) writes a reason on citations across the
                        // record: the super admin's act, at the same height. The
                        // coverage read is a validator's, as the decision records
                        // are, above the GET catch-all. The services refuse agents.
                        .requestMatchers(HttpMethod.POST, "/api/v1/provenance/judge")
                            .hasAuthority("SCOPE_" + com.isc.edrak.accounts.ConsoleAccounts.SCOPE_ADMIN)
                        .requestMatchers(HttpMethod.GET, "/api/v1/provenance/coverage")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // Reading what a seal would bind is the sealing act's own
                        // first half: it names the statement each quote would be
                        // attached to, and provenance attached to the wrong
                        // statement reads as verified. It also returns the quotes
                        // themselves — source utterance, for every pending quote
                        // of that identity, not only this conversation's.
                        //
                        // It sits here, above the GET catch-all, because these
                        // rules are matched in declaration order and the first
                        // match wins. It was declared below it, so the authority
                        // it asked for was never the one enforced: edrak.read
                        // matched first. The traffic and wire rules above are
                        // placed the same way for the same reason.
                        .requestMatchers(HttpMethod.GET, "/api/v1/sessions/*/seal-preview")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // Every enrichment request at once, across experiences
                        // and people: an administrator's view (ADR-053
                        // amendment 1). One request and an experience's own
                        // list stay with the read scope below.
                        .requestMatchers(HttpMethod.GET, "/api/v1/enrichments")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // The review screen is the deciding surface (owner, 18 Oct
                        // 2026), so it is a validator's, above the GET catch-all
                        // for the same reason as the rules above; the service
                        // refuses agents a second time.
                        .requestMatchers(HttpMethod.GET, "/api/v1/knowledge/review")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // What one conversation filed, gathered for deciding (owner,
                        // 1 November 2026): the deciding surface again, so a
                        // validator's, above the GET catch-all for the same reason.
                        .requestMatchers(HttpMethod.GET, "/api/v1/sessions/*/proposals")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // Helix's card on the Connectors page names the product
                        // EdrakQi's threads run under and a hint of the key: a
                        // validator's, as the page is, above the GET catch-all
                        // for the same reason. The service says so a second time.
                        .requestMatchers(HttpMethod.GET, "/api/v1/helix/connection")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.GET, "/api/**").hasAuthority("SCOPE_" + SCOPE_READ)
                        // Many decisions at once are still decisions: validate, never propose.
                        .requestMatchers(HttpMethod.POST, "/api/v1/knowledge/decisions")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.POST, "/api/v1/knowledge/*/versions/*/confirm")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.POST, "/api/v1/knowledge/*/versions/*/reject")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.POST, "/api/v1/knowledge/*/versions/*/archive")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // ADR-068: a capability decides the aspect in its own
                        // field with edrak.confirm-aspect (never validate); the
                        // fallback function's person with validate. The service
                        // narrows both to what the confirmed authority map names.
                        .requestMatchers(HttpMethod.POST, "/api/v1/aspects/confirm", "/api/v1/aspects/reject")
                            .hasAnyAuthority("SCOPE_" + CallerIdentity.SCOPE_CONFIRM_ASPECT, "SCOPE_" + SCOPE_VALIDATE)
                        // Deciding a proposal is validation, not proposing:
                        // ingestion produces claims, this disposes of them.
                        .requestMatchers(HttpMethod.POST, "/api/v1/proposals/*/confirm")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.POST, "/api/v1/proposals/*/reject")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.POST, "/api/v1/proposals/*/assign-owner")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // Deciding what is discoverable is an administrative
                        // act over the whole index, not a proposal.
                        .requestMatchers(HttpMethod.POST, "/api/v1/relationships/*/confirm")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.POST, "/api/v1/relationships/*/resolve")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.POST, "/api/v1/relationships/*/reject")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)

                        // Experiences, patterns, principles and decisions are
                        // governed like knowledge: anyone may propose, only a
                        // validator decides (ADR-004).
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/experiences/*/versions/*/confirm",
                                "/api/v1/experiences/*/versions/*/reject",
                                "/api/v1/experiences/*/versions/*/archive",
                                "/api/v1/patterns/*/versions/*/confirm",
                                "/api/v1/patterns/*/versions/*/reject",
                                "/api/v1/personas/*/versions/*/confirm",
                                "/api/v1/personas/*/versions/*/reject",
                                "/api/v1/outcomes/*/versions/*/confirm",
                                "/api/v1/outcomes/*/versions/*/reject",
                                // V159 (ADR-100 part C): a person decides which outcome relieves a pain and which
                                // design is built; the services narrow both to a person with authority.
                                "/api/v1/outcome-pain-links/*/confirm",
                                "/api/v1/outcome-pain-links/*/reject",
                                "/api/v1/design-alternatives/*/choose",
                                "/api/v1/design-alternatives/*/set-aside",
                                // ADR-103 G: a person approves a chosen design again on its newest round.
                                "/api/v1/design-alternatives/*/reapprove",
                                // V163 (ADR-102 part B): a person with authority over the area validates or rejects
                                // a model's stance on evidence, or records their own; the service refuses agents
                                // and anyone without authority over the area.
                                "/api/v1/evidence-stances/*/validate",
                                "/api/v1/evidence-stances/*/reject",
                                "/api/v1/challenge-assessments/*/stances",
                                "/api/v1/capabilities/compatibility/*/confirm",
                                "/api/v1/capabilities/compatibility/*/reject",
                                "/api/v1/constitution/*/versions/*/confirm",
                                "/api/v1/constitution/*/versions/*/reject",
                                "/api/v1/decisions/*/confirm",
                                "/api/v1/decisions/*/reject",
                                "/api/v1/assemblies/*/versions/*/confirm",
                                "/api/v1/assemblies/*/versions/*/reject",
                                // Section 22: no automatic truth promotion. A
                                // learning is confirmed by an authority or not
                                // at all, however strong its evidence.
                                "/api/v1/learnings/*/versions/*/confirm",
                                "/api/v1/learnings/*/versions/*/reject",
                                // CC-1: granting authority is itself an act of
                                // authority. The service narrows it further to
                                // a caller holding the wildcard.
                                "/api/v1/authority",
                                "/api/v1/authority/*/revoke",
                                // ADR-027/029: confirming a domain decides who
                                // may confirm everything filed under it.
                                "/api/v1/domains/*/versions/*/confirm",
                                "/api/v1/domains/*/versions/*/reject",
                                // Naming an outcome, and saying what one
                                // assembly's word means, decide when two
                                // experiences are each other's ingredients.
                                // Settling that two words are one outcome has
                                // no weaker form worth storing, so the alias
                                // route is here beside the confirmations.
                                "/api/v1/outcome-states/*/confirm",
                                "/api/v1/outcome-states/*/reject",
                                "/api/v1/outcome-states/*/aliases",
                                "/api/v1/outcome-states/bindings/*/confirm",
                                "/api/v1/outcome-states/bindings/*/reject",
                                // ADR-046 amendment 1: a pain, and an edge
                                // placing it, are a person's to decide. Merge
                                // has the authority of a confirm (§5). The
                                // register narrows each to the area's
                                // confirmer and refuses agents outright.
                                "/api/v1/pains/*/versions/*/confirm",
                                "/api/v1/pains/*/versions/*/reject",
                                "/api/v1/pains/*/archive",
                                "/api/v1/pains/*/merge",
                                // C-09: splitting a matched statement out of a pain is the inverse of a merge.
                                "/api/v1/pains/*/observations/*/split",
                                // ADR-090 amendment 2: answering a contest and
                                // ruling a pain core are a person's with
                                // authority over its area; the service narrows
                                // and refuses agents and the contest's raiser.
                                "/api/v1/pains/*/contests/*/resolve",
                                "/api/v1/pains/*/core",
                                // 13 November 2026: a focused repair question
                                // to Helix is a person's with authority; the
                                // service refuses agents.
                                "/api/v1/pains/*/repairs",
                                "/api/v1/pain-relationships/*/confirm",
                                "/api/v1/pain-relationships/*/reject",
                                // The owner, 3 December 2026: unlinking a pain from
                                // an experience is a person's with authority over
                                // one of its areas; the service refuses agents.
                                "/api/v1/pain-relationships/*/unlink",
                                // ADR-059 (D-2): a component, and an experience
                                // placed in it, are a person's to decide. The
                                // register narrows each to the domain's
                                // confirmer and refuses agents outright.
                                "/api/v1/components/*/versions/*/confirm",
                                "/api/v1/components/*/versions/*/reject",
                                "/api/v1/components/*/compositions/*/confirm",
                                "/api/v1/components/*/compositions/*/reject",
                                // ADR-070: a transaction pattern and a service
                                // are a person's to decide. The registers
                                // narrow each to the domain's confirmer and
                                // refuse agents outright.
                                "/api/v1/transaction-patterns/*/versions/*/confirm",
                                "/api/v1/transaction-patterns/*/versions/*/reject",
                                "/api/v1/services/*/versions/*/confirm",
                                "/api/v1/services/*/versions/*/reject",
                                // ADR-071: a solution is decided by a person
                                // with authority over the pain's area; the
                                // register narrows and refuses agents.
                                "/api/v1/solutions/*/versions/*/confirm",
                                "/api/v1/solutions/*/versions/*/reject",
                                // BAIP-001 §6.3, D-3: a person with authority
                                // over the domain approves an Interaction
                                // Objective, or abandons it. The service
                                // narrows both to a person and the domain.
                                "/api/v1/objectives/*/versions/*/approve",
                                "/api/v1/objectives/*/versions/*/abandon",
                                // ADR-068: who approves each readiness aspect,
                                // and which class a capability speaks for, are
                                // a person's decisions. The services narrow the
                                // map to root authority and a binding to the
                                // class's fallback function, and refuse agents.
                                "/api/v1/aspect-authority/*/versions/*/confirm",
                                "/api/v1/aspect-authority/*/versions/*/reject",
                                "/api/v1/capabilities/*/class-binding/confirm",
                                "/api/v1/capabilities/*/class-binding/revoke",
                                // ADR-089: a person accepts a delivered build into
                                // service, and decides whether it relieved the
                                // pain. The services narrow both to a person with
                                // authority over the experience's areas.
                                "/api/v1/journeys/build-requests/*/live",
                                "/api/v1/console/journeys/build-requests/*/live",
                                // V149: issuing an experience's blueprint is the
                                // hand-off's first half, so the hand-off's
                                // authority; the service narrows it to the
                                // experience's areas and refuses agents.
                                "/api/v1/experiences/*/blueprints",
                                "/api/v1/journeys/build-outcomes/*/confirm",
                                "/api/v1/journeys/build-outcomes/*/reject",
                                "/api/v1/console/journeys/build-outcomes/*/confirm",
                                "/api/v1/console/journeys/build-outcomes/*/reject")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)

                        // Deciding an objective's exit criteria against a map
                        // changes and stores nothing: the read scope.
                        .requestMatchers(HttpMethod.POST, "/api/v1/objectives/*/versions/*/evaluate")
                            .hasAuthority("SCOPE_" + SCOPE_READ)

                        // ADR-046 amendment 1: proposing a pain or an edge.
                        // The catch-all below would say the same; named so
                        // the pain routes read in one place. Reads fall to
                        // the GET /api/** rule above (edrak.read).
                        .requestMatchers(HttpMethod.POST, "/api/v1/pains", "/api/v1/pains/*/versions",
                                "/api/v1/pain-relationships",
                                // ADR-090 amendment 2: a person contests a
                                // pain, or withdraws their own contest; the
                                // service refuses agents.
                                "/api/v1/pains/*/contests", "/api/v1/pains/*/contests/*/withdraw")
                            .hasAuthority("SCOPE_" + SCOPE_PROPOSE)

                        // ADR-070: proposing a transaction pattern or a
                        // service. Named so the routes read in one place.
                        .requestMatchers(HttpMethod.POST, "/api/v1/transaction-patterns", "/api/v1/services")
                            .hasAuthority("SCOPE_" + SCOPE_PROPOSE)
                        // ADR-071: proposing a solution against a pain.
                        .requestMatchers(HttpMethod.POST, "/api/v1/solutions")
                            .hasAuthority("SCOPE_" + SCOPE_PROPOSE)
                        // Fix 4 (ADR-074): a person asks EdrakQi to compose a
                        // candidate draft. It proposes nothing, but it may ask
                        // Helix about the draft's gaps, so it takes propose;
                        // the controller narrows it to a person.
                        .requestMatchers(HttpMethod.POST, "/api/v1/candidates/compose")
                            .hasAuthority("SCOPE_" + SCOPE_PROPOSE)

                        // ADR-074: a person opens or withdraws a negotiation;
                        // the service refuses an agent either act.
                        .requestMatchers(HttpMethod.POST, "/api/v1/negotiations", "/api/v1/negotiations/*/withdraw")
                            .hasAuthority("SCOPE_" + SCOPE_PROPOSE)

                        // Validating a document changes nothing and stores
                        // nothing, so it needs only the read scope: an author
                        // should be able to check their work before they have
                        // anywhere to put it.
                        .requestMatchers(HttpMethod.POST, "/api/v1/assemblies/validate")
                            .hasAuthority("SCOPE_" + SCOPE_READ)

                        // A critique judges a design and changes none, but it
                        // records a CRT- report under the caller's name, so it
                        // takes the propose scope like any other write. An
                        // agent that may propose can still check its own work
                        // before asking anyone to confirm it.
                        .requestMatchers(HttpMethod.POST, "/api/v1/experiences/*/critique")
                            .hasAuthority("SCOPE_" + SCOPE_PROPOSE)
                        // External enrichment: asking an outside advisor for
                        // similar experiences proposes what it says, in the
                        // caller's name, so it takes the propose scope.
                        .requestMatchers(HttpMethod.POST, "/api/v1/experiences/*/enrichments",
                                "/api/v1/enrichments/manufacture")
                            .hasAuthority("SCOPE_" + SCOPE_PROPOSE)
                        .requestMatchers(HttpMethod.POST, "/api/v1/admin/**")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // Sealing a conversation fixes what a session's
                        // evidence is (ADR-036). A validator's act: the
                        // agent whose proposals cite the transcript may not
                        // be the one who decides what the transcript says.
                        .requestMatchers(HttpMethod.POST, "/api/v1/sources/conversations")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // ARP-001 WP1: sealing a session's transcript is the
                        // same act; the service narrows it to a human.
                        .requestMatchers(HttpMethod.POST, "/api/v1/sessions/*/seal", "/api/v1/sessions/seals")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // BAIP-001 (ADR-055): sealing a directed session is the
                        // same act; restoring an agent's right to drive after
                        // EOC-001 art. 14 suspended it is a person's review.
                        .requestMatchers(HttpMethod.POST, "/api/v1/directed-sessions/*/seal",
                                "/api/v1/directed-sessions/agents/*/restore")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // Consent withdrawn: reported by the agent that held the
                        // session (propose) or by a validator on the expert's
                        // behalf. The service narrows it to those two.
                        .requestMatchers(HttpMethod.POST, "/api/v1/directed-sessions/*/withdraw")
                            .hasAnyAuthority("SCOPE_" + SCOPE_PROPOSE, "SCOPE_" + SCOPE_VALIDATE)
                        // BAIP-001 §12A.2 (ADR-057): a person with authority over
                        // the area qualifies or withdraws an opportunity, never an
                        // agent; the service narrows it to a person and the area
                        // (or the CROSS_DOMAIN scope). Take-up, decline and built
                        // are Labeeb's, with propose, by the catch-all below.
                        .requestMatchers(HttpMethod.POST, "/api/v1/opportunities/*/qualify",
                                "/api/v1/opportunities/*/withdraw", "/api/v1/opportunities/evaluate")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // BAIP-001 §17 (ADR-058): a person starts a certification run, has
                        // it evaluated, signs it or revokes it; never an agent. The
                        // service narrows each to a person with authority over the
                        // run's area. D-6: a person reviews a consent-withdrawal flag.
                        .requestMatchers(HttpMethod.POST, "/api/v1/certifications", "/api/v1/certifications/*/evaluate",
                                "/api/v1/certifications/*/sign", "/api/v1/certifications/*/revoke",
                                "/api/v1/directed-sessions/*/consent-flags/review")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // ARP-001 WP4: the signature. A grant lets a session's
                        // agent execute for the human who issued it; deferring
                        // is a validator's disposition.
                        .requestMatchers(HttpMethod.POST, "/api/v1/sessions/*/grants", "/api/v1/sessions/grants/*/revoke",
                                "/api/v1/reviews/defer")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // The console chat: a person teaching EdrakQi through
                        // conversation (ADR-035), which proposes and never
                        // confirms — so opening one takes the propose scope.
                        // The chat's own credential is the IdP's by exchange
                        // (or a local key in development), never the person's.
                        // Talking in it is reading — the agent writes under
                        // its own credential, through /mcp.
                        .requestMatchers(HttpMethod.POST, "/api/v1/console/chats")
                            .hasAuthority("SCOPE_" + SCOPE_PROPOSE)
                        // Agent conversations (ELCP-001): an agent holding propose talks with EdrakQi.
                        .requestMatchers(HttpMethod.POST, "/api/v1/agent-chats", "/api/v1/agent-chats/*/messages",
                                "/api/v1/agent-chats/*/begin", "/api/v1/agent-chats/*/close")
                            .hasAuthority("SCOPE_" + SCOPE_PROPOSE)
                        // The MCP directory: reading it is reading; registering, testing and
                        // calling a foreign server are a validator's deliberate acts.
                        .requestMatchers(HttpMethod.POST, "/api/v1/mcps", "/api/v1/mcps/*/discover",
                                "/api/v1/mcps/*/call", "/api/v1/mcps/*/credential",
                                "/api/v1/console/mcps", "/api/v1/console/mcps/*/discover",
                                "/api/v1/console/mcps/*/call", "/api/v1/console/mcps/*/credential")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.PUT, "/api/v1/mcps/*", "/api/v1/mcps/*/consult",
                                "/api/v1/console/mcps/*", "/api/v1/console/mcps/*/consult")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/mcps/*", "/api/v1/mcps/*/credential",
                                "/api/v1/console/mcps/*", "/api/v1/console/mcps/*/credential")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        // Testing Helix's connection calls out, as testing an MCP does: the
                        // same deliberate act; the service narrows it to a person.
                        .requestMatchers(HttpMethod.POST, "/api/v1/helix/connection/test")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.POST, "/api/v1/console/chats/*/messages",
                                "/api/v1/console/chats/*/begin", "/api/v1/console/chats/*/close")
                            .hasAuthority("SCOPE_" + SCOPE_READ)
                        // Renaming or removing one's own conversation: the owner's act (ownership is checked in the service).
                        .requestMatchers(HttpMethod.PUT, "/api/v1/console/chats/*", "/api/v1/agent-chats/*")
                            .hasAuthority("SCOPE_" + SCOPE_READ)
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/console/chats/*", "/api/v1/agent-chats/*")
                            .hasAuthority("SCOPE_" + SCOPE_READ)
                        // Recall is a read expressed as a POST, because a
                        // question is a body rather than a URL. It takes the
                        // read scope, not the propose scope the other POSTs do.
                        .requestMatchers(HttpMethod.POST, "/api/v1/recall")
                            .hasAuthority("SCOPE_" + SCOPE_READ)
                        // ADR-086: confirming or retiring a capability, and deciding a capability gap, are a
                        // person's acts; the services narrow them to the owner function or root authority.
                        .requestMatchers(HttpMethod.POST, "/api/v1/isc-capabilities/*/confirm",
                                "/api/v1/isc-capabilities/*/retire", "/api/v1/isc-capabilities/*/held-change/accept",
                                "/api/v1/isc-capabilities/*/held-change/decline", "/api/v1/capability-gaps/*/accept",
                                "/api/v1/capability-gaps/*/resolve", "/api/v1/capability-gaps/*/decline")
                            .hasAuthority("SCOPE_" + SCOPE_VALIDATE)
                        .requestMatchers(HttpMethod.POST, "/api/**").hasAuthority("SCOPE_" + SCOPE_PROPOSE)
                        .anyRequest().authenticated();
                })
                // ADR-058: an agent turned away here is audited ACCESS_DENIED (B-13 reads it); the answer is unchanged.
                .oauth2ResourceServer(oauth2 -> oauth2.accessDeniedHandler(agentDenials).jwt(jwt -> {
                }));
        return http.build();
    }

    /**
     * A signed-in person, whatever their scopes; never an agent (ADR-092). A
     * token naming an {@code agent_id} is an agent's, as
     * {@link CallerIdentityResolver} reads it. Used where a scope cannot say who
     * may pass, because the record decides: the service then decides again.
     */
    private static org.springframework.security.authorization.AuthorizationManager<
            org.springframework.security.web.access.intercept.RequestAuthorizationContext> aPerson() {
        return (authentication, context) -> {
            var who = authentication.get();
            var person = who instanceof org.springframework.security.oauth2.server.resource.authentication
                    .JwtAuthenticationToken token
                    && token.isAuthenticated()
                    && !StringUtils.hasText(token.getToken().getClaimAsString(CallerIdentityResolver.CLAIM_AGENT_ID));
            return new org.springframework.security.authorization.AuthorizationDecision(person);
        };
    }

    /**
     * The MCP endpoint (section 16.1).
     *
     * <p>Machine identity over the same bearer tokens as everything else: an
     * agent calling a tool is the same kind of caller as an agent calling the
     * REST API, and section 17 requires every MCP call to be attributed to a
     * registered identity. The read scope is the floor; each tool then applies
     * its own authority rules, so propose_knowledge still needs the propose
     * scope and no tool can validate anything.
     */
    @Bean
    @org.springframework.core.annotation.Order(1)
    SecurityFilterChain mcpFilterChain(HttpSecurity http, ConsoleAccountProperties consoleAccounts) throws Exception {
        if (consoleAccounts.enabled()) {
            // A token whose password must change does nothing over MCP at all.
            http.addFilterAfter(new MustChangePasswordFilter(java.util.Set.of(), response ->
                    writeJsonRpc(response, 403, -32001, "This credential may do nothing on EdrakQi until its "
                            + "password is changed in the console.")), BearerTokenAuthenticationFilter.class);
        }
        http
                .securityMatcher("/mcp/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .anyRequest().hasAuthority("SCOPE_" + SCOPE_READ))
                // On the resource server itself, not on exceptionHandling: the
                // bearer filter answers a bad token where it stands, with its
                // own entry point, and never reaches the outer handler.
                .oauth2ResourceServer(oauth2 -> oauth2
                        .authenticationEntryPoint(MCP_SAYS_WHY)
                        .accessDeniedHandler((request, response, denied) ->
                                writeJsonRpc(response, 403, -32001,
                                        "This credential may read nothing on EdrakQi: it is missing the '"
                                                + SCOPE_READ + "' scope."))
                        .jwt(jwt -> {
                        }));
        return http.build();
    }

    /**
     * An MCP caller is told why it was turned away, in the body.
     *
     * <p>An expired token left EdrakQi with 401 and an empty body — the reason
     * sat in the {@code WWW-Authenticate} header, which an MCP client does not
     * surface. Labeeb's team counted 43 of 316 {@code relationship_open} calls
     * (14 %) coming back as "an error result with no text", and could not tell
     * a wrong envelope from a credential that had run out (B2, 27 September).
     * {@code relationship_open} takes the whole share because it is the first
     * call of a session, so an expired token lands there.
     */
    private static final org.springframework.security.web.AuthenticationEntryPoint MCP_SAYS_WHY =
            (request, response, failure) -> writeJsonRpc(response, 401, -32000,
                    "EdrakQi did not accept this credential: " + reason(failure)
                            + " Obtain a fresh token for your client and call again.");

    private static String reason(org.springframework.security.core.AuthenticationException failure) {
        var said = failure == null ? null : failure.getMessage();
        if (said == null || said.isBlank()) {
            return "no bearer token was presented.";
        }
        var plain = said.toLowerCase(java.util.Locale.ROOT);
        if (plain.contains("full authentication is required") || plain.contains("authentication is required")) {
            return "no bearer token was presented.";
        }
        if (plain.contains("expired")) {
            return "the token has expired.";
        }
        if (plain.contains("malformed") || plain.contains("decode")) {
            return "the token could not be read as a JWT.";
        }
        if (plain.contains("issuer") || plain.contains("audience")) {
            return "the token was issued for somewhere else.";
        }
        return "the token was rejected.";
    }

    /**
     * A refusal shaped like the protocol the caller is speaking, so it reaches
     * the client as a message rather than as an empty body.
     */
    private static void writeJsonRpc(jakarta.servlet.http.HttpServletResponse response, int status,
                                     int code, String said) throws java.io.IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":" + code
                + ",\"message\":" + quote(said) + "}}");
    }

    private static String quote(String said) {
        var out = new StringBuilder("\"");
        for (var c : said.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                default -> out.append(c < 0x20 ? ' ' : c);
            }
        }
        return out.append('"').toString();
    }

    /**
     * Actuator authenticates with the same bearer tokens as the API.
     *
     * <p>One identity model rather than two. HTTP basic here would need a
     * second set of credentials that Spring Boot does not even create once a
     * resource server is on the classpath — the {@code spring.security.user.*}
     * properties are silently ignored in that case, which is a worse failure
     * than requiring a token.
     *
     * <p>Liveness and readiness stay open: a probe that needs a credential is a
     * probe that reports the service down whenever the identity provider is.
     */
    @Bean
    SecurityFilterChain actuatorFilterChain(HttpSecurity http, ConsoleAccountProperties consoleAccounts)
            throws Exception {
        if (consoleAccounts.enabled()) {
            http.addFilterAfter(new MustChangePasswordFilter(java.util.Set.of(), response -> response.sendError(403)),
                    BearerTokenAuthenticationFilter.class);
        }
        http
                .securityMatcher("/actuator/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(jwt -> {
                }));
        return http.build();
    }

    /**
     * The ingestion console: static assets only, and only when switched on.
     *
     * <p>Serving a page is not the same as granting access to anything. This
     * chain permits the HTML and nothing else — every API call the page makes
     * goes back through {@link #apiFilterChain} carrying a bearer token, and is
     * authorized identically to the same call made by curl or by an agent. The
     * console holds no privilege of its own and cannot be used to reach data a
     * token would not already reach. It is a client, not a back door.
     *
     * <p>It is also off unless asked for. A UI is a new externally reachable
     * surface, and one that appears by default in a deployed environment
     * because somebody upgraded is the kind of thing a security review is
     * entitled to be annoyed about. Set {@code edrak.console.enabled=true}.
     *
     * <p>Ordered ahead of nothing and matching only {@code /console/**}, so it
     * cannot widen any other chain: a request to {@code /api} never reaches it.
     */
    @Bean
    @ConditionalOnProperty(prefix = "edrak.console", name = "enabled", havingValue = "true")
    SecurityFilterChain consoleFilterChain(HttpSecurity http,
            @org.springframework.beans.factory.annotation.Value(
                    "${edrak.console.oidc.issuer:${spring.security.oauth2.resourceserver.jwt.issuer-uri:}}")
            String issuer, ConsoleAccountProperties consoleAccounts) throws Exception {
        var csp = consoleContentSecurityPolicy(consoleConnectSrc(issuer), consoleAccounts.googleEnabled());
        http
                .securityMatcher("/console/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .headers(headers -> headers
                        // The page loads its own inline styles and script and
                        // reaches nothing off-origin but the identity provider.
                        // Saying so in a header means a future edit that adds a
                        // remote script fails visibly rather than quietly
                        // shipping one.
                        .contentSecurityPolicy(policy -> policy.policyDirectives(csp)));
        return http.build();
    }

    static final String GOOGLE_ACCOUNTS = "https://accounts.google.com";

    /**
     * The console page's policy. Google sign-in (ADR-051 §6) loads Google
     * Identity Services' script and stylesheet, draws its button in a frame and
     * calls back to Google, so {@code https://accounts.google.com} joins exactly
     * those four directives when a client id is configured. Without one the
     * policy is, character for character, what it was before accounts.
     */
    static String consoleContentSecurityPolicy(String connectSrc, boolean googleSignIn) {
        var google = googleSignIn ? " " + GOOGLE_ACCOUNTS : "";
        return "default-src 'self'; style-src 'self' 'unsafe-inline'" + google + "; "
                + "script-src 'self' 'unsafe-inline'" + google + "; img-src 'self' data:; "
                + (googleSignIn ? "frame-src " + GOOGLE_ACCOUNTS + "; " : "")
                + "connect-src " + connectSrc + google + "; form-action 'none'; "
                + "frame-ancestors 'none'; base-uri 'none'";
    }

    /**
     * Where the console page may send a request: its own origin, and the
     * configured identity provider's origin when there is one.
     *
     * <p>Signing in with PKCE is the page's own work: it fetches the issuer's
     * discovery document and posts the code, and later the refresh token, to
     * the token endpoint. Under {@code connect-src 'self'} each of those is
     * refused when the IdP is on another origin, which in a deployment it
     * always is, so OIDC sign-in could not complete. The issuer's origin is
     * added and nothing more: no path, no wildcard, and no origin at all when
     * no issuer is configured (the token box needs none). An issuer that is
     * not an absolute http(s) URL with a plain host adds nothing.
     */
    static String consoleConnectSrc(String issuer) {
        var origin = originOf(issuer);
        return origin == null ? "'self'" : "'self' " + origin;
    }

    private static String originOf(String issuer) {
        if (issuer == null || issuer.isBlank()) {
            return null;
        }
        try {
            var uri = java.net.URI.create(issuer.strip());
            var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
            if (!(scheme.equals("https") || scheme.equals("http")) || uri.getHost() == null
                    || uri.getRawUserInfo() != null) {
                return null;
            }
            var host = uri.getHost().toLowerCase(java.util.Locale.ROOT);
            // A CSP source is a list separated by spaces and semicolons: a host
            // carrying anything but host characters must not reach the header.
            if (!host.matches("[a-z0-9.\\-]+|\\[[0-9a-f:.]+\\]")) {
                return null;
            }
            return scheme + "://" + host + (uri.getPort() >= 0 ? ":" + uri.getPort() : "");
        } catch (IllegalArgumentException notAUri) {
            return null;
        }
    }

    /**
     * Development-only symmetric decoder so the service can be exercised
     * without the enterprise OIDC provider. Guarded by an explicit property so
     * it cannot be switched on by accident in a deployed environment.
     */
    @Bean
    @ConditionalOnProperty(prefix = "edrak.security.local-jwt", name = "enabled", havingValue = "true")
    @ConditionalOnProperty(prefix = "edrak.console.accounts", name = "enabled", havingValue = "false",
            matchIfMissing = true)
    JwtDecoder localJwtDecoder(EdrakSecurityProperties properties,
                               org.springframework.beans.factory.ObjectProvider<com.isc.edrak.access.AgentKeyService> agentKeys) {
        return buildLocalJwtDecoder(properties, agentKeys);
    }

    private static JwtDecoder buildLocalJwtDecoder(EdrakSecurityProperties properties,
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.access.AgentKeyService> agentKeys) {
        var secret = properties.localJwt().secret();
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException(
                    "edrak.security.local-jwt.secret must be at least 32 bytes when local JWT is enabled.");
        }
        var key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        var decoder = NimbusJwtDecoder.withSecretKey(key).build();
        // A revoked agent key is refused on the next request, not at expiry.
        // Tokens minted elsewhere (dev-token.sh) carry no jti and pass through;
        // resolved lazily so the decoder does not depend on the data layer at
        // construction.
        decoder.setJwtValidator(new org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator<>(
                org.springframework.security.oauth2.jwt.JwtValidators.createDefault(),
                jwt -> {
                    var service = agentKeys.getIfAvailable();
                    if (service != null && service.isRevoked(jwt.getId())) {
                        return org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.failure(
                                new org.springframework.security.oauth2.core.OAuth2Error(
                                        "invalid_token", "This agent key has been revoked.", null));
                    }
                    return org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.success();
                }));
        return decoder;
    }

    /**
     * With console accounts enabled, the one decoder routes by issuer (ADR-051
     * §4): {@code edrak-console} to the accounts decoder, everything else to
     * the decoder that exists without accounts — the local one when local JWT
     * is on, otherwise the one Boot would have built from
     * {@code spring.security.oauth2.resourceserver.jwt.*}. Boot backs off once
     * this bean exists, so that decoder is rebuilt here as Boot builds it
     * (issuer discovery deferred to the first token, issuer and audience
     * validated).
     */
    @Bean
    @ConditionalOnProperty(prefix = "edrak.console.accounts", name = "enabled", havingValue = "true")
    JwtDecoder consoleAccountRoutingJwtDecoder(
            ConsoleAccountProperties consoleAccounts, EdrakSecurityProperties properties,
            org.springframework.beans.factory.ObjectProvider<ConsoleAccounts> accounts,
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.access.AgentKeyService> agentKeys,
            org.springframework.beans.factory.ObjectProvider<OAuth2ResourceServerProperties> resourceServer,
            org.springframework.beans.factory.ObjectProvider<JwkSetUriJwtDecoderBuilderCustomizer> customizers,
            org.springframework.beans.factory.ObjectProvider<OAuth2TokenValidator<Jwt>> additionalValidators) {
        requireUsableSigningSecret(consoleAccounts, properties);
        JwtDecoder existing = properties.localJwt().enabled()
                ? buildLocalJwtDecoder(properties, agentKeys)
                : identityProviderDecoder(resourceServer.getIfAvailable(), customizers,
                        additionalValidators.orderedStream().toList());
        return new ConsoleAccountJwtDecoder(
                ConsoleAccountJwtDecoder.accountsDecoder(consoleAccounts.signingSecret(), accounts), existing);
    }

    /** Fails startup when the accounts' signing secret is short, absent, or the development one. */
    static void requireUsableSigningSecret(ConsoleAccountProperties consoleAccounts, EdrakSecurityProperties properties) {
        var secret = consoleAccounts.signingSecret();
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("edrak.console.accounts.signing-secret (EDRAK_CONSOLE_ACCOUNT_SECRET) "
                    + "must be at least 32 bytes when console accounts are enabled.");
        }
        if (secret.equals(properties.localJwt().secret())) {
            throw new IllegalStateException("edrak.console.accounts.signing-secret must differ from "
                    + "edrak.security.local-jwt.secret: a token signed with the development secret could "
                    + "otherwise pass as a console account's.");
        }
    }

    /** The decoder Boot's resource-server auto-configuration builds from a JWK set URI or an issuer URI. */
    private static JwtDecoder identityProviderDecoder(OAuth2ResourceServerProperties resourceServer,
            org.springframework.beans.factory.ObjectProvider<JwkSetUriJwtDecoderBuilderCustomizer> customizers,
            java.util.List<OAuth2TokenValidator<Jwt>> additionalValidators) {
        var jwt = resourceServer == null ? null : resourceServer.getJwt();
        var jwkSetUri = jwt == null ? null : jwt.getJwkSetUri();
        var issuerUri = jwt == null ? null : jwt.getIssuerUri();
        if (StringUtils.hasText(jwkSetUri)) {
            var builder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri);
            builder.jwsAlgorithms(algorithms -> jwt.getJwsAlgorithms().forEach(name -> {
                var algorithm = SignatureAlgorithm.from(name);
                if (algorithm == null) {
                    throw new IllegalStateException(
                            "spring.security.oauth2.resourceserver.jwt.jws-algorithms: unknown algorithm " + name);
                }
                algorithms.add(algorithm);
            }));
            return buildIdentityProviderDecoder(builder, jwt, customizers, additionalValidators);
        }
        if (StringUtils.hasText(issuerUri)) {
            return new SupplierJwtDecoder(() -> buildIdentityProviderDecoder(
                    NimbusJwtDecoder.withIssuerLocation(issuerUri), jwt, customizers, additionalValidators));
        }
        throw new IllegalStateException("Console accounts are enabled but no other decoder is configured: enable "
                + "edrak.security.local-jwt or set spring.security.oauth2.resourceserver.jwt.issuer-uri.");
    }

    private static JwtDecoder buildIdentityProviderDecoder(NimbusJwtDecoder.JwkSetUriJwtDecoderBuilder builder,
            OAuth2ResourceServerProperties.Jwt jwt,
            org.springframework.beans.factory.ObjectProvider<JwkSetUriJwtDecoderBuilderCustomizer> customizers,
            java.util.List<OAuth2TokenValidator<Jwt>> additionalValidators) {
        customizers.orderedStream().forEach(customizer -> customizer.customize(builder));
        var decoder = builder.build();
        var validators = new java.util.ArrayList<OAuth2TokenValidator<Jwt>>();
        if (jwt.getIssuerUri() != null) {
            validators.add(new JwtIssuerValidator(jwt.getIssuerUri()));
        }
        var audiences = jwt.getAudiences();
        if (audiences != null && !audiences.isEmpty()) {
            validators.add(new JwtClaimValidator<java.util.List<String>>(JwtClaimNames.AUD,
                    claim -> claim != null && !java.util.Collections.disjoint(claim, audiences)));
        }
        validators.addAll(additionalValidators);
        decoder.setJwtValidator(validators.isEmpty() ? JwtValidators.createDefault()
                : JwtValidators.createDefaultWithValidators(validators));
        return decoder;
    }
}
