package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.*;
import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDescription;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDescription.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class MapFirstDescriptionAdapterTest {
    @Test void policyV1PinsTheWritingPromptAndSchemaBytes() throws Exception {
        for (var resource : Map.of("system-v1.txt", "a8524d97e7f3a1b2fe7e53cd89a542066d61a135c58cd73ca2affab1c077dc36",
            "output-schema-v1.json", "c212d1187a111fc1ad1328e274b2a6789b600b8667c5ae837f3c0f73db344f86").entrySet()) {
            try (var stream = getClass().getClassLoader().getResourceAsStream("place-enrichment/map-first-description-v1/" + resource.getKey())) {
                assertThat(stream).isNotNull();
                assertThat(HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(stream.readAllBytes())))
                    .as("Changing immutable resources requires an additive policy version").isEqualTo(resource.getValue());
            }
        }
    }
    private static final UUID ITEM = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID CITE = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final Map<UUID, Material> MATERIALS = Map.of(ITEM, new Material("FEATURE_REVIEW", "조용한 분위기", List.of(CITE)));
    private static String output(Object... sentences) {
        return JsonMapper.builder().build().writeValueAsString(Map.of("sentences", List.of(sentences)));
    }
    private static Map<String, Object> sentence(String text, Object... refs) {
        return Map.of("text", text, "itemRefs", List.of(refs));
    }
    @Test void joinsOnlyModelSentencesAndDerivesReferencesWithoutAddingFacts() {
        var result = MapFirstDescriptionAdapter.parse(output(sentence("조용하다는 평이 있어요.", ITEM.toString()),
                sentence("차분한 분위기를 찾을 때 살펴보세요.", ITEM.toString())), MATERIALS);
        assertThat(result.status()).isEqualTo(Status.GENERATED);
        assertThat(result.text()).isEqualTo("조용하다는 평이 있어요. 차분한 분위기를 찾을 때 살펴보세요.");
        assertThat(result.itemRefs()).containsExactly(ITEM);
        assertThat(result.citationIds()).containsExactly(CITE);
        assertThat(result.toString()).doesNotContain(result.text(), ITEM.toString(), CITE.toString());
    }
    @Test void everySentenceNeedsItsOwnNonemptyKnownDistinctReferences() {
        for (String wire : List.of(
                output(sentence("조용하다는 평이 있어요.", ITEM.toString()), sentence("두 번째 문장이에요.")),
                output(sentence("설명이에요.")),
                output(sentence("설명이에요.", OTHER.toString())),
                output(sentence("설명이에요.", ITEM.toString(), ITEM.toString())),
                output(sentence("설명이에요.", "0-0-0-0-1")),
                output(sentence("설명이에요.", 1)))) {
            var result = MapFirstDescriptionAdapter.parse(wire, MATERIALS);
            assertThat(result.reason()).as(wire).isEqualTo(Reason.INVALID_REFERENCES);
            assertThat(result.text()).isNull(); assertThat(result.itemRefs()).isEmpty();
        }
    }
    @Test void emptyOutputIsAnExplicitSkipNotAnInformationFailure() {
        var result = MapFirstDescriptionAdapter.parse(output(), MATERIALS);
        assertThat(result.status()).isEqualTo(Status.SKIPPED); assertThat(result.reason()).isEqualTo(Reason.EMPTY_OUTPUT);
        assertThat(result.text()).isNull(); assertThat(result.citationIds()).isEmpty();
    }
    @Test void enforcesClosedShapeSentenceAndJoinedTextBounds() {
        for (String wire : List.of(
                output(sentence("", ITEM.toString())),
                output(sentence("가".repeat(201), ITEM.toString())),
                output(sentence("😀".repeat(151), ITEM.toString())),
                output(sentence("a".repeat(100), ITEM.toString()), sentence("b".repeat(100), ITEM.toString())),
                output(sentence("a", ITEM.toString()), sentence("b", ITEM.toString()), sentence("c", ITEM.toString())),
                "{\"sentences\":[],\"extra\":true}", "{\"sentences\":null}")) {
            assertThat(MapFirstDescriptionAdapter.parse(wire, MATERIALS).reason()).as(wire).isEqualTo(Reason.INVALID_SCHEMA);
        }
        assertThat(MapFirstDescriptionAdapter.parse(output(sentence("가".repeat(200), ITEM.toString())), MATERIALS).status()).isEqualTo(Status.GENERATED);
        assertThat(MapFirstDescriptionAdapter.parse(output(sentence("😀".repeat(150), ITEM.toString())), MATERIALS).status()).isEqualTo(Status.GENERATED);
    }
    @Test void invalidJsonAndDuplicateKeysAreNotAccepted() {
        for (String wire : List.of("not-json", "{\"sentences\":[],\"sentences\":[]}", "{\"sentences\":[]} {}"))
            assertThat(MapFirstDescriptionAdapter.parse(wire, MATERIALS).reason()).isEqualTo(Reason.INVALID_JSON);
    }
    @Test void unresolvedFieldsAndAlternativesNeverBecomeWritingMaterial() {
        var now = Instant.parse("2026-10-15T00:00:00Z");
        var hours = new MapFirstSnapshot.Fact(OTHER, Field.BUSINESS_HOURS, "10:00~18:00", List.of(CITE));
        var keyword = new MapFirstSnapshot.Keyword(ITEM, "조용한 분위기", List.of(CITE));
        var conflict = new MapFirstSnapshot.Conflict(Field.BUSINESS_HOURS,
                List.of(new MapFirstSnapshot.Alternative("11:00~19:00", List.of(CITE))), null, "UNRESOLVED");
        var snapshot = new MapFirstSnapshot(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "PARTIAL", now,
                List.of(hours), List.of(new MapFirstSnapshot.Citation(CITE, "GENERAL_WEB_PAGE", "TAVILY_SEARCH",
                    "https://example.org/place", "합성 자료", null, now)), List.of(keyword), List.of(conflict), List.of());
        var input = snapshot.descriptionMaterials();
        assertThat(input.keySet()).containsExactly(ITEM); assertThat(snapshot.facts()).containsExactly(hours);
        var good = MapFirstDescriptionAdapter.parse(output(sentence("조용하다는 평이 있어요.", ITEM.toString())), input);
        assertThat(snapshot.withDescription(good).facts()).isEqualTo(snapshot.facts());
        assertThatThrownBy(() -> snapshot.withDescription(new MapFirstDescription(MapFirstDescription.POLICY,
                Status.GENERATED, Reason.GENERATED, "영업시간이에요.", List.of(OTHER), List.of(CITE))))
                .isInstanceOf(IllegalArgumentException.class);
    }
    @Test void promptContentInstructionIsNotMisrepresentedAsAUniversalContentFilter() {
        String literal = "<b>조용해요</b> [안내](https://example.org)";
        assertThat(MapFirstDescriptionAdapter.parse(output(sentence(literal, ITEM.toString())), MATERIALS).text()).isEqualTo(literal);
        // Production UI tests separately assert plaintext escaping and absence of automatic links.
    }
    @Test void statusAndReasonPairsAreClosedAndAbsentValuesCannotCarryText() {
        assertThatThrownBy(() -> new MapFirstDescription(MapFirstDescription.POLICY, Status.FAILED,
                Reason.NO_MATERIAL, null, List.of(), List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MapFirstDescription(MapFirstDescription.POLICY, Status.SKIPPED,
                Reason.NO_MATERIAL, "남은 텍스트", List.of(), List.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
