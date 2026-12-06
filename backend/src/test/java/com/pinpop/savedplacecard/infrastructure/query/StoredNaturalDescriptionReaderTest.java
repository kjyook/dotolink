package com.pinpop.savedplacecard.infrastructure.query;

import static org.assertj.core.api.Assertions.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class StoredNaturalDescriptionReaderTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-10-15T00:00:00Z");
    private static final String ITEM = "00000000-0000-4000-8000-000000000001", CITE = "00000000-0000-4000-8000-000000000002";
    private static JsonNode facts() { return JSON.valueToTree(List.of(Map.of("id", ITEM, "type", "SIGNATURE_FEATURE", "value", Map.of("text", "혼밥"), "citationIds", List.of(CITE)))); }
    private static JsonNode citations() { return JSON.readTree("[{\"id\":\""+CITE+"\",\"sourceKind\":\"GENERAL_WEB_PAGE\",\"retrievalMethod\":\"TAVILY_SEARCH\",\"sourceUrl\":\"https://example.org/place\",\"sourceTitle\":null,\"publishedAt\":null,\"observedAt\":\""+NOW+"\"}]"); }
    private static tools.jackson.databind.node.ObjectNode metadata() { return (tools.jackson.databind.node.ObjectNode) JSON.valueToTree(Map.of("conflicts", List.of(), "warnings", List.of(),
        "descriptionGeneration", Map.of("policyVersion", "map-first-description.v1", "status", "GENERATED", "reason", "GENERATED", "text", "혼자 식사하기 좋은 곳이에요.", "itemRefs", List.of(ITEM), "citationIds", List.of(CITE)))); }
    @Test void keepsDerivedDescriptionAndExactReferenceCitationUnionWithoutChangingTheBase() {
        var value = StoredMapFirstEnrichmentReader.read("PARTIAL", NOW, facts(), citations(), metadata());
        assertThat(value.description().text()).isEqualTo("혼자 식사하기 좋은 곳이에요.");
        assertThat(value.description().citationIds()).containsExactly(UUID.fromString(CITE));
        assertThat(value.keywords()).singleElement().satisfies(keyword -> assertThat(keyword.text()).isEqualTo("혼밥"));
        var legacy = metadata(); legacy.remove("descriptionGeneration");
        assertThat(StoredMapFirstEnrichmentReader.read("PARTIAL", NOW, facts(), citations(), legacy).description()).isNull();
    }
    @Test void malformedExtensionAloneIsNullButBaseValidationIsStillStrict() {
        for (var mutate : List.<java.util.function.Consumer<tools.jackson.databind.node.ObjectNode>>of(
            row -> row.put("policyVersion", "unknown"), row -> row.put("reason", "UNKNOWN"), row -> row.put("text", ""),
            row -> row.put("text", "x".repeat(201)), row -> row.set("itemRefs", JSON.valueToTree(List.of(CITE))),
            row -> row.set("itemRefs", JSON.valueToTree(List.of(ITEM, ITEM))), row -> row.set("citationIds", JSON.valueToTree(List.of(ITEM))),
            row -> row.put("extra", true))) {
            var metadata = metadata(); mutate.accept((tools.jackson.databind.node.ObjectNode) metadata.get("descriptionGeneration"));
            var value = StoredMapFirstEnrichmentReader.read("PARTIAL", NOW, facts(), citations(), metadata);
            assertThat(value.description()).isNull(); assertThat(value.keywords()).hasSize(1); assertThat(value.citations()).hasSize(1);
        }
        var invalid = metadata(); invalid.put("unexpected", true);
        assertThatThrownBy(() -> StoredMapFirstEnrichmentReader.read("PARTIAL", NOW, facts(), citations(), invalid)).isInstanceOf(IllegalArgumentException.class);
    }
}
