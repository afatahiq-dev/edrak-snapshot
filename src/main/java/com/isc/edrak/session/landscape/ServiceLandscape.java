package com.isc.edrak.session.landscape;

import com.isc.edrak.common.QuotedData;
import com.isc.edrak.common.TextSimilarity;
import com.isc.edrak.pain.PainHelixWeights;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * One domain's service landscape as a Nawaar conversation sees it (owner, 22 October 2026; ADR-078): the services
 * known in the conversation's area — the domain's and this conversation's own — the transaction patterns that link
 * them, and the gaps, ranked.
 *
 * <p>Why gaps and not the map itself: on production Nawaar's sessions filed 123 services and 271 patterns in thirty
 * hours, and not one service could be followed to the next. A breakdown is only a landscape when each service hands
 * over to another and the handoff says who pays whom and how it settles. So the move asks for exactly what is missing,
 * one gap at a time:
 *
 * <ol>
 *   <li>{@link Kind#ISLAND}: a service no pattern links to any other service;</li>
 *   <li>{@link Kind#THIN_PATTERN}: a pattern naming fewer than two services, or not saying where the money goes or
 *       how it settles;</li>
 *   <li>{@link Kind#UNPLACED_PAIN}: a pain of the area that names no known service and is felt in no experience a
 *       known service serves;</li>
 *   <li>{@link Kind#FEW_SERVICES}: fewer than {@link #FEW} distinct services once the expert has spoken
 *       {@link #SPOKEN} times — ask what happens before, after, and who else is involved.</li>
 * </ol>
 *
 * <p>Within a kind, this conversation's own objects come first (the expert just spoke of them), newest first. Pure: the
 * reading is {@link ServiceLandscapes}'.
 *
 * @param area       the conversation's area: the first of its domain scope
 * @param humanTurns how many times the expert has spoken
 * @param gaps       ranked, most important first
 */
public record ServiceLandscape(String area, Instant readAt, List<Service> services, List<Pattern> patterns,
                               List<Pain> pains, int humanTurns, List<Gap> gaps) {

    /** Fewer distinct services than this, once the expert has spoken enough, is a landscape not yet drawn. */
    public static final int FEW = 4;
    /** The expert's turns before too few services counts as a gap. */
    public static final int SPOKEN = 4;
    /** How Helix's view is always said. */
    public static final String HELIX_STANDING = PainHelixWeights.STANDING;

    public ServiceLandscape {
        services = List.copyOf(services);
        patterns = List.copyOf(patterns);
        pains = List.copyOf(pains);
        gaps = List.copyOf(gaps);
    }

    /**
     * A service as its current wording names it; {@code mine} when this conversation proposed it, {@code confirmed}
     * when its current wording is the domain's (a person confirmed it).
     */
    public record Service(String ref, String name, boolean mine, Instant proposedAt, List<String> experienceRefs,
                          boolean confirmed) {
        public Service {
            experienceRefs = experienceRefs == null ? List.of() : List.copyOf(experienceRefs);
        }

        /** A service whose current wording is still a proposal. */
        public Service(String ref, String name, boolean mine, Instant proposedAt, List<String> experienceRefs) {
            this(ref, name, mine, proposedAt, experienceRefs, false);
        }
    }

    /** A transaction pattern as its current wording has it. */
    public record Pattern(String ref, String name, List<String> serviceRefs, String moneyFlow, String settlement,
                          boolean mine, Instant proposedAt, boolean confirmed) {
        public Pattern {
            serviceRefs = serviceRefs == null ? List.of() : List.copyOf(new LinkedHashSet<>(serviceRefs));
        }

        /** A pattern whose current wording is still a proposal. */
        public Pattern(String ref, String name, List<String> serviceRefs, String moneyFlow, String settlement,
                       boolean mine, Instant proposedAt) {
            this(ref, name, serviceRefs, moneyFlow, settlement, mine, proposedAt, false);
        }
    }

    /** A pain of the area, and the experiences it is felt in. */
    public record Pain(String ref, String statement, boolean mine, Instant proposedAt, Set<String> experienceRefs,
                       boolean confirmed) {
        public Pain {
            experienceRefs = experienceRefs == null ? Set.of() : Set.copyOf(experienceRefs);
        }

        /** A pain whose current wording is still a proposal. */
        public Pain(String ref, String statement, boolean mine, Instant proposedAt, Set<String> experienceRefs) {
            this(ref, statement, mine, proposedAt, experienceRefs, false);
        }
    }

    /** What one conversation's landscape is drawn from: its own business, once it has one (see {@link #ownBusiness}). */
    public record Scope(List<Service> services, List<Pattern> patterns, List<Pain> pains) {
    }

    /**
     * The landscape of the business this conversation is about, not of everything filed in its area (1 November 2026,
     * SES-00001239: a grocery distributor's interview in fmcg-distribution was asked five times how its services "hand
     * over to" SVC-00000157, a pharmacy-credit service another interview, SES-00001234, had proposed that morning about
     * a pharma distributor in the same area; and SES-00001240, an equipment-rental interview, was asked to place
     * PAIN-00001018, a scooter-rental pain a customer conversation, SES-00001231, had proposed). An area is shared by
     * many businesses; another conversation's proposals are its expert's account of their own business, not this one's.
     *
     * <p>Once the conversation has filed anything of its own — a service, a pattern or a pain — the landscape holds
     * what it filed and what the domain holds as confirmed: another conversation's proposals are left out, so no island
     * is paired with them, no unplaced pain of theirs is put to this expert, and no pattern of theirs links a service
     * here. A pattern of another conversation still counts when it is confirmed. Before the conversation has filed
     * anything, the area's landscape stands as ADR-078 drew it: there is no business of its own yet to keep it to.
     */
    public static Scope ownBusiness(List<Service> services, List<Pattern> patterns, List<Pain> pains) {
        var own = services.stream().anyMatch(Service::mine) || patterns.stream().anyMatch(Pattern::mine)
                || pains.stream().anyMatch(Pain::mine);
        if (!own) {
            return new Scope(List.copyOf(services), List.copyOf(patterns), List.copyOf(pains));
        }
        var kept = services.stream().filter(s -> s.mine() || s.confirmed()).toList();
        return new Scope(kept,
                patterns.stream().filter(p -> p.mine() || p.confirmed()).toList(),
                pains.stream().filter(p -> p.mine() || p.confirmed()).toList());
    }

    /** One of Helix's transaction-pattern suggestions for the area: its words, never anyone's. */
    public record Helix(String ref, String text, List<String> seenIn, Instant at) {
        public Helix {
            seenIn = seenIn == null ? List.of() : List.copyOf(seenIn);
        }
    }

    public enum Kind { ISLAND, THIN_PATTERN, UNPLACED_PAIN, FEW_SERVICES }

    /** What a thin pattern does not yet say. */
    public enum Missing { SERVICES, MONEY_FLOW, SETTLEMENT }

    /**
     * One gap the move may name.
     *
     * @param id          stable across reads, so an offer is recognised again: {@code ISLAND:SVC-…},
     *                    {@code THIN_PATTERN:TXP-…}, {@code UNPLACED_PAIN:PAIN-…}, {@code FEW_SERVICES:<n>}
     * @param serviceRefs the services it is about, the subject first (an island's partner second)
     * @param patternRefs the pattern it is about, for a thin one
     * @param painRef     the pain, for an unplaced one
     * @param names       what the subject and its partner are called (a service's or pattern's name, a pain's
     *                    statement), in that order — agents' proposals, quoted as such
     * @param missing     for a thin pattern, what it does not yet say
     * @param known       distinct services known, for too few
     * @param helix       Helix's most relevant suggestion for the area, or null
     */
    public record Gap(Kind kind, String id, List<String> serviceRefs, List<String> patternRefs, String painRef,
                      List<String> names, List<Missing> missing, int known, Helix helix) {
        public Gap {
            serviceRefs = List.copyOf(serviceRefs);
            patternRefs = List.copyOf(patternRefs);
            names = List.copyOf(names);
            missing = List.copyOf(missing);
        }

        Gap with(Helix h) {
            return new Gap(kind, id, serviceRefs, patternRefs, painRef, names, missing, known, h);
        }

        /** The objects it is about, subject first. */
        public List<String> refs() {
            var out = new ArrayList<String>(serviceRefs);
            out.addAll(patternRefs);
            if (painRef != null) {
                out.add(painRef);
            }
            if (helix != null) {
                out.add(helix.ref());
            }
            return List.copyOf(out);
        }
    }

    // ── finding the gaps ──────────────────────────────────────────────────

    /** This conversation's own first, then newest first. */
    private static <T> Comparator<T> mineThenNewest(java.util.function.Predicate<T> mine,
                                                    java.util.function.Function<T, Instant> at) {
        return Comparator.comparing((T t) -> !mine.test(t))
                .thenComparing(at, Comparator.nullsLast(Comparator.reverseOrder()));
    }

    /**
     * The gaps of a landscape, ranked: islands, thin patterns, unplaced pains, then too few services. Each carries
     * Helix's most relevant suggestion, when there is one.
     */
    public static List<Gap> gaps(List<Service> services, List<Pattern> patterns, List<Pain> pains, int humanTurns,
                                 List<Helix> helix) {
        var out = new ArrayList<Gap>();
        var known = new HashSet<String>();
        services.forEach(s -> known.add(s.ref()));
        var names = new HashMap<String, String>();
        services.forEach(s -> names.put(s.ref(), s.name()));

        // How many other services each one is linked to, through any pattern naming two or more.
        var linked = new HashMap<String, Set<String>>();
        for (var p : patterns) {
            if (p.serviceRefs().size() < 2) {
                continue;
            }
            for (var a : p.serviceRefs()) {
                for (var b : p.serviceRefs()) {
                    if (!a.equals(b)) {
                        linked.computeIfAbsent(a, k -> new HashSet<>()).add(b);
                    }
                }
            }
        }

        // (a) Islands.
        var islands = services.stream().filter(s -> !linked.containsKey(s.ref()))
                .sorted(mineThenNewest(Service::mine, Service::proposedAt)).toList();
        for (var island : islands) {
            var partner = partner(island, services, linked);
            var refs = partner == null ? List.of(island.ref()) : List.of(island.ref(), partner.ref());
            var said = partner == null ? List.of(island.name()) : List.of(island.name(), partner.name());
            out.add(new Gap(Kind.ISLAND, "ISLAND:" + island.ref(), refs, List.of(), null, said, List.of(), 0, null));
        }

        // (b) Thin patterns.
        var thin = patterns.stream().filter(p -> !missing(p).isEmpty())
                .sorted(mineThenNewest(Pattern::mine, Pattern::proposedAt)).toList();
        for (var p : thin) {
            var said = new ArrayList<String>();
            said.add(p.name());
            p.serviceRefs().stream().filter(names::containsKey).map(names::get).forEach(said::add);
            out.add(new Gap(Kind.THIN_PATTERN, "THIN_PATTERN:" + p.ref(),
                    p.serviceRefs().stream().filter(known::contains).toList(), List.of(p.ref()), null, said,
                    missing(p), 0, null));
        }

        // (c) Pains tied to no service: none named in the statement, none felt where a known service serves.
        var served = new HashSet<String>();
        services.forEach(s -> served.addAll(s.experienceRefs()));
        var unplaced = pains.stream().filter(p -> p.experienceRefs().stream().noneMatch(served::contains))
                .filter(p -> services.stream().noneMatch(s -> names(p.statement(), s.name())))
                .sorted(mineThenNewest(Pain::mine, Pain::proposedAt)).toList();
        for (var p : unplaced) {
            out.add(new Gap(Kind.UNPLACED_PAIN, "UNPLACED_PAIN:" + p.ref(), List.of(), List.of(), p.ref(),
                    List.of(p.statement()), List.of(), 0, null));
        }

        // (d) Too few services once the expert has spoken enough. The count is in the id: one more service filed
        // and still too few is a new gap, asked anew.
        var distinct = services.stream().map(s -> fold(s.name())).collect(Collectors.toSet()).size();
        if (distinct < FEW && humanTurns >= SPOKEN) {
            var anchor = services.stream().sorted(mineThenNewest(Service::mine, Service::proposedAt)).findFirst()
                    .orElse(null);
            out.add(new Gap(Kind.FEW_SERVICES, "FEW_SERVICES:" + distinct,
                    anchor == null ? List.of() : List.of(anchor.ref()), List.of(), null,
                    anchor == null ? List.of() : List.of(anchor.name()), List.of(), distinct, null));
        }

        if (helix == null || helix.isEmpty()) {
            return List.copyOf(out);
        }
        return out.stream().map(g -> g.with(relevant(g, helix))).toList();
    }

    /**
     * Who an island most likely hands over to: the service this conversation filed just before it (the expert spoke
     * of them in a row), else the one linked to the most others, else any other.
     */
    static Service partner(Service island, List<Service> services, Map<String, Set<String>> linked) {
        var others = services.stream().filter(s -> !s.ref().equals(island.ref())).toList();
        if (others.isEmpty()) {
            return null;
        }
        if (island.mine() && island.proposedAt() != null) {
            var before = others.stream().filter(s -> s.mine() && s.proposedAt() != null
                            && s.proposedAt().isBefore(island.proposedAt()))
                    .max(Comparator.comparing(Service::proposedAt));
            if (before.isPresent()) {
                return before.get();
            }
        }
        return others.stream().max(Comparator.comparingInt((Service s) -> linked.getOrDefault(s.ref(), Set.of()).size())
                .thenComparing(Service::mine).thenComparing(Service::proposedAt,
                        Comparator.nullsFirst(Comparator.naturalOrder()))).orElse(null);
    }

    /** What a pattern does not yet say: two services, where the money goes, how it settles. */
    static List<Missing> missing(Pattern p) {
        var out = new ArrayList<Missing>();
        if (p.serviceRefs().size() < 2) {
            out.add(Missing.SERVICES);
        }
        if (p.moneyFlow() == null || p.moneyFlow().isBlank()) {
            out.add(Missing.MONEY_FLOW);
        }
        if (p.settlement() == null || p.settlement().isBlank()) {
            out.add(Missing.SETTLEMENT);
        }
        return List.copyOf(out);
    }

    /** Whether a statement names the service: every significant word of its name is in it. */
    static boolean names(String statement, String serviceName) {
        var words = TextSimilarity.significantTokens(serviceName);
        return !words.isEmpty() && TextSimilarity.significantTokens(statement).containsAll(words);
    }

    /** Helix's suggestion closest to the gap's words, newest on a tie; null when it shares no word with any. */
    static Helix relevant(Gap gap, List<Helix> helix) {
        var words = String.join(" ", gap.names());
        Helix best = null;
        var score = 0.0;
        for (var h : helix.stream().sorted(Comparator.comparing(Helix::at,
                Comparator.nullsLast(Comparator.reverseOrder()))).toList()) {
            var s = TextSimilarity.jaccard(words, h.text());
            if (s > score) {
                best = h;
                score = s;
            }
        }
        if (best == null && (gap.kind() == Kind.ISLAND || gap.kind() == Kind.THIN_PATTERN)) {
            // A handoff with no word in common still gains the area's newest example of one.
            best = helix.stream().max(Comparator.comparing(Helix::at, Comparator.nullsFirst(Comparator.naturalOrder())))
                    .orElse(null);
        }
        return best;
    }

    /** A name by its significant words, so "Delivery to shops" and "shops delivery" count once. */
    private static String fold(String name) {
        var words = TextSimilarity.significantTokens(name);
        return words.isEmpty() ? (name == null ? "" : name.strip().toLowerCase(Locale.ROOT))
                : String.join(" ", new java.util.TreeSet<>(words));
    }

    // ── saying it ─────────────────────────────────────────────────────────

    /**
     * EdrakQi's words to the agent for one gap, in the conversation's language: what to ask, concretely, naming the
     * services as the record names them, and Helix's example said as Helix's.
     */
    public static String say(Gap gap, String area, boolean arabic) {
        var said = new StringBuilder(arabic ? arabicWords(gap, area) : englishWords(gap, area));
        if (gap.helix() != null) {
            var h = gap.helix();
            var where = h.seenIn().isEmpty() ? "" : (arabic ? "، شوهد في " : "; seen in ")
                    + String.join(", ", h.seenIn().stream().limit(3).toList());
            var handoff = gap.kind() == Kind.ISLAND || gap.kind() == Kind.THIN_PATTERN;
            said.append(arabic
                    ? " في أماكن أخرى " + (handoff ? "يجري هذا التسليم" : "يجري الأمر") + " هكذا: "
                            + QuotedData.json(h.text(), 200) + " (" + h.ref() + where + ") — رأي Helix، وكيل خارجي "
                            + "بثقة 0.5 وليس معرفة ISC: اسأل هل الأمر كذلك هنا، ولا تقدّمه كحقيقة."
                    : " Elsewhere " + (handoff ? "this handoff" : "it") + " works like " + QuotedData.json(h.text(), 200)
                            + " (" + h.ref() + where + ") — Helix's, " + HELIX_STANDING + ": ask whether it is like "
                            + "that here; never say it is.");
        }
        return said.toString();
    }

    private static String englishWords(Gap gap, String area) {
        return switch (gap.kind()) {
            case ISLAND -> gap.names().size() > 1
                    ? "Ask how " + q(gap.names().get(0)) + " hands over to " + q(gap.names().get(1))
                            + ": who pays whom, when, and what can go wrong. Propose what the expert says with "
                            + "edrak.propose_transaction_pattern, naming both services."
                    : "Ask what happens before " + q(gap.names().getFirst()) + " and after it, and who else is "
                            + "involved.";
            case THIN_PATTERN -> "The pattern " + q(gap.names().getFirst()) + " does not yet say "
                    + gap.missing().stream().map(ServiceLandscape::englishMissing).collect(Collectors.joining("; "))
                    + ": ask the expert, and propose what they say under the same name with "
                    + "edrak.propose_transaction_pattern.";
            case UNPLACED_PAIN -> "The pain " + q(gap.names().getFirst()) + " is tied to no service yet: ask in which "
                    + "service it happens, and who hands what to whom when it hurts.";
            case FEW_SERVICES -> gap.names().isEmpty()
                    ? "No service of " + area + " is on the record yet: ask what happens first when someone needs it, "
                            + "what comes next, and who else is involved; propose each with edrak.propose_service."
                    : "Only " + gap.known() + (gap.known() == 1 ? " service" : " services") + " of " + area
                            + " are on the record: ask what happens before " + q(gap.names().getFirst())
                            + ", what happens after it, and who else is involved; propose each with "
                            + "edrak.propose_service.";
        };
    }

    private static String arabicWords(Gap gap, String area) {
        return switch (gap.kind()) {
            case ISLAND -> gap.names().size() > 1
                    ? "اسأل كيف تنتقل " + q(gap.names().get(0)) + " إلى " + q(gap.names().get(1))
                            + ": من يدفع لمن، ومتى، وما الذي قد يتعطّل. اقترح ما يقوله الخبير عبر "
                            + "edrak.propose_transaction_pattern مع الخدمتين."
                    : "اسأل ماذا يحدث قبل " + q(gap.names().getFirst()) + " وبعده، ومن غيرهم يشارك فيه.";
            case THIN_PATTERN -> "النمط " + q(gap.names().getFirst()) + " لا يذكر بعد "
                    + gap.missing().stream().map(ServiceLandscape::arabicMissing).collect(Collectors.joining("، "))
                    + ": اسأل الخبير، واقترح ما يقوله بالاسم نفسه عبر edrak.propose_transaction_pattern.";
            case UNPLACED_PAIN -> "الألم " + q(gap.names().getFirst()) + " غير مربوط بأي خدمة بعد: اسأل في أي خدمة "
                    + "يقع، ومن يسلّم ماذا لمن حين يحدث.";
            case FEW_SERVICES -> gap.names().isEmpty()
                    ? "لا توجد في السجل بعد أي خدمة من " + area + ": اسأل ماذا يحدث أولاً حين يحتاجها أحد، وماذا "
                            + "بعده، ومن يشارك فيه؛ واقترح كل خدمة عبر edrak.propose_service."
                    : "لا يوجد في السجل إلا " + gap.known() + " من خدمات " + area + ": اسأل ماذا يحدث قبل "
                            + q(gap.names().getFirst()) + " وماذا بعده، ومن غيرهم يشارك؛ واقترح كل خدمة عبر "
                            + "edrak.propose_service.";
        };
    }

    private static String englishMissing(Missing m) {
        return switch (m) {
            case SERVICES -> "which services it runs between";
            case MONEY_FLOW -> "who pays whom, and when";
            case SETTLEMENT -> "how and when it settles";
        };
    }

    private static String arabicMissing(Missing m) {
        return switch (m) {
            case SERVICES -> "بين أي خدمات يجري";
            case MONEY_FLOW -> "من يدفع لمن ومتى";
            case SETTLEMENT -> "كيف ومتى تتم التسوية";
        };
    }

    /** An agent's proposal named as such: quoted, flattened, clipped. */
    private static String q(String s) {
        var flat = s == null ? "" : s.strip().replaceAll("\\s+", " ");
        if (flat.codePointCount(0, flat.length()) > 80) {
            flat = flat.substring(0, flat.offsetByCodePoints(0, 79)) + "…";
        }
        return "“" + flat + "”";
    }
}
