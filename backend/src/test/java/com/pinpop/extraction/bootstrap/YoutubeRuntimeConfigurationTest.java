package com.pinpop.extraction.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.extraction.infrastructure.youtube.YoutubeRuntimeState;
import com.pinpop.extractionjob.application.port.in.YoutubeAdmissionPolicy;
import com.pinpop.extractionjob.application.port.in.YoutubeWorkerSession;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ContainerCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.sns.SnsClient;

class YoutubeRuntimeConfigurationTest {
    @Test void defaultOffCreatesNoClientsAndTheApiCannotAcquireACredentialClient() {
        try (var off = context("worker", Map.of())) {
            assertThat(off.getBeansOfType(YoutubeRuntimeState.class)).isEmpty();
            assertThat(off.getBeansOfType(YoutubeWorkerSession.class)).isEmpty();
        }

        try (var api = context("api", Map.of(
                "PINPOP_YOUTUBE_API_ENABLED", "true",
                "PINPOP_YOUTUBE_WORKER_ENABLED", "true",
                "PINPOP_YOUTUBE_RUNTIME_TABLE", "pinpop-prod-youtube-runtime",
                "PINPOP_YOUTUBE_RUNTIME_REGION", "ap-northeast-2"))) {
            assertThat(api.getBeansOfType(YoutubeAdmissionPolicy.class)).hasSize(1);
            assertThat(api.getBeansOfType(YoutubeWorkerSession.class)).isEmpty();
            assertThat(api.getBeansOfType(SecretsManagerClient.class)).isEmpty();
            assertThat(api.getBeansOfType(SnsClient.class)).isEmpty();
            assertThat(credentials(api)).isInstanceOf(ContainerCredentialsProvider.class);
        }
    }

    @Test void configuredWorkerHasNoAdmissionPolicy() {
        try (var worker = context("worker", Map.of(
                "PINPOP_YOUTUBE_API_ENABLED", "true",
                "PINPOP_YOUTUBE_WORKER_ENABLED", "true",
                "PINPOP_YOUTUBE_RUNTIME_TABLE", "pinpop-prod-youtube-runtime",
                "PINPOP_YOUTUBE_RUNTIME_REGION", "ap-northeast-2",
                "PINPOP_YOUTUBE_RUNTIME_ACCOUNT", "123456789012",
                "PINPOP_YOUTUBE_SESSION_SECRET_ARN", "arn:aws:secretsmanager:ap-northeast-2:123456789012:secret:pinpop-prod/youtube-session-abcdef",
                "PINPOP_YOUTUBE_ALERT_TOPIC_ARN", "arn:aws:sns:ap-northeast-2:123456789012:pinpop-prod-alerts"))) {
            assertThat(worker.getBeansOfType(YoutubeAdmissionPolicy.class)).isEmpty();
            assertThat(worker.getBeansOfType(YoutubeWorkerSession.class)).hasSize(1);
            assertThat(worker.getBean(YoutubeSessionAlerts.class).isRunning()).isTrue();
            assertThat(credentials(worker)).isInstanceOf(ContainerCredentialsProvider.class);
        }
    }

    @Test void devRolesUseOnlyTheirOwnFileProviderAndAllowedClients() {
        var bindings = devBindings();
        try (var api = context("api", bindings); var worker = context("worker", bindings)) {
            var apiCredentials = assertDevProvider(api, "api");
            var workerCredentials = assertDevProvider(worker, "worker");
            assertThat(workerCredentials).isNotSameAs(apiCredentials);
            assertThat(api.getBeansOfType(YoutubeAdmissionPolicy.class)).hasSize(1);
            assertThat(api.getBeansOfType(YoutubeWorkerSession.class)).isEmpty();
            assertThat(api.getBeansOfType(SecretsManagerClient.class)).isEmpty();
            assertThat(api.getBeansOfType(SnsClient.class)).isEmpty();
            assertThat(worker.getBeansOfType(YoutubeAdmissionPolicy.class)).isEmpty();
            assertThat(worker.getBeansOfType(YoutubeWorkerSession.class)).hasSize(1);
            assertThat(worker.getBean(SecretsManagerClient.class).serviceClientConfiguration().credentialsProvider())
                    .isSameAs(workerCredentials);
            assertThat(worker.getBean(SnsClient.class).serviceClientConfiguration().credentialsProvider())
                    .isSameAs(workerCredentials);
        }
    }

    @Test void devStateReadsOnlyTheBoundTableInSeoul() {
        try (var api = context("api", devBindings())) {
            var binding = api.getBean(YoutubeRuntimeConfiguration.RuntimeBinding.class);
            var fakeClient = new DynamoDbClient() {
                @Override public String serviceName() { return SERVICE_NAME; }
                @Override public void close() { }
                @Override public GetItemResponse getItem(GetItemRequest request) {
                    assertThat(request.tableName()).isEqualTo("pinpop-dev-youtube-runtime");
                    assertThat(request.key().get("pk").s()).isEqualTo("policy");
                    assertThat(request.key().get("sk").s()).isEqualTo("active");
                    return GetItemResponse.builder().build();
                }
            };
            var state = api.getBean(YoutubeRuntimeConfiguration.Admission.class).youtubeRuntimeState(fakeClient, binding);
            assertThat(state.rights()).isEmpty();
        }
    }

    @ParameterizedTest
    @MethodSource("unboundTargets")
    void disabledOrMismatchedTargetsCreateNoAwsProvider(Map<String, Object> bindings) {
        for (String role : new String[] { "api", "worker" }) {
            try (var application = context(role, bindings)) {
                assertThat(application.containsBean("youtubeTaskCredentials")).isFalse();
                assertThat(application.getBeansOfType(DynamoDbClient.class)).isEmpty();
                assertThat(application.getBeansOfType(YoutubeWorkerSession.class)).isEmpty();
                assertThat(application.getBeansOfType(YoutubeAdmissionPolicy.class)).isEmpty();
            }
        }
    }

