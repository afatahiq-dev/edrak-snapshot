# EdrakQi: what it is, and how this code is organised

This document is for anyone reading the EdrakQi source without the people who built it. It explains what the system is for, the ideas the code is built around, how the parts fit, and where to start reading.

---

## 1. In one paragraph

EdrakQi is the **experience manufacturer** of ISC, an enterprise that runs a platform of digital capabilities (payments, records, identity, notifications, and so on). EdrakQi listens, through AI agents, to the **pains** people meet in everyday interactions with a service, a merchant or an institution. It identifies which pain is the **core pain**, then designs and governs the **experience** that removes it, built only from capabilities ISC actually provides. It does not build apps itself. It holds the canonical record (pains, experiences, knowledge, decisions, who said what), drives agents to fill in what is missing, asks an external advisor for evidence, and hands a qualified design over to the agent that builds it. Everything it holds is governed: proposed by someone, confirmed by an authority, traceable to its source, and never promoted by itself.

## 2. Why it exists: the charter

The charter is enforced in code (`session/EdrakCharter`) and opens every agent session and console conversation. It has three movements:

> **Empathise → Identify → Remove.**
> Empathise with the pain in an interaction experience, identify the core pain, and manufacture the optimal experience that removes it, built on ISC's capabilities, according to ISC's vision, within the ISC Constitution.

A feature belongs in EdrakQi only if it moves an experience from core pain towards manufacture: its facets, its services, its transaction patterns, its negotiation, its build. This is the yardstick behind most design decisions in the code.

## 3. The ecosystem: who talks to EdrakQi

EdrakQi is a server. It has no conversational front end of its own for the public. It is reached by:

| Party | Role | How it connects |
|---|---|---|
| **Labeeb** | Customer-facing agent. Meets people who feel a pain in an experience (for example over WhatsApp), reveals the pain with evidence, fills in the experience's facets from the user's side, proposes solutions, and **builds** the experience as a mini-app or app. | MCP (Streamable HTTP), its own OAuth client |
| **Nawaar** | Domain-facing agent. Works with **domain experts** to break a domain (health, food, housing, transport, entertainment, …) into experiences, services and, above all, **transaction patterns**. It keeps the area's pain list. | MCP, its own client |
| **Helix** | External advisor (an LLM service). Weighs whether a pain is real and core, brings experiences designed elsewhere in the world that remove similar pains, drafts facets, and judges proposed links. Its word is advice with a fixed weight (0.5). Some confirmations are delegated to it by explicit owner rulings, and each is recorded as Helix's judgement. | Outbound HTTP API, one run at a time, with allowances and retries |
| **LabeebLLM** | ISC's own language model, used by default for EdrakQi's own conversations and drafting. Other providers (Anthropic, OpenAI-compatible) can be selected with approval. | MCP or HTTP |
| **People** | The Knowledge Office (top authority), domain experts, validators and capability owners. They confirm, reject, merge and decide on the web console. | REST API (`/api/v1`) behind Keycloak/JWT |

EdrakQi also reaches out to other MCP servers (capability servers and enterprise agents) registered on the console's Connectors page (`ecosystem/`). It signs in to one with a bearer, as its own agent identity, or as an OAuth client: it fetches its own token by the client credentials grant and holds it in memory only. Since V192 one OAuth client can be saved once and shared by several MCPs that use the same credentials (`mcp_oauth_client`), each MCP asking for its own scope where it needs one; the secret is sealed under the instance's key, never returned, and changed once for all of them.

The agents propose; people (or Helix, where delegated) confirm. **An agent never signs.**

## 4. The things EdrakQi holds

