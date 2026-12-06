package com.pinpop.placeenrichment.domain.mapfirst;

import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.*;
import static com.pinpop.placeenrichment.domain.mapfirst.NeutralPracticalCompletionTest.*;
import static org.assertj.core.api.Assertions.*;

class NeutralEnrichmentDispatchTest {
    @Test void queryModelCombineAndDerivedCapabilitiesAreIndependent() {
        var query = new NeutralEnrichmentDispatch(TAVILY_SEARCH, Map.of(Source.TAVILY_WEB, Set.of("parking")), Set.of("name", "address", "missingFields"), Set.of(), Set.of());
        var profile = profile(Source.TAVILY_WEB, List.of(Capability.QUERY_INPUT, Capability.FETCH_PUBLIC_DOCUMENT, Capability.DISPLAY_PROJECTION), List.of("name", "address", "parking"), List.of());
        assertThat(query.permits(Map.of(Source.TAVILY_WEB, profile), NOW)).isTrue();
        var model = new NeutralEnrichmentDispatch(MODEL_WEB, Map.of(Source.TAVILY_WEB, Set.of("parking")), Set.of(), Set.of("name", "address"), Set.of());
        assertThat(model.permits(Map.of(Source.TAVILY_WEB, profile), NOW)).isFalse();
        var combined = new NeutralEnrichmentDispatch(TAVILY_SEARCH, Map.of(Source.TAVILY_WEB, Set.of("parking"), Source.NAVER_PUBLIC_HTML, Set.of("menus")), Set.of("name", "address", "missingFields"), Set.of(), Set.of());
        assertThat(combined.permits(Map.of(Source.TAVILY_WEB, profile, Source.NAVER_PUBLIC_HTML, full(Source.NAVER_PUBLIC_HTML)), NOW)).isFalse();
        assertThat(combined.permits(Map.of(Source.TAVILY_WEB, full(Source.TAVILY_WEB), Source.NAVER_PUBLIC_HTML, full(Source.NAVER_PUBLIC_HTML)), NOW)).isTrue();
    }
    @Test void everyOptionalContributorNeedsDerivedStorageFieldAndDisplayBeforeGeneration() {
        var request = new NeutralEnrichmentDispatch(MODEL_DESCRIPTION, Map.of(Source.NAVER_PUBLIC_HTML, Set.of("menus"), Source.TAVILY_WEB, Set.of("parking")), Set.of(), Set.of(), Set.of("description"));
        var all = List.of(Capability.values());
        for (Capability removed : List.of(Capability.MODEL_INPUT, Capability.PERSIST_DERIVED_PROJECTION, Capability.DISPLAY_PROJECTION, Capability.COMBINE_SOURCES)) {
            var restricted = profile(Source.NAVER_PUBLIC_HTML, all.stream().filter(c -> c != removed).toList(), List.of("menus"), List.of("description"));
            assertThat(request.permits(Map.of(Source.NAVER_PUBLIC_HTML, restricted, Source.TAVILY_WEB, full(Source.TAVILY_WEB)), NOW)).isFalse();
        }
        var noOutput = profile(Source.NAVER_PUBLIC_HTML, all, List.of("menus"), List.of("keywords"));
        assertThat(request.permits(Map.of(Source.NAVER_PUBLIC_HTML, noOutput, Source.TAVILY_WEB, full(Source.TAVILY_WEB)), NOW)).isFalse();
        assertThat(request.permits(Map.of(Source.NAVER_PUBLIC_HTML, full(Source.NAVER_PUBLIC_HTML), Source.TAVILY_WEB, full(Source.TAVILY_WEB)), NOW)).isTrue();
    }
    @Test void closedOperationMatrixRejectsOverbroadPayloadFields() {
        assertThatThrownBy(() -> new NeutralEnrichmentDispatch(NAVER_DIRECT_HTTP, Map.of(Source.NAVER_PUBLIC_HTML, Set.of("name", "address")), Set.of("name", "address", "missingFields"), Set.of(), Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NeutralEnrichmentDispatch(TAVILY_EXTRACT_BASIC, Map.of(Source.TAVILY_WEB, Set.of()), Set.of("selectedUrls", "name"), Set.of(), Set.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NeutralEnrichmentDispatch(MODEL_WEB, Map.of(Source.TAVILY_WEB, Set.of("photoCandidates")), Set.of(), Set.of(), Set.of())).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void expiredMissingOrWrongSourceProfileIsNeverAuthorized() {
        var request = new NeutralEnrichmentDispatch(NAVER_DIRECT_HTTP, Map.of(Source.NAVER_PUBLIC_HTML, Set.of()), Set.of("name", "address"), Set.of(), Set.of());
        assertThat(request.permits(Map.of(), NOW)).isFalse();
        assertThat(request.permits(Map.of(Source.NAVER_PUBLIC_HTML, full(Source.TAVILY_WEB)), NOW)).isFalse();
        assertThat(request.permits(Map.of(Source.NAVER_PUBLIC_HTML, full(Source.NAVER_PUBLIC_HTML)), NOW.plusSeconds(100))).isFalse();
    }
}