    private static Stream<Map<String, Object>> unboundTargets() {
        var disabled = devBindings();
        disabled.remove("PINPOP_YOUTUBE_API_ENABLED");
        disabled.remove("PINPOP_YOUTUBE_WORKER_ENABLED");
        var missingEnvironment = devBindings();
        missingEnvironment.remove("PINPOP_YOUTUBE_RUNTIME_ENV");
        var wrongTable = devBindings();
        wrongTable.put("PINPOP_YOUTUBE_RUNTIME_TABLE", "pinpop-prod-youtube-runtime");
        var otherEnvironment = devBindings();
        otherEnvironment.put("PINPOP_YOUTUBE_RUNTIME_ENV", "staging");
        otherEnvironment.put("PINPOP_YOUTUBE_RUNTIME_TABLE", "pinpop-prod-youtube-runtime");
        return Stream.of(disabled, missingEnvironment, wrongTable, otherEnvironment);
    }

    @ParameterizedTest
    @MethodSource("wrongWorkerResources")
    void devWorkerRejectsAnInvalidRuntimeResource(String field, String value, String reason) {
        var bindings = devBindings();
        bindings.put(field, value);
        assertThatThrownBy(() -> context("worker", bindings)).isInstanceOf(BeanCreationException.class)
                .hasRootCauseMessage(reason);
    }

    private static Stream<Arguments> wrongWorkerResources() {
        return Stream.of(
                Arguments.of("PINPOP_YOUTUBE_RUNTIME_REGION", "us-east-1", "Invalid YouTube runtime region"),
                Arguments.of("PINPOP_YOUTUBE_RUNTIME_ACCOUNT", "unexpected", "Invalid YouTube runtime account"),
                Arguments.of("PINPOP_YOUTUBE_SESSION_SECRET_ARN", "arn:aws:secretsmanager:ap-northeast-2:123456789012:secret:pinpop-prod/youtube-session-abcdef", "Invalid YouTube Secret reference"),
                Arguments.of("PINPOP_YOUTUBE_SESSION_SECRET_ARN", "arn:aws:secretsmanager:ap-northeast-2:123456789013:secret:pinpop-dev/youtube-session-abcdef", "Invalid YouTube Secret reference"),
                Arguments.of("PINPOP_YOUTUBE_SESSION_SECRET_ARN", "arn:aws:secretsmanager:ap-northeast-2:123456789012:secret:pinpop-dev/youtube-session", "Invalid YouTube Secret reference"),
                Arguments.of("PINPOP_YOUTUBE_ALERT_TOPIC_ARN", "arn:aws:sns:ap-northeast-2:123456789012:pinpop-prod-alerts", "Invalid YouTube alert topic"),
                Arguments.of("PINPOP_YOUTUBE_ALERT_TOPIC_ARN", "arn:aws:sns:ap-northeast-2:123456789013:pinpop-dev-youtube-alerts", "Invalid YouTube alert topic"));
    }

    private static Map<String, Object> devBindings() {
        return new HashMap<>(Map.of(
                "PINPOP_YOUTUBE_API_ENABLED", "true",
                "PINPOP_YOUTUBE_WORKER_ENABLED", "true",
                "PINPOP_YOUTUBE_RUNTIME_ENV", "dev",
                "PINPOP_YOUTUBE_RUNTIME_TABLE", "pinpop-dev-youtube-runtime",
                "PINPOP_YOUTUBE_RUNTIME_REGION", "ap-northeast-2",
                "PINPOP_YOUTUBE_RUNTIME_ACCOUNT", "123456789012",
                "PINPOP_YOUTUBE_SESSION_SECRET_ARN", "arn:aws:secretsmanager:ap-northeast-2:123456789012:secret:pinpop-dev/youtube-session-abcdef",
                "PINPOP_YOUTUBE_ALERT_TOPIC_ARN", "arn:aws:sns:ap-northeast-2:123456789012:pinpop-dev-youtube-alerts"));
    }

    private static AwsCredentialsProvider assertDevProvider(AnnotationConfigApplicationContext context, String role) {
        var provider = credentials(context);
        assertThat(provider).isInstanceOf(YoutubeDevWorkloadCredentials.class);
        assertThat(ReflectionTestUtils.getField(provider, "role")).isEqualTo(role);
        assertThat(ReflectionTestUtils.getField(provider, "account")).isEqualTo("123456789012");
        assertThat(ReflectionTestUtils.getField(provider, "path")).isEqualTo(java.nio.file.Path.of("/run/pinpop/youtube/credentials.json"));
        var client = context.getBean(DynamoDbClient.class).serviceClientConfiguration();
        assertThat(client.region()).isEqualTo(Region.AP_NORTHEAST_2);
        assertThat(client.credentialsProvider()).isSameAs(provider);
        return provider;
    }

    private static AwsCredentialsProvider credentials(AnnotationConfigApplicationContext context) {
        return context.getBean("youtubeTaskCredentials", AwsCredentialsProvider.class);
    }

    private static AnnotationConfigApplicationContext context(String role, Map<String, Object> bindings) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles(role);
        context.getEnvironment().getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        context.getEnvironment().getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("synthetic", bindings));
        context.register(YoutubeRuntimeConfiguration.Admission.class, YoutubeRuntimeConfiguration.Worker.class);
        try {
            context.refresh();
            return context;
        } catch (RuntimeException invalidContext) {
            context.close();
            throw invalidContext;
        }
    }
}
