package com.pinpop.petcompanion.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Java normalization, compatibility table and sanitizeSlots must match the Shared TypeScript golden exactly. */
class PetQuestionGoldenParityTest {
    static final String RESOURCE = "/petcompanion/pet-question-normalization-v1.json";

    static byte[] backendCopy() throws IOException {
        try (InputStream stream = PetQuestionGoldenParityTest.class.getResourceAsStream(RESOURCE)) {
            assertThat(stream).isNotNull();
            return stream.readAllBytes();
        }
    }

    static JsonNode golden() throws IOException { return JsonMapper.builder().build().readTree(backendCopy()); }

    @Test void backendCopyIsByteIdenticalToShared() throws IOException {
        Path shared = Path.of("..", "frontend", "packages", "shared", "src", "pet-companion", "fixtures", "pet-question-normalization-v1.json");
        assertThat(shared).exists();
        assertThat(Arrays.equals(Files.readAllBytes(shared), backendCopy())).isTrue();
        assertThat(golden().get("version").stringValue()).isEqualTo("pet-question-normalization-v1");
        assertThat(golden().get("policyVersion").stringValue()).isEqualTo("pet-intent-v1");
    }

    @Test void normalizationMatchesEveryGoldenCase() throws IOException {
        var cases = golden().get("normalization");
        assertThat(cases.size()).isGreaterThanOrEqualTo(20);
        for (JsonNode item : cases) {
            String expected = item.get("output").isNull() ? null : item.get("output").stringValue();
            assertThat(PetQuestionText.normalize(item.get("input").stringValue()).orElse(null)).as(item.get("name").stringValue()).isEqualTo(expected);
        }
        assertThat(PetQuestionText.normalize(null)).isEmpty();
    }

    @Test void sanitizeMatchesEveryGoldenCase() throws IOException {
        for (JsonNode item : golden().get("sanitize")) {
            var intent = PetIntent.valueOf(item.get("intent").stringValue());
            assertThat(PetSlotCompatibility.sanitize(intent, slots(item.get("slots")))).as(item.toString()).isEqualTo(slots(item.get("expected")));
        }
    }

    @Test void compatibilityTableMatchesInIntentOrder() throws IOException {
        var table = golden().get("compatibility");
        List<String> names = new ArrayList<>();
        table.propertyNames().forEach(names::add);
        assertThat(names).containsExactly(Arrays.stream(PetIntent.values()).map(Enum::name).toArray(String[]::new));
        for (PetIntent intent : PetIntent.values()) {
            var rule = PetSlotCompatibility.rule(intent);
            var expected = table.get(intent.name());
            assertThat(rule.time()).isEqualTo(expected.get("time").booleanValue());
            assertThat(rule.category()).isEqualTo(expected.get("category").booleanValue());
            assertThat(rule.period()).isEqualTo(expected.get("period").booleanValue());
            assertThat(rule.visit()).isEqualTo(expected.get("visit").booleanValue());
            List<PetRegion.Kind> kinds = new ArrayList<>();
            expected.get("region").forEach(kind -> kinds.add(PetRegion.Kind.valueOf(kind.stringValue())));
            assertThat(rule.region()).containsExactlyInAnyOrderElementsOf(kinds);
        }
    }

    @Test void modelIntentsSwapHelpForUnknown() {
        assertThat(Arrays.stream(PetModelIntent.values()).map(Enum::name))
            .containsExactly("NEARBY_SAVED", "PLAN_DAY", "RECOMMEND_UNVISITED", "SEARCH_LIBRARY", "RECALL_VISITS", "SHOW_JOBS", "UNKNOWN");
        assertThat(PetModelIntent.RECOMMEND_UNVISITED.understood()).isEqualTo(PetIntent.RECOMMEND_UNVISITED);
        assertThatThrownBy(PetModelIntent.UNKNOWN::understood).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new PetRegion.Span(2, 2)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PetRegion.Span(0, 401)).isInstanceOf(IllegalArgumentException.class);
    }

    private static PetSlots slots(JsonNode node) {
        JsonNode region = node.get("region");
        PetRegion parsed = region.isNull() ? null : region.get("kind").stringValue().equals("NEARBY") ? new PetRegion.Nearby()
            : new PetRegion.Span(region.get("start").intValue(), region.get("end").intValue());
        return new PetSlots(constant(node.get("time"), PetTime.class), constant(node.get("category"), PetCategory.class), parsed,
            constant(node.get("period"), PetPeriod.class), constant(node.get("visit"), PetVisit.class));
    }

    private static <E extends Enum<E>> E constant(JsonNode node, Class<E> type) {
        return node.isNull() ? null : Enum.valueOf(type, node.stringValue());
    }
}
