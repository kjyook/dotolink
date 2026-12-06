package com.pinpop.placeenrichment.domain.persistence;

import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceAuthority;
import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

/** Checks the immutable, actually used source pins at the final persistence boundary.
 * Current registry revisions and actual model-input rights are checked by the coordinator. */
public final class NeutralEnrichmentProjectionRights {
    private NeutralEnrichmentProjectionRights() { }

    public static boolean permits(NeutralEnrichmentResult result, Collection<? extends EnrichmentSourceAuthority> used,
            Instant now) {
        var profiles = new EnumMap<Source, EnrichmentSourceAuthority>(Source.class);
        for (var profile : used) {
            if (!profile.activeAt(now) || !profile.capabilities().contains(Capability.DISPLAY_PROJECTION)) return false;
            if (profiles.put(profile.source(), profile) != null) throw new IllegalArgumentException("duplicate used source");
        }
        var citations = new HashMap<UUID, EnrichmentSourceAuthority>();
        var contributors = EnumSet.noneOf(Source.class);
        for (var citation : result.citations()) {
            Source source = citation.sourceKind() == SourceKind.NAVER_PLACE_OBSERVATION
                ? Source.NAVER_PUBLIC_HTML : Source.TAVILY_WEB;
            var profile = profiles.get(source);
            if (profile == null) throw new IllegalArgumentException("missing citation source use");
            citations.put(citation.id(), profile); contributors.add(source);
        }
        if (contributors.size() > 1 && contributors.stream()
                .anyMatch(s -> !profiles.get(s).capabilities().contains(Capability.COMBINE_SOURCES))) return false;
        for (var fact : result.facts())
            if (!permitsFact(citations, fact.citationIds(), fact.field(), now)) return false;
        for (var conflict : result.conflicts()) for (var alternative : conflict.alternatives())
            if (!permitsFact(citations, alternative.citationIds(), conflict.field(), now)) return false;
        for (var keyword : result.keywords())
            if (!permitsDerived(citations, keyword.citationIds(), "keywords", now)) return false;
        return result.description() == null
            || permitsDerived(citations, result.description().citationIds(), "description", now);
    }

    private static boolean permitsFact(Map<UUID, EnrichmentSourceAuthority> citations, List<UUID> ids,
            Field field, Instant now) {
        String name = switch (field) {
            case MENU -> "menus"; case PRICE -> "prices";
            case PARKING -> "parking"; case BUSINESS_HOURS -> "businessHours";
            case FEATURE_REVIEW -> throw new IllegalArgumentException("not a practical field");
        };
        return ids.stream().allMatch(id -> citations.get(id).permits(
            Capability.PERSIST_FACT_PROJECTION, List.of(name), now));
    }

    private static boolean permitsDerived(Map<UUID, EnrichmentSourceAuthority> citations, List<UUID> ids,
            String output, Instant now) {
        return ids.stream().allMatch(id -> citations.get(id).permitsDerived(output, now));
    }
}
