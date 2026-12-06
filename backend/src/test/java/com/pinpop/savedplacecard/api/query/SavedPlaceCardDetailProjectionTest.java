package com.pinpop.savedplacecard.api.query;

import static org.assertj.core.api.Assertions.*;
import java.time.Instant;
import java.util.*;
import com.pinpop.savedplacecard.application.port.in.query.MapFirstSavedEnrichment;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.http.ResponseEntity;

class SavedPlaceCardDetailProjectionTest {
	private static final UUID CITE = UUID.fromString("00000000-0000-0000-0000-000000000001");
	private static final Instant NOW = Instant.parse("2026-10-05T01:00:00Z");
	@Test void absentSelectorIsLegacyAndOnlyOneExactSelectorIsAccepted() {
		var request = new MockHttpServletRequest();
		assertThat(SavedPlaceCardDetailProjection.selector(request)).isEqualTo(SavedPlaceCardDetailProjection.Selector.LEGACY);
		for (String value : List.of("", "unknown", "map-first-v1, map-first-v1", " map-first-v1")) {
			request = new MockHttpServletRequest(); request.addHeader("X-PinPop-Enrichment-Projection", value);
			assertThat(SavedPlaceCardDetailProjection.selector(request)).isEqualTo(SavedPlaceCardDetailProjection.Selector.INVALID);
		}
		request = new MockHttpServletRequest(); request.addHeader("X-PinPop-Enrichment-Projection", "map-first-v1");
		assertThat(SavedPlaceCardDetailProjection.selector(request)).isEqualTo(SavedPlaceCardDetailProjection.Selector.MAP_FIRST);
		request.addHeader("X-PinPop-Enrichment-Projection", "map-first-v1");
		assertThat(SavedPlaceCardDetailProjection.selector(request)).isEqualTo(SavedPlaceCardDetailProjection.Selector.INVALID);
	}
	@Test void nullMetadataAndLegacyFailurePreservePrivacyAndNeverRecoverByAnotherGet() {
		var original = legacy("pinpop-saved-place-card-detail.v2", 0);
		var wrapped = SavedPlaceCardDetailProjection.wrap(original, null);
		assertThat(wrapped.getStatusCode().value()).isEqualTo(200);
		var root = SavedPlaceCardQueryJson.mapper().readTree(wrapped.getBody());
		assertThat(root.get("detail")).isEqualTo(SavedPlaceCardQueryJson.mapper().readTree(original.getBody()));
		assertThat(root.get("mapFirstEnrichment").isNull()).isTrue();
		assertThat(wrapped.getHeaders().getCacheControl()).isEqualTo("private, no-store, max-age=0");
		var error = SavedPlaceCardQueryHttpResponses.problem(SavedPlaceCardQueryProblemCode.PLACE_CARD_NOT_FOUND);
		assertThat(SavedPlaceCardDetailProjection.wrap(error, null)).isSameAs(error); assertThat(error.getBody()).hasSizeLessThan(8192);
	}
	@Test void wholeV4CapIsExactAndDoesNotTrimValuesToFit() {
		var original = legacy("pinpop-saved-place-card-detail.v2", 0);
		List<MapFirstSavedEnrichment.Conflict> conflicts = new ArrayList<>();
		for (int c = 0; c < 32; c++) conflicts.add(conflict(Collections.nCopies(48, "x".repeat(1200))));
		int remaining = SavedPlaceCardDetailProjection.MAX_BYTES - SavedPlaceCardDetailProjection.wrap(original, metadata(conflicts)).getBody().length;
		for (int c = 0; c < conflicts.size(); c++) {
			List<String> values = new ArrayList<>(conflicts.get(c).alternatives().stream().map(MapFirstSavedEnrichment.Alternative::value).toList());
			for (int i = 0; i < values.size(); i++) { int add = Math.min(4096 - values.get(i).length(), remaining); values.set(i, values.get(i) + "x".repeat(add)); remaining -= add; }
			conflicts.set(c, conflict(values));
		}
		assertThat(remaining).isZero();
		var exactly = SavedPlaceCardDetailProjection.wrap(original, metadata(conflicts));
		assertThat(exactly.getStatusCode().value()).isEqualTo(200); assertThat(exactly.getBody()).hasSize(2_097_152);
		var values = new ArrayList<>(conflicts.getLast().alternatives().stream().map(MapFirstSavedEnrichment.Alternative::value).toList());
		values.set(values.size() - 1, values.getLast() + "x"); conflicts.set(conflicts.size() - 1, conflict(values));
		var tooLarge = SavedPlaceCardDetailProjection.wrap(original, metadata(conflicts));
		assertThat(tooLarge.getStatusCode().value()).isEqualTo(500); assertThat(tooLarge.getBody()).hasSizeLessThan(8192);
	}
	@Test void v2AndV3NestedCapsRemainSeparateFromTwoMiBWrapper() {
		for (var entry : Map.of("pinpop-saved-place-card-detail.v2", 262_144, "pinpop-saved-place-card-detail.v3", 1_048_576).entrySet()) {
			int overhead = legacy(entry.getKey(), 0).getBody().length;
			assertThat(SavedPlaceCardDetailProjection.wrap(legacy(entry.getKey(), entry.getValue() - overhead), null).getStatusCode().value()).isEqualTo(200);
			assertThat(SavedPlaceCardDetailProjection.wrap(legacy(entry.getKey(), entry.getValue() - overhead + 1), null).getStatusCode().value()).isEqualTo(500);
		}
	}
	@Test void nativeKeywordByteLimitAndGraphAreEnforcedBeforeSerialization() {
		assertThatCode(() -> new MapFirstSavedEnrichment.Keyword("가".repeat(21) + "a", List.of(CITE))).doesNotThrowAnyException();
		assertThatThrownBy(() -> new MapFirstSavedEnrichment.Keyword("가".repeat(21) + "aa", List.of(CITE))).isInstanceOf(IllegalArgumentException.class);
	}
    @Test void newSelectorAndV6KeepTheV5BaseIdenticalWithoutLeakingDescriptionToLegacyWire() {
        var request = new MockHttpServletRequest(); request.addHeader("X-PinPop-Enrichment-Projection", "map-first-v2");
        assertThat(SavedPlaceCardDetailProjection.selector(request)).isEqualTo(SavedPlaceCardDetailProjection.Selector.MAP_FIRST_DESCRIPTION);
        var base = metadata(List.of());
        var value = new MapFirstSavedEnrichment(base.status(), base.researchedAt(), base.facts(), base.citations(), base.keywords(), base.conflicts(), base.warnings(),
            new MapFirstSavedEnrichment.Description("혼자 식사하기 좋은 카페예요.", List.of(CITE)));
        var original = legacy("pinpop-saved-place-card-detail.v5", 0);
        var json = SavedPlaceCardQueryJson.mapper();
        var newWire = SavedPlaceCardDetailProjection.wrap(original, value, QueryDiagnosticObserver.NONE, true);
        assertThat(newWire.getStatusCode().value()).isEqualTo(200);
        var root = json.readTree(newWire.getBody());
        assertThat(root.get("schemaVersion").stringValue()).isEqualTo("pinpop-saved-place-card-detail.v6");
        var outer = (tools.jackson.databind.node.ObjectNode) root.get("mapFirstEnrichment").deepCopy();
        assertThat(outer.remove("description").get("text").stringValue()).isEqualTo(value.description().text());
        assertThat(root.get("detail").get("mapFirstEnrichment")).isEqualTo(outer);
        assertThat(new String(SavedPlaceCardDetailProjection.wrap(original, value).getBody(), java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("\"description\"");
        var noDescription = json.readTree(SavedPlaceCardDetailProjection.wrap(legacy("pinpop-saved-place-card-detail.v2", 0), base, QueryDiagnosticObserver.NONE, true).getBody());
        assertThat(noDescription.get("mapFirstEnrichment").get("description").isNull()).isTrue();
        request.addHeader("X-PinPop-Enrichment-Projection", "map-first-v1");
        assertThat(SavedPlaceCardDetailProjection.selector(request)).isEqualTo(SavedPlaceCardDetailProjection.Selector.INVALID);
    }
	private static ResponseEntity<byte[]> legacy(String schema, int extra) { return SavedPlaceCardQueryHttpResponses.successBytes(SavedPlaceCardQueryJson.mapper().writeValueAsBytes(Map.of("schemaVersion", schema, "padding", "x".repeat(extra)))); }
	private static MapFirstSavedEnrichment.Conflict conflict(List<String> values) { return new MapFirstSavedEnrichment.Conflict("PARKING", values.stream().map(value -> new MapFirstSavedEnrichment.Alternative(value, List.of(CITE))).toList(), null, "UNRESOLVED"); }
	private static MapFirstSavedEnrichment metadata(List<MapFirstSavedEnrichment.Conflict> conflicts) {
		return new MapFirstSavedEnrichment("READY", NOW,
				List.of("MENU", "PRICE", "PARKING", "BUSINESS_HOURS").stream().map(field -> new MapFirstSavedEnrichment.Fact(UUID.randomUUID(), field, "합성 " + field, List.of(CITE))).toList(),
				List.of(new MapFirstSavedEnrichment.Citation(CITE, "KAKAO_MAP_PLACE_PAGE", "TAVILY_EXTRACT", "https://place.map.kakao.com/123", null, null, NOW)),
				List.of(new MapFirstSavedEnrichment.Keyword("혼밥", List.of(CITE))), conflicts, List.of(new MapFirstSavedEnrichment.Warning("CONFLICT", "PARKING")));
	}
}
