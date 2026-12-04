package com.isc.edrak.pain;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.security.CallerIdentity;
import org.hibernate.Hibernate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The pain register page by page, for a person tracing what happened (the owner, 25 November 2026: "pains does not
 * show latest proposed pains nor what has been confirmed by helix … I can't track and trace what is going on"). The
 * console listed the first 50 confirmed pains by area of 894, and only the proposals its reader could decide, oldest
 * first. Here a listing is paged ({@code limit}, {@code offset}), ordered by area or newest first (confirmed: when
 * confirmed; proposed: when proposed), searched by words, and filtered by who confirmed it: Helix's weighing or a
 * person (ADR-103 amendment 2: read from the APPROVE decision, never from who signed). Every PROPOSED wording the reader
 * may read is listed, not only those they could decide. Lexical, never by similarity (ruling M(c)); clearance-filtered
 * as every listing is.
 */
@Component
public class PainListings {

    /** What to list. {@code by}: {@code HELIX}, {@code PERSON} or null (any); {@code order}: {@code recent} or {@code area}. */
    public record Listing(String state, Collection<String> areas, String order, String by, String text, int limit,
                          long offset) {
    }

    public static final int MAX_LIMIT = 200;

    private final JdbcTemplate jdbc;
    private final PainVersionRepository versions;
    private final AuditService audit;

    public PainListings(JdbcTemplate jdbc, PainVersionRepository versions, AuditService audit) {
        this.jdbc = jdbc;
        this.versions = versions;
        this.audit = audit;
    }

    /** One page of the listing, in order. */
    @Transactional(readOnly = true)
    public List<PainVersion> page(Listing listing, CallerIdentity caller) {
        var limit = Math.max(1, Math.min(listing.limit(), MAX_LIMIT));
        var offset = Math.max(0, listing.offset());
        var where = where(listing, caller);
        if (where == null) {
            return List.of();
        }
        var args = new ArrayList<>(where.args());
        args.add(limit);
        args.add(offset);
        var ids = jdbc.queryForList("select v.id from pain_version v join pain p on p.id = v.pain_id "
                + where.sql() + " order by " + order(listing) + " limit ? offset ?", UUID.class, args.toArray());
        var found = new HashMap<UUID, PainVersion>();
        versions.findAllById(ids).forEach(v -> found.put(v.getId(), v));
        var out = new ArrayList<PainVersion>();
        for (var id : ids) {
            var v = found.get(id);
            if (v == null) {
                continue;
            }
            if (v.getState() == LifecycleState.PROPOSED && !PersistentPainRegister.visibleAmong(
                    versions.findByPainIdOrderByVersionDesc(v.getPain().getId()), caller)) {
                continue;
            }
            Hibernate.initialize(v.getPain());
            var link = v.getPain();
            while (link.getMergedInto() != null && link != link.getMergedInto()) {
                Hibernate.initialize(link.getMergedInto());
                link = link.getMergedInto();
            }
            out.add(v);
        }
        var detail = new java.util.LinkedHashMap<String, Object>();
        detail.put("state", state(listing));
        detail.put("order", recent(listing) ? "recent" : "area");
        detail.put("by", by(listing) == null ? "any" : by(listing));
        detail.put("offset", offset);
        detail.put("returned", out.size());
        audit.recordRead(caller, PainRegister.ACTION_LIST_READ, PainRegister.OBJECT_PAIN_VERSION, null, null, null,
                detail);
        return out;
    }

    /** How many the listing holds in all, as the reader may read them. */
    @Transactional(readOnly = true)
    public long count(Listing listing, CallerIdentity caller) {
        var where = where(listing, caller);
        if (where == null) {
            return 0;
        }
        var n = jdbc.queryForObject("select count(*) from pain_version v join pain p on p.id = v.pain_id "
                + where.sql(), Long.class, where.args().toArray());
        return n == null ? 0 : n;
    }

    private record Where(String sql, List<Object> args) {
    }

    /** The filter, or null when the reader may see nothing of it. */
    private static Where where(Listing listing, CallerIdentity caller) {
        var state = state(listing);
        if (state.equals("PROPOSED") && !caller.mayReadProposals()) {
            return null;
        }
        var readable = Arrays.stream(Classification.values()).filter(caller::mayRead).map(Enum::name)
                .toArray(String[]::new);
        if (readable.length == 0) {
            return null;
        }
        var sql = new StringBuilder("where v.state = ? and v.classification = any(?)");
        var args = new ArrayList<Object>(List.of(state, readable));
        var areas = listing.areas() == null ? new String[0] : listing.areas().stream()
                .filter(a -> a != null && !a.isBlank()).map(a -> a.strip().toLowerCase(Locale.ROOT)).distinct()
                .toArray(String[]::new);
        if (areas.length > 0) {
            sql.append(" and v.area_code = any(?)");
            args.add(areas);
        }
        var by = by(listing);
        if (by != null) {
            sql.append(by.equals("HELIX") ? " and" : " and not").append(" exists (select 1 from validation_record r "
                    + "where r.object_type = ? and r.decision = 'APPROVE' and r.canonical_object_id = v.id "
                    + "and r.decided_by_function = ?)");
            args.add(PainRegister.OBJECT_PAIN_VERSION);
            args.add(ConfirmationBasis.HELIX_WEIGHT);
        }
        var text = listing.text() == null ? "" : listing.text().strip();
        for (var word : text.isEmpty() ? new String[0] : text.split("\\s+")) {
            var like = "%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            sql.append(" and (v.statement ilike ? or p.public_id ilike ? or v.area_code ilike ? "
                    + "or coalesce(v.felt_by, '') ilike ? or array_to_string(v.persona_codes, ' ') ilike ?)");
            for (int i = 0; i < 5; i++) {
                args.add(like);
            }
        }
        return new Where(sql.toString(), args);
    }

    private static String order(Listing listing) {
        if (!recent(listing)) {
            return "v.area_code asc, v.statement asc, p.public_id asc";
        }
        return state(listing).equals("CONFIRMED")
                ? "v.validated_at desc nulls last, p.public_id desc"
                : "v.proposed_at desc nulls last, p.public_id desc";
    }

    static String state(Listing listing) {
        var s = listing.state() == null || listing.state().isBlank() ? "CONFIRMED"
                : listing.state().strip().toUpperCase(Locale.ROOT);
        if (!s.equals("CONFIRMED") && !s.equals("PROPOSED")) {
            throw new IllegalArgumentException("state is CONFIRMED or PROPOSED, not " + listing.state() + ".");
        }
        return s;
    }

    private static boolean recent(Listing listing) {
        return listing.order() == null || !listing.order().strip().equalsIgnoreCase("area");
    }

    static String by(Listing listing) {
        if (listing.by() == null || listing.by().isBlank()) {
            return null;
        }
        var b = listing.by().strip().toUpperCase(Locale.ROOT);
        if (!b.equals("HELIX") && !b.equals("PERSON")) {
            throw new IllegalArgumentException("by is HELIX or PERSON, not " + listing.by() + ".");
        }
        return b;
    }
}
