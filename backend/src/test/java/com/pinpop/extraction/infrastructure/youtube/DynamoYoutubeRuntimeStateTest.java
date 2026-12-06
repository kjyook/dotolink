package com.pinpop.extraction.infrastructure.youtube;

import static org.assertj.core.api.Assertions.assertThat;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromBool;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromN;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromS;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.fromSs;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;

class DynamoYoutubeRuntimeStateTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant EXPIRY = NOW.plusSeconds(120);
    private static final UUID OWNER = UUID.randomUUID();
    private static final String VIDEO = "TESTONLY001";
    private static final String TABLE = "synthetic-youtube-policy";

    @Test void fixedSamplePolicyStillRequiresTheVideoAndOwner() {
        var policy = read(fixedSample()).rights().orElseThrow();

        assertThat(policy.authorizationRef()).isNull();
        assertThat(policy.allowsVideo(VIDEO)).isTrue();
        assertThat(policy.allowsVideo("TESTONLY002")).isFalse();
        assertThat(policy.allows(OWNER, NOW)).isTrue();
        assertThat(policy.allows(UUID.randomUUID(), NOW)).isFalse();
        assertThat(policy.allows(OWNER, EXPIRY)).isFalse();
    }

    @Test void publicPolicyUsesTheAuthorizationReferenceAndNeedsNoVideoList() {
        var policy = read(publicPolicy()).rights().orElseThrow();

        assertThat(policy.authorizationRef()).isEqualTo("sample-approval.2026_v1");
        assertThat(policy.videos()).isEmpty();
        assertThat(policy.allowsVideo("TESTONLY002")).isTrue();
        assertThat(policy.allows(OWNER, NOW)).isTrue();
        assertThat(policy.allows(UUID.randomUUID(), NOW)).isFalse();
        assertThat(policy.active(EXPIRY)).isFalse();
        assertThat(policy.normalizeText()).isFalse();
        assertThat(policy.toString()).doesNotContain(policy.authorizationRef());
    }

    @ParameterizedTest
    @MethodSource("invalidPolicies")
    void malformedOrAmbiguousPoliciesFailClosed(Map<String, AttributeValue> row) {
        assertThat(read(row).rights()).isEmpty();
    }

    private static Stream<Map<String, AttributeValue>> invalidPolicies() {
        return Stream.of(
                Map.of(),
                with(fixedSample(), "videos", fromSs(List.of())),
                with(fixedSample(), "videos", fromSs(List.of("*"))),
                with(publicPolicy(), "schemaVersion", fromS("2")),
                with(publicPolicy(), "schemaVersion", fromN("3")),
                with(publicPolicy(), "authorizationRef", null),
                with(publicPolicy(), "authorizationRef", fromS("")),
                with(publicPolicy(), "authorizationRef", fromS("*/account")),
                with(publicPolicy(), "authorizationRef", fromS("a".repeat(129))),
                with(publicPolicy(), "videos", fixedSample().get("videos")),
                with(publicPolicy(), "owners", fromSs(List.of())),
                with(publicPolicy(), "owners", fromSs(IntStream.rangeClosed(1, 101)
                        .mapToObj(index -> YoutubeRuntimeState.digest("owner:" + index)).toList())),
                with(publicPolicy(), "expiresAt", fromS("invalid")),
                with(publicPolicy(), "normalizeText", fromS("false")),
                with(publicPolicy(), "sk", fromS("other")),
                with(publicPolicy(), "extra", fromS("ignored")));
    }

    private static Map<String, AttributeValue> commonFields() {
        return Map.of("pk", fromS("policy"), "sk", fromS("active"), "expiresAt", fromS(EXPIRY.toString()),
                "owners", fromSs(List.of(YoutubeRuntimeState.digest("owner:" + OWNER))), "normalizeText", fromBool(false));
    }

    private static Map<String, AttributeValue> fixedSample() {
        return with(commonFields(), "videos", fromSs(List.of(YoutubeRuntimeState.digest("video:" + VIDEO))));
    }

    private static Map<String, AttributeValue> publicPolicy() {
        return with(with(commonFields(), "schemaVersion", fromN("2")), "authorizationRef", fromS("sample-approval.2026_v1"));
    }

    private static Map<String, AttributeValue> with(Map<String, AttributeValue> original, String field, AttributeValue value) {
        var result = new HashMap<>(original);
        if (value == null) result.remove(field);
        else result.put(field, value);
        return result;
    }

    private static DynamoYoutubeRuntimeState read(Map<String, AttributeValue> row) {
        return new DynamoYoutubeRuntimeState(new DynamoDbClient() {
            @Override public String serviceName() { return SERVICE_NAME; }
            @Override public void close() { }
            @Override public GetItemResponse getItem(GetItemRequest request) {
                assertThat(request.tableName()).isEqualTo(TABLE);
                assertThat(request.consistentRead()).isTrue();
                assertThat(request.key()).isEqualTo(Map.of("pk", fromS("policy"), "sk", fromS("active")));
                return GetItemResponse.builder().item(row).build();
            }
        }, TABLE);
    }
}