Every canonical object has a public identifier with a prefix, is **versioned** (a change is a new version, never an overwrite; since V187 the database itself refuses an `UPDATE` that changes a version row's content, letting only its lifecycle columns move), and moves through a lifecycle, typically `PROPOSED → CONFIRMED`, or `REJECTED`, `WITHDRAWN`, `ARCHIVED`, `MERGED` or `SUPERSEDED`.

| Prefix | Object | What it is |
|---|---|---|
| `PAIN-` | Pain | A pain in a person's own words, held as testimony, with the area it belongs to, who felt it and its evidence. Weighed (real? core? how severe?). Pains of the same meaning can be merged by a person. An agent's pain is confirmed only on words the person said in that session. A statement joined to a pain by wording alone can be declined by the agent (`distinctFrom`) or split back out by a person into a pain of its own (V190). |
| `EXP-` | Experience | The designed interaction that removes one or more pains. Judged whole only when every **facet** (who, trigger, journey, money flow, trust, disputes, metric, principles, …) is on the record. |
| `TXP-` | Transaction pattern | The parties, flows and obligations of a transaction (who pays whom, when, against what). Considered the real value of a domain breakdown. |
| `SVC-` | Service | A service an experience is composed of. |
| `ASM-` | Assembly | An experience's design in the Experience Assembly Language (EAL): steps, the capabilities each uses, and the gaps. |
| `SOL-` | Solution | A solution proposed for a pain. |
| `NEG-` | Negotiation | An experience negotiated between EdrakQi and an agent: offers, counters and agreement. |
| `KN-` | Knowledge | Governed enterprise knowledge, recalled by agents before deciding. |
| `PSN-` | Persona | Who the experience serves (bakery owner, restaurant, merchant, …). |
| `DOM-` | Domain / area | A business area (`fmcg-distribution`, `food-surplus`, …), confirmed before it holds pains. |
| `CAP-` / `CPS-` | Capability / composition | What ISC can actually do, with an owner and a confirmed state. An experience may rely only on confirmed ISC capabilities, and an unowned gap blocks delivery. A confirmed capability is not rewritten by its announcer: a changed name or description is held until its decider accepts it (V188). |
| `SUG-` | Suggestion | An idea from Helix (a pain, an experience seen elsewhere, a pattern). Never on the record by itself; an agent takes it to people, and it is cited as `inspiredBy` when someone affirms it. |
| `DEC-`, `REL-`, `ENR-`, `PRR-`, `KRQ-`, `HYP-`, `CHA-`, `GRT-`, … | Decisions, relationships, Helix enrichments, pain-revelation requests, requests to Nawaar, hypotheses, challenges, access grants | The working objects of the manufacturing line. |
| `SES-` | Session | One agent relationship (a conversation with Labeeb or Nawaar), with its events, turns and wind-down (active → suspended → closing → closed; a closed session is never reopened). A recorded turn is never rewritten or deleted, and a person's words always name who put them on the record (V189). |

Relationships between them form a typed graph (`graph/RelationshipType`): a pain is `FELT_IN` an experience and `REVEALED_BY` its source; a design `REMOVES` a pain; an experience is `COMPOSED_OF` services, `ASSEMBLED_FROM` capabilities, `GOVERNED_BY` principles and `IN_DOMAIN` an area; knowledge `SUPPORTS` or `CONTRADICTS` knowledge; and so on.

## 5. The manufacturing line

The lifecycle the code implements, end to end:

1. **Heard.** Labeeb reports an experience that failed a person. EdrakQi issues a pain-revelation request, and Labeeb files the pain (`propose_pain`) with the person's words as evidence. Intake matches it against the area's pain list. It is either the same pain (testimony is added), a pain not on the list (filed new), or a correction.
2. **Weighed.** A pain not on the list goes to Helix to be weighed: is it real, is it core, how severe? By owner ruling, a pain weighed real and core is confirmed.
3. **Linked.** The pain is linked to the experience it is felt in. Links confirm automatically when their evidence holds, or by Helix's judgement.
4. **Composed.** EdrakQi composes or re-draws an experience design from the confirmed core pains and the ISC capabilities that exist. It asks Nawaar for missing domain kernels and Helix for facet drafts.
5. **Insisted.** EdrakQi tracks which facets are missing and keeps asking the agents for them. It does not give up on a missing part.
6. **Criticised.** The Experience Critic checks the design against the ISC Experience Constitution (EOC-001) and reports each violation with its evidence.
7. **Negotiated.** The experience is negotiated with the agent (`negotiation_*`).
8. **Gated and handed over.** A readiness gate checks the design: every facet, a confirmed transaction pattern, every capability ISC-confirmed, and every gap owned. When it passes, the design goes to Labeeb as a build request (`build_request`, builder callbacks). A person may hand over without a PASS only by giving a reason, which is recorded and reported (`edrak.handover.gate-mode`, `REQUIRE_REASON` on production; a mandatory requirement is never overridden).
9. **Delivered and learned.** Build outcomes, episodes and outcome measurements flow back. A build goes LIVE only when a person accepts it, every gap ISC closes is resolved, and the experience still stands as it was handed over: the same confirmed version, every facet covered, a confirmed transaction pattern, every step on a capability not retired (`BuildDeliveryService`; switch `edrak.delivery.live-rechecks`). Learnings are proposed from evidence and never promote themselves.

Many stages have **switches** and run first in **dry-run or shadow mode**: they record what they would have done without changing anything, until the owner switches them on. In dry run nothing acts on their behalf either: while the capability authority (ADR-068) is in dry run, no capability or fallback function decides an aspect; a stage switched off takes no answer (kernel requests refuse `KERNEL_REQUESTS_OFF`).

## 6. Governance: what keeps it honest

- **No experience without a pain.** The owner's rule (11 December 2026), not to be violated: EdrakQi manufactures no experience before a pain is identified. Every version of an experience must name the registered pains (`PAIN-`, proposed or confirmed) it removes, or belong to an experience that already has a live pain; each named pain is linked to it (`REMOVES`) in the same transaction, and a version with none is refused `PAIN_REQUIRED` (`experience.PainFirst`, switch `edrak.experience.pain-first.required`, default on). Composition names its core pain, and a negotiated draft the pains it was made from. Confirming a version of an experience with no live pain is refused, so experiences recorded before the rule are held until their pain is found (`GET /api/v1/experiences/without-pain`). On start, `composition.ComposedPainLinks` links each composed experience to the core pain it was composed from where nothing did. An experience's pain facet is covered only by a pain on the record, never by cited knowledge alone. EdrakQi then goes after each held experience's pain itself (`pain.revelation.HeldExperiencePains`, hourly, switch `edrak.experience.pain-first.ask-held`, default on): Nawaar and Labeeb are each sent a pain revelation request (`PRR-`, occasion `NO_PAIN`) in their session for the experience's area, at most three a session a day, to ask the people they serve and bring the pain in those people's words (`edrak.propose_pain` with `answersRequest`), which links it and lifts the hold; Helix is asked for experiences like it and their pains where it has suggested none, and its suggestions are named to the agents as questions, never as the answer. An unanswered request lapses and is made again a week later; once one agent's answer finds the pain, the other's request is settled.
- **Nothing promotes itself.** Every change is a proposal with a proposer, and confirmation is an authority's act. Each object keeps its full version history and provenance (`provenance/`, `trace_provenance`).
- **Authority.** An authority map says who may confirm what in which area: the Knowledge Office over everything, domain experts over their area's pains and knowledge, and capability owners over capabilities (`aspectauthority/`, `governance/`, `authorityshadow/`). Specific owner rulings delegate some confirmations to Helix. Each such confirmation is recorded under Helix's name with the verdict it rests on (basis and `ENR-` reference); when Helix confirms a new domain, any older proposal it overtakes is closed citing that same verdict, with its own audit entry.
- **The Constitution.** EOC-001 (`constitution/`) is a versioned set of principles. Amending it is itself a governed act with notice. The critic enforces it.
- **Testimony versus reading.** A person's words are evidence. An agent speaking for itself is not. EdrakQi distinguishes the two in every turn it stores. Whose testimony a business agent's session is (`session/attribution/`) comes from a person who attributed it, a handle the person linked through that agent, or a principal the agent's credential was issued to act for. A principal the agent names only on its own envelope is kept as what it said, and makes the session nobody's testimony (C-02). The proposer recorded on every write is the authenticated caller, never a value from the payload.
- **Classification and clearance.** Records carry a classification (PUBLIC → RESTRICTED). Callers see only what their clearance allows. Paths that send material to a model outside ISC are held to a ceiling, INTERNAL by default:
  - embedding for semantic projection (`ProjectionCeiling`, managed providers only);
  - requests to Helix (`edrak.enrichment.ceiling`);
  - the constitutional gate's model advice (`advice-ceiling`);
  - the console chat's conversation model, when it runs outside ISC (`OutboundChatCeiling`, F-014).

  **The console chat ceiling** applies by where the model runs. ISC's own providers (`edrak.console.chat.ceiling.own-providers`, `labeeb` by default) have no ceiling. The unified gateway (ADR-047) is whatever address a person sets, so it counts as ISC's own only while that address's host is on a list Compliance approves (`edrak.console.chat.ceiling.own-hosts`, an exact host or a `.domain` suffix; empty by default, so the gateway is held as outside). Any other provider, or one not named, is held to `edrak.console.chat.ceiling.outside` (INTERNAL by default). It works by lowering the clearance a turn reads with, not by filtering the model's words: a person cleared above the ceiling reads through the chat as one cleared to it, so the checks that already refuse an uncleared reader withhold the same records. The conversation's calls to EdrakQi's own MCP tools carry the ceiling in the `X-Edrak-Clearance-Ceiling` header, which `CallerIdentityResolver` uses only to lower a clearance; an unreadable value lowers it to PUBLIC. A conversation already carried by ISC's own model cannot continue under an outside model for a reader cleared above the ceiling; the person is told to start a new chat. The calls that share the model are held the same way: chat titles, pain placement (`ModelPainPlacement`, which skips pains classified above the ceiling or not classified) and the Arabic translation pass (which falls back to the in-boundary translator). Production runs the chat on ISC's own model (LabeebLLM), so there the ceiling does not engage. Moving to an outside provider, raising the ceiling or naming a provider as ISC's own needs Knowledge Office approval.

  **Every outbound path holds the ceiling as it sends (C-10).** A person's words, which carry no classification of their own, are judged by their confidentiality marker (`Phrases.classificationOf`: "confidential", "off the record" and their Arabic equivalents make them CONFIDENTIAL). Under an outside provider:
  - a search question marked confidential is not embedded (`QueryCeiling`, which wraps the query cache; recall falls back to lexical and says why, with no breaker failure);
  - a Helix request is checked when the worker claims it, against the record as it stands then, not only when it was asked; one above the ceiling ends FAILED and nothing is sent (`EnrichmentWorker.ABOVE_CEILING`);
  - the core reaches the conversation model's ceiling through `common.ModelCeiling`, which `OutboundChatCeiling` implements: `ConsistencyCheck` shows only records within it and leaves a check it could not show whole to a person (UNRESOLVED, never CLEAR); `ModelDirectiveComposer` refuses an objective above it, withholds the marked names on a directed session's map and their grounding, and does not compose from a marked recent expert turn; `AreaFitOnOpen` and `LlmSemanticEvaluator` skip marked words; the gate's advice names evidence by count, not title, and a package with no classification counts as CONFIDENTIAL;
  - pain association and the pain index judge a heard pain by the most sensitive of its standing, its brought classification and its marker;
  - the Arabic pass is rendered only by an endpoint of kind LABEEB; the document extractor, when its candidate is an outside model, is held to `edrak.ingestion.extractor.ceiling` (INTERNAL);
  - startup refuses an outside embedding vendor not declared MANAGED_SERVICE, and a Helix feedback ceiling set above the request ceiling.

  An unclassified record is never sent outside. Production embeds through a managed provider, so `QueryCeiling` engages there; the chat runs on ISC's own model, so the conversation ceiling does not.
- **Audit.** Every read of people's conversations is recorded, by anyone but the agent that holds the conversation, before the words are served (C-11). A read by someone acting for the conversation's principal is `SESSION_READ`; a read across principals is `SESSION_READ_ACROSS_PRINCIPALS`, and the reader must state why (`X-Edrak-Read-Purpose`; without it the read is refused 428 `READ_PURPOSE_REQUIRED`, and the reason is kept on the audit row; switch `edrak.session.read-purpose.required`). Acts on a session are not asked for a reason; console chats, the Wire, a person's own channel conversations and sealed sources have their own read actions (`AuditActions` lists which actions are reads). The read-audit writer refuses a read whose row it cannot write. The **Wire** (`wire/`) logs every packet on every channel, and every agent action is in the activity log.
- **Standing rules** (`standingrule/`) can confirm routine knowledge automatically, per area. They run in dry-run first.

## 7. Memory and recall

- **PostgreSQL is canonical.** Every object, version, event and decision lives there. The schema is the Flyway migrations in `src/main/resources/db/migration` (at the time of this snapshot: 186 files numbered V001 to V192; V045, V090, V092, V093, V094 and V112 are unused numbers, which Flyway ignores).
- **A transactional outbox** (`outbox/`) projects changes to:
  - **Qdrant**, the semantic index: embeddings of knowledge and experiences, used for similarity recall. It is a projection and can be rebuilt from PostgreSQL.
  - **Neo4j**, the cognitive graph: nodes and typed relationships of the ontology, also rebuildable.
- **Hybrid recall** (`recall/`) interprets the intent, combines semantic, lexical and graph retrieval, ranks the results, detects conflicts, and answers in a fixed contract. It applies relevance floors calibrated per embedding profile, and it never returns something below the floor just to have an answer. The floor holds for every result returned, not only the best one (C-12): a nearer-ranked result that does not bear on the question is left out rather than offered to fill the answer, the answer says so, and the audit records each returned result's support and how many were left out (`AnswerabilityMeasure.bears`, switch `edrak.recall.floor-each-result`).
- **The perception is frozen.** The embedding profile and recall behaviour are versioned and measured (`geometry/`, `recallvalue/`, `semantic/`), so they don't drift silently.
- **A separate pain index** (`pain/semantic/`) matches pains said again in other words, in its own Qdrant collection, kept out of recall (it refuses at start-up to share the memory collection, under any configured name). It currently runs in shadow: it records what it would have matched without changing intake.

## 8. Interfaces

- **MCP server** (`mcp/`, Spring AI MCP, Streamable HTTP). This is how agents work with EdrakQi. It has 66 tools named `edrak.*`, grouped as follows:
  - **Relationship:** `relationship_open`, `relationship_resume`, `relationship_sync`, `relationship_close`, `session_events`, `identity`.
  - **Recall:** `recall`, `recall_experience`, `recall_pains`, `recall_transaction_patterns`, `recall_solutions`, `recall_suggestions`, `find_similar_experiences`.
  - **Proposal:** `propose_pain`, `propose_experience`, `propose_transaction_pattern`, `propose_service`, `propose_assembly`, `propose_solution`, `propose_knowledge`, `propose_persona`, `propose_learning`, `revise_pain`, `withdraw_proposal`.
  - **Negotiation and build:** `negotiation_agree`, `negotiation_counter`, `build_request`, `report_build`, `propose_build_outcome`.
  - **Record:** `record_episode`, `record_answer`, `record_decision`, `trace_provenance`, `critique_experience`, `get_constitution`.
- **REST API** (`api/`, about 470 OpenAPI paths under `/api/v1`) for the console and people: pains, experiences, reviews, authority, the Wire, agent conversations, reports.
- **Web console.** A separate front end, written in vanilla JS with no build step, in Arabic (Iraqi dialect) and English. It is not part of this snapshot. People use it to confirm, merge and decide, read agent conversations, and chat with EdrakQi. On every turn the chat is told what it has already put on the record in that conversation, each item as the record stands now (`console.context.ProducedStanding` reads the current state of the version it produced), so a confirmation or rejection made elsewhere, for example on the Personas page, reaches the next turn instead of the state the tool answered at the time. The same holds for every audience the conversation has named (`console.AudiencesNamed`: a `PSN-` reference in what was said, the code an audience was proposed with, the audience codes an experience was proposed for), read again each turn, the confirmed version first; one above the reader's clearance is left out, and a code the record holds no audience for is said to be one. A tool result longer than `edrak.console.chat.context.tool-result-max-chars` is cut once after its turn and keeps the length it lost.
- **Security** (`security/`, `access/`, `accounts/`). People sign in through Keycloak OIDC or console accounts. Agents use OAuth client credentials. Each chat has a scoped agent key, and token exchange is used where configured.
- **Outbound:** Helix (`enrichment/`), embedding providers (OpenRouter, Cohere, Voyage, Ollama), the builder callback to Labeeb (`buildercallback/`), and object storage (S3-compatible) for source documents (`ingestion/`, `source/`).

## 9. Code map

Everything is under `src/main/java/com/isc/edrak/`: 72 packages and 1,290 Java source files. The most important, by concern:

| Concern | Packages |
|---|---|
| Pains | `pain`, `pain/semantic` |
| Experiences and their design | `experience`, `assembly`, `composition`, `component`, `blueprint`, `critic`, `pattern`, `transaction`, `solution`, `persona`, `outcome` |
| The manufacturing line | `manufacturing`, `directed` (directed sessions and agenda), `negotiation`, `opportunity`, `capabilitygap`, `capabilitycontext`, `buildercallback`, `chain` (evidence chain), `hypothesis`, `challenge` |
| Agents and sessions | `session`, `mcp`, `channel`, `ecosystem` (registered MCP endpoints), `wire`, `acquisition`, `attention` |
| Knowledge and memory | `knowledge`, `recall`, `semantic`, `graph`, `outbox`, `consolidation`, `retention`, `episode`, `learning`, `resonance`, `geometry`, `recallvalue` |
| Governance | `governance`, `constitution`, `aspectauthority`, `authorityshadow`, `standingrule`, `standing`, `review`, `decision`, `provenance`, `withdrawal`, `certification`, `limits` |
| Helix | `enrichment`, `helixfeedback`, `suggestion` |
| Domains and profiles | `domain`, `profile`, `names` |
| Console back end | `console` (chat with EdrakQi, model selection, translation, people's conversations), `api` (REST controllers) |
| Platform | `security`, `access`, `accounts`, `observability`, `activity`, `common`, `ingestion`, `source` |

## 10. How the project is engineered

- **Stack:** Java 21, Spring Boot 4, Spring AI 2 (MCP server, model clients), PostgreSQL with Flyway, Qdrant, Neo4j, an S3-compatible store and Keycloak, built with Maven (`./mvnw`).
- **Decisions are written down.** About 140 Architecture Decision Records drive the code, and class comments cite them ("ADR-046 amendment 4", "the owner, 4 December 2026: …"). They are not in this snapshot. The comments carry the reasoning.
- **Migrations are append-only and numbered.** A change to the schema is always a new migration, numbered above the highest one applied in production. `outOfOrder` is off except in the `local` profile, so a migration numbered below the highest applied one fails startup validation ("Detected resolved migration not applied") and the service does not start; it is never skipped silently. The deploy script refuses such a migration before it restarts anything. Gaps in the numbering are harmless.
- **Switches off by default; shadow first.** New behaviour arrives behind a property (`edrak.*`, environment `EDRAK_*`). It often runs in dry-run or shadow first and goes live only on an owner ruling. A switch that defaults on is named, with the decision that approved it, in a test the build runs.
- **Bilingual.** Pains arrive in Arabic (often Iraqi dialect) and English. Matching, titles and prompts respect the person's language.
- **Tests:** about 3,000 tests in the full repository (not in this snapshot), mostly integration tests against real PostgreSQL, Qdrant and Neo4j containers, with scripted stand-ins for the models.
- **Writing style in the code:** comments and messages use plain, declarative sentences and say who decided and why. Refusals carry a code and a sentence that tells the caller what to do.

## 11. Where to start reading

1. `session/EdrakCharter.java`: the purpose, as the system states it to every agent.
2. `mcp/`: the tools agents call. Follow `propose_pain` into `pain/PainIntake.java`, which covers how a pain is heard, matched and weighed.
3. `experience/` and `assembly/`: what an experience is and how its design is expressed.
4. `manufacturing/` and `directed/`: how EdrakQi drives agents through the line and insists on missing facets.
5. `enrichment/`: how Helix is asked and what its answers can and cannot do.
6. `recall/` and `semantic/`: memory, embeddings and recall.
7. `governance/` and `constitution/`: who may confirm what, and the principles a design is judged against.
8. `src/main/resources/application.yml`: every switch, with a comment saying why it exists.
9. `src/main/resources/db/migration/`: the data model, in the order it grew.

## 12. Glossary

- **Core pain:** the pain whose removal matters most in an experience. It is decided by weighing (Helix, experts) and is never assumed.
- **Facet:** one required aspect of an experience (actor, trigger, journey, money flow, trust, dispute, metric, principle, …). An experience with missing facets is not complete.
- **Testimony:** a person's own words, quoted, as evidence. It is distinct from an agent's reading.
- **Area:** the business domain a pain or experience belongs to.
- **Kernel:** a domain building block (an experience, service or transaction pattern) that Nawaar supplies from experts.
- **Gap:** a step of a design that no confirmed ISC capability covers. It must have an owner before delivery.
- **Shadow / dry run:** a stage that records what it would do without changing anything.
- **Knowledge Office:** the top human authority for what EdrakQi accepts.
- **EOC-001:** the ISC Experience Constitution.
- **EAL:** the Experience Assembly Language in which designs are expressed.
- **Wire:** the packet log of every channel.

---

*This snapshot contains the server source, its configuration and its database schema. It leaves out tests, the console, documentation, deployment and operations material, and seed data. All credentials come from the environment, and the values in the configuration files are local development defaults.*
