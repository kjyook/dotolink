package com.pinpop.extraction.infrastructure.youtube;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pinpop.extraction.infrastructure.youtube.YoutubeRuntimeState.SessionStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueRequest;
import software.amazon.awssdk.services.secretsmanager.model.GetSecretValueResponse;

class YoutubeAwsRuntimeTest {
    private static final String ARN =
            "arn:aws:secretsmanager:ap-northeast-2:123456789012:secret:pinpop-prod/youtube-session-abcdef";
    private static final String TABLE = "pinpop-prod-youtube-runtime";
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String VIDEO = "TESTONLY001";
    private static final String RAW_VERSION = "aaaaaaaa-aaaa-4aaa-aaaa-aaaaaaaaaaaa";
    private static final String SYNTHETIC_SESSION = """
            {"metadataApiKey":"synthetic-only-not-an-api-key-000",
              "cookie":"SAPISID=synthetic-only",
              "context":{"client":{"clientName":"WEB"}},"headers":{}}
            """;

    @Test void secretFetchPinsTheExactArnAndStageAndRejectsStaleResponses() {
        var client = mock(SecretsManagerClient.class);
        when(client.getSecretValue(ArgumentMatchers.<Consumer<GetSecretValueRequest.Builder>>any())).thenAnswer(invocation -> {
            var builder = GetSecretValueRequest.builder();
            invocation.<Consumer<GetSecretValueRequest.Builder>>getArgument(0).accept(builder);
            var request = builder.build();
            assertThat(request.secretId()).isEqualTo(ARN);
            assertThat(request.versionStage()).isEqualTo("AWSCURRENT");
            return response("AWSCURRENT");
        }).thenReturn(response("AWSPREVIOUS"));

        var secrets = new YoutubeSessionSecret(client, ARN);
        assertThat(secrets.get()).hasValueSatisfying(version -> {
            assertThat(version.generation()).isEqualTo(YoutubeRuntimeState.digest("version:" + RAW_VERSION));
            assertThat(version.toString()).doesNotContain("SAPISID", RAW_VERSION, "synthetic-only");
        });
        assertThat(secrets.get()).isEmpty();
        assertThat(YoutubeSessionSecret.decode(RAW_VERSION, SYNTHETIC_SESSION.replace("WEB", "WEB\n"))).isEmpty();
    }

    @Test void onlyHashedRightsAreReadAndExpiryQueuesItsAlertInTheSameWrite() {
        var client = mock(DynamoDbClient.class);
        when(client.getItem(ArgumentMatchers.<Consumer<GetItemRequest.Builder>>any())).thenAnswer(invocation -> {
            var builder = GetItemRequest.builder();
            invocation.<Consumer<GetItemRequest.Builder>>getArgument(0).accept(builder);
            var request = builder.build();
            assertThat(request.consistentRead()).isTrue();
            assertThat(request.key()).isEqualTo(Map.of("pk", string("policy"), "sk", string("active")));
            return policy(YoutubeRuntimeState.digest("owner:" + OWNER));
        }).thenReturn(policy(OWNER.toString()));
        String generation = YoutubeRuntimeState.digest("version:" + RAW_VERSION);
        String attempt = UUID.randomUUID().toString();
        when(client.transactWriteItems(ArgumentMatchers.<Consumer<TransactWriteItemsRequest.Builder>>any())).thenAnswer(invocation -> {
            var builder = TransactWriteItemsRequest.builder();
            invocation.<Consumer<TransactWriteItemsRequest.Builder>>getArgument(0).accept(builder);
            var request = builder.build();
            assertThat(request.clientRequestToken()).isEqualTo(attempt);
            assertThat(request.transactItems()).hasSize(2);
            var update = request.transactItems().getFirst().update();
            assertThat(update.key()).isEqualTo(Map.of("pk", string("session"), "sk", string(generation)));
            assertThat(update.conditionExpression()).contains("attempt = :attempt");
            assertThat(update.expressionAttributeValues()).containsEntry(":attempt", string(attempt))
                    .containsEntry(":next", string("EXPIRED"));
            assertThat(request.transactItems().getLast().put().item())
                    .isEqualTo(Map.of("pk", string("alert"), "sk", string(generation)));
            assertThat(request.toString()).doesNotContain("SAPISID", RAW_VERSION, VIDEO, OWNER.toString());
            return TransactWriteItemsResponse.builder().build();
        });

        var state = new DynamoYoutubeRuntimeState(client, TABLE);
        var right = state.rights().orElseThrow();
        assertThat(right.allows(OWNER, Instant.parse("2026-01-01T00:00:00Z"))).isTrue();
        assertThat(right.allowsVideo(VIDEO)).isTrue();
        assertThat(state.rights()).isEmpty();
        assertThat(state.finish(generation, attempt, SessionStatus.EXPIRED)).isTrue();
    }

    private static GetSecretValueResponse response(String stage) {
        return GetSecretValueResponse.builder().arn(ARN).versionId(RAW_VERSION)
                .versionStages(stage).secretString(SYNTHETIC_SESSION).build();
    }

    private static GetItemResponse policy(String owner) {
        return GetItemResponse.builder().item(Map.of(
                "pk", string("policy"), "sk", string("active"), "expiresAt", string("2026-02-01T00:00:00Z"),
                "owners", AttributeValue.fromSs(List.of(owner)),
                "videos", AttributeValue.fromSs(List.of(YoutubeRuntimeState.digest("video:" + VIDEO))),
                "normalizeText", AttributeValue.fromBool(false))).build();
    }

    private static AttributeValue string(String value) { return AttributeValue.fromS(value); }
}
