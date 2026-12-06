package com.pinpop.extractionjob.benchmark;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaidPilotDirectoryTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<UUID> OWNERS = IntStream.range(0, 12)
            .mapToObj(index -> new UUID(1L, index)).toList();

    @Test void packaged105PlanBindsEveryRepeatedSourceToANewOwnerScopedRequest() throws Exception {
        JsonNode plan = plan();
        UUID campaign = new UUID(2L, 1L);
        var directory = directory(campaign, OWNERS, plan);
        assertThat(directory.rows()).hasSize(105);
        var requests = new HashSet<UUID>();
        int[] sources = new int[35];
        for (var row : directory.rows()) {
            JsonNode input = plan.path("jobs").get(row.sequence());
            assertThat(row.owner()).isEqualTo(OWNERS.get(input.path("ownerSlot").asInt()));
            assertThat(row.profile().name()).isEqualTo(input.path("resultProfile").asText());
            assertThat(row.sourceIndex()).isEqualTo(input.path("index").asInt());
            assertThat(row.clientRequest()).isEqualTo(PaidPilotDirectory.clientRequest(campaign, row.sequence()));
            assertThat(row.clientRequest().version()).isEqualTo(4);
            assertThat(requests.add(row.clientRequest())).isTrue();
            sources[row.sourceIndex()]++;
        }
        assertThat(sources).containsOnly(3);
    }

    @Test void finitePlanRejectsEmptyOrOversizedRowsAndNonUniqueOwners() throws Exception {
        var empty = (ObjectNode) plan(); empty.putArray("jobs");
        assertThatThrownBy(() -> directory(new UUID(2L, 1L), OWNERS, empty)).isInstanceOf(IllegalStateException.class);
        var full = (ObjectNode) plan(); var row = full.path("jobs").get(0).deepCopy();
        var rows = full.putArray("jobs");
        for (int i = 0; i < 500; i++) rows.add(row.deepCopy());
        assertThat(directory(new UUID(2L, 1L), OWNERS, full).rows()).hasSize(500);
        rows.add(row.deepCopy());
        assertThatThrownBy(() -> directory(new UUID(2L, 1L), OWNERS, full)).isInstanceOf(IllegalStateException.class);
        var duplicateOwners = new ArrayList<>(OWNERS); duplicateOwners.set(1, duplicateOwners.get(0));
        JsonNode plan = plan();
        assertThatThrownBy(() -> directory(new UUID(2L, 1L), duplicateOwners, plan)).isInstanceOf(IllegalStateException.class);
    }

    @Test void requestIdentityPreservesCampaignAndSequenceFences() {
        UUID campaign = new UUID(2L, 1L);
        assertThat(PaidPilotDirectory.clientRequest(campaign, 104))
                .isNotEqualTo(PaidPilotDirectory.clientRequest(campaign, 103))
                .isNotEqualTo(PaidPilotDirectory.clientRequest(new UUID(2L, 2L), 104));
        assertThatThrownBy(() -> PaidPilotDirectory.clientRequest(campaign, -1)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> PaidPilotDirectory.clientRequest(campaign, 500)).isInstanceOf(IllegalStateException.class);
    }

    private static JsonNode plan() throws Exception {
        try (var input = PaidPilotDirectoryTest.class.getResourceAsStream("/async-extraction-capacity/live-plan.json")) {
            return JSON.readTree(input);
        }
    }
    private static PaidPilotDirectory directory(UUID campaign, List<UUID> owners, JsonNode plan) {
        return new PaidPilotDirectory(campaign, owners, plan, () -> { throw new AssertionError("fixture must not access a database"); });
    }
}
