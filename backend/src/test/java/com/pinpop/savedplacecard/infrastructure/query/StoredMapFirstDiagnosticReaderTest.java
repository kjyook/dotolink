package com.pinpop.savedplacecard.infrastructure.query;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticContext;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardDiagnosticPort;
import com.pinpop.savedplacecard.domain.query.MapFirstEnrichmentRecord;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class StoredMapFirstDiagnosticReaderTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant NOW = Instant.parse("2026-10-10T20:00:00Z");
    private static final String ID = "01234567-89ab-4def-8123-456789abcdef";
    private static final String VALID_FACTS = "[{\"id\":\"" + ID + "\",\"type\":\"REPRESENTATIVE_MENU\",\"value\":{\"text\":\"PRIVATE_MENU_CANARY\"},\"citationIds\":[]}]";
    private static final JsonNode META = JSON.readTree("{\"conflicts\":[],\"warnings\":[]}");

    @ParameterizedTest @ValueSource(strings = {"SHAPE", "TYPE", "UUID", "DATE"})
    void everyReaderFailureHasExactlyOneAuthoritativeRejectionAndKeepsTheOriginalException(String variant) {
        JsonNode facts = JSON.readTree(switch (variant) {
            case "SHAPE" -> "{}";
            case "TYPE" -> VALID_FACTS.replace("\"PRIVATE_MENU_CANARY\"", "42");
            case "UUID" -> VALID_FACTS.replace(ID, "PRIVATE_INVALID_UUID_CANARY");
            default -> VALID_FACTS;
        });
        JsonNode citations = JSON.readTree(variant.equals("DATE")
                ? "[{\"id\":\"" + ID + "\",\"sourceKind\":\"KAKAO_MAP\",\"retrievalMethod\":\"MAP_CAPTURE\",\"sourceUrl\":\"https://private.example/PRIVATE_URL_CANARY\",\"sourceTitle\":null,\"publishedAt\":null,\"observedAt\":\"PRIVATE_INVALID_DATE_CANARY\"}]"
                : "[]");
        Throwable baseline = catchThrowable(() -> StoredMapFirstEnrichmentReader.read("READY", NOW, facts, citations, META));
        List<Event> events = new ArrayList<>();
        try (var scope = SavedPlaceCardDiagnosticContext.open(observer(events, false))) {
            assertThat(catchThrowable(() -> StoredMapFirstEnrichmentReader.read("READY", NOW, facts, citations, META)))
                    .isExactlyInstanceOf(baseline.getClass()).hasMessage(baseline.getMessage());
        }
        assertThat(events).filteredOn(event -> event.branch() == Boundary.METADATA_VALIDATE)
                .hasSize(1).allMatch(event -> event.outcome() == Outcome.REJECTED && event.reason() == Reason.INVALID_METADATA);
        assertThat(events).noneMatch(event -> event.outcome() == Outcome.PASSED || event.toString().contains("PRIVATE_"));
        try (var scope = SavedPlaceCardDiagnosticContext.open(observer(new ArrayList<>(), true))) {
            assertThat(catchThrowable(() -> StoredMapFirstEnrichmentReader.read("READY", NOW, facts, citations, META)))
                    .isExactlyInstanceOf(baseline.getClass()).hasMessage(baseline.getMessage());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void validGraphIsAcceptedOnceAndObservationFailureCannotChangeItsValue(boolean observerFailure) {
        JsonNode facts = JSON.readTree(VALID_FACTS), citations = JSON.readTree("[]");
        MapFirstEnrichmentRecord baseline = StoredMapFirstEnrichmentReader.read("READY", NOW, facts, citations, META);
        List<Event> events = new ArrayList<>();
        try (var scope = SavedPlaceCardDiagnosticContext.open(observer(events, observerFailure))) {
            assertThat(StoredMapFirstEnrichmentReader.read("READY", NOW, facts, citations, META)).isEqualTo(baseline);
        }
        if (!observerFailure) assertThat(events).filteredOn(event -> event.branch() == Boundary.METADATA_VALIDATE)
                .hasSize(1).allMatch(event -> event.outcome() == Outcome.PASSED && event.reason() == Reason.MAP_FIRST);
        assertThat(events).noneMatch(event -> event.outcome() == Outcome.REJECTED || event.toString().contains("PRIVATE_"));
    }

    private static SavedPlaceCardDiagnosticPort observer(List<Event> events, boolean fail) {
        return new SavedPlaceCardDiagnosticPort() {
            @Override public void job(UUID alreadyReadJob) { }
            @Override public void record(Event event) {
                if (fail) throw new IllegalStateException("PRIVATE_OBSERVER_CANARY");
                events.add(event);
            }
        };
    }
}
