package com.pinpop.extraction.bootstrap;

import com.pinpop.extraction.application.port.out.YoutubeAskExchange;
import com.pinpop.extraction.application.service.YoutubeAskAcquisitionService;
import com.pinpop.extraction.infrastructure.youtube.DynamoYoutubeRuntimeState;
import com.pinpop.extraction.infrastructure.youtube.YoutubeAskHttpExchange;
import com.pinpop.extraction.infrastructure.youtube.YoutubeAskPlaceReader;
import com.pinpop.extraction.infrastructure.youtube.YoutubeRuntimeState;
import com.pinpop.extraction.infrastructure.youtube.YoutubeSessionSecret;
import com.pinpop.extractionjob.application.port.in.YoutubeAdmissionPolicy;
import com.pinpop.extractionjob.application.port.in.YoutubeWorkerSession;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ContainerCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.retry.RetryPolicy;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.sns.SnsClient;

final class YoutubeRuntimeConfiguration {
    private static final Path DEV_CREDENTIALS = Path.of("/run/pinpop/youtube/credentials.json");
    private static final ClientOverrideConfiguration BOUNDED = ClientOverrideConfiguration.builder()
            .retryPolicy(RetryPolicy.none()).apiCallTimeout(Duration.ofSeconds(2))
            .apiCallAttemptTimeout(Duration.ofSeconds(2)).build();

    private YoutubeRuntimeConfiguration() { }

    private enum Deployment {
        PROD("pinpop-prod", "pinpop-prod-alerts"),
        DEV("pinpop-dev", "pinpop-dev-youtube-alerts");

        private final String prefix;
        private final String alertTopic;

        Deployment(String prefix, String alertTopic) {
            this.prefix = prefix;
            this.alertTopic = alertTopic;
        }

        private String table() { return prefix + "-youtube-runtime"; }

        private static Deployment from(Environment environment) {
            String target = environment.getProperty("PINPOP_YOUTUBE_RUNTIME_ENV");
            String table = environment.getProperty("PINPOP_YOUTUBE_RUNTIME_TABLE");
            if (target == null && PROD.table().equals(table)) return PROD;
            if ("dev".equals(target) && DEV.table().equals(table)) return DEV;
            return null;
        }
    }

    static final class SupportedBinding implements Condition {
        @Override public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return Deployment.from(context.getEnvironment()) != null;
        }
    }

    record RuntimeBinding(Deployment deployment, Region region, String account) { }

    static abstract class SharedState {
        private final String role;

        SharedState(String role) { this.role = role; }

        @Bean RuntimeBinding youtubeRuntimeBinding(Environment environment) {
            var deployment = Deployment.from(environment);
            if (deployment == null) throw new IllegalArgumentException("Invalid YouTube runtime binding");
            String account = deployment == Deployment.DEV || "worker".equals(role) ? account(environment) : null;
            return new RuntimeBinding(deployment, region(environment), account);
        }

        @Bean AwsCredentialsProvider youtubeTaskCredentials(RuntimeBinding binding) {
            return switch (binding.deployment()) {
                case PROD -> ContainerCredentialsProvider.builder().build();
                case DEV -> new YoutubeDevWorkloadCredentials(DEV_CREDENTIALS, role, binding.account(), Clock.systemUTC());
            };
        }

        @Bean(destroyMethod = "close")
        DynamoDbClient youtubeStateClient(RuntimeBinding binding,
                @Qualifier("youtubeTaskCredentials") AwsCredentialsProvider credentials) {
            return DynamoDbClient.builder().region(binding.region()).credentialsProvider(credentials)
                    .overrideConfiguration(BOUNDED).build();
        }

        @Bean YoutubeRuntimeState youtubeRuntimeState(DynamoDbClient youtubeStateClient, RuntimeBinding binding) {
            return new DynamoYoutubeRuntimeState(youtubeStateClient, binding.deployment().table());
        }
    }

    private static Region region(Environment env) {
        String region = env.getRequiredProperty("PINPOP_YOUTUBE_RUNTIME_REGION");
        if (!Region.AP_NORTHEAST_2.id().equals(region)) throw new IllegalArgumentException("Invalid YouTube runtime region");
        return Region.AP_NORTHEAST_2;
    }

    private static String account(Environment env) {
        String account = env.getRequiredProperty("PINPOP_YOUTUBE_RUNTIME_ACCOUNT");
        if (!account.matches("[0-9]{12}")) throw new IllegalArgumentException("Invalid YouTube runtime account");
        return account;
    }

    @ApiRuntime
    @ConditionalOnProperty(name = "PINPOP_YOUTUBE_API_ENABLED", havingValue = "true")
    @Conditional(SupportedBinding.class)
    static class Admission extends SharedState {
        Admission() { super("api"); }

        @Bean YoutubeAdmissionPolicy youtubeAdmissionPolicy(YoutubeRuntimeState state) {
            return new YoutubeAdmissionPolicy() {
                @Override public boolean ready() { return permits(null, Instant.now()); }
                @Override public boolean permits(UUID ownerId, Instant acceptedAt) {
                    try {
                        Instant now = Instant.now();
                        return state.rights().filter(r -> ownerId == null ? r.active(now) : r.allows(ownerId, now)).isPresent();
                    } catch (RuntimeException unavailable) {
                        return false;
                    }
                }
            };
        }
    }

    @WorkerRuntime
    @ConditionalOnProperty(name = "PINPOP_YOUTUBE_WORKER_ENABLED", havingValue = "true")
    @Conditional(SupportedBinding.class)
    static class Worker extends SharedState {
        Worker() { super("worker"); }

        @Bean(destroyMethod = "close")
        SecretsManagerClient youtubeSecretsClient(RuntimeBinding binding,
                @Qualifier("youtubeTaskCredentials") AwsCredentialsProvider credentials) {
            return SecretsManagerClient.builder().region(binding.region()).credentialsProvider(credentials)
                    .overrideConfiguration(BOUNDED).build();
        }

        @Bean(destroyMethod = "close")
        HttpClient youtubeHttpClient() {
            return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build();
        }

        @Bean(destroyMethod = "close")
        SnsClient youtubeAlertsClient(RuntimeBinding binding,
                @Qualifier("youtubeTaskCredentials") AwsCredentialsProvider credentials) {
            return SnsClient.builder().region(binding.region()).credentialsProvider(credentials)
                    .overrideConfiguration(BOUNDED).build();
        }

        @Bean YoutubeSessionAlerts youtubeSessionAlerts(YoutubeRuntimeState state, SnsClient youtubeAlertsClient,
                Environment env, RuntimeBinding binding) {
            String topic = env.getRequiredProperty("PINPOP_YOUTUBE_ALERT_TOPIC_ARN");
            String expected = "arn:aws:sns:" + binding.region().id() + ":" + binding.account() + ":" + binding.deployment().alertTopic;
            if (!expected.equals(topic)) throw new IllegalArgumentException("Invalid YouTube alert topic");
            return new YoutubeSessionAlerts(state, () -> youtubeAlertsClient.publish(request -> request.topicArn(topic)
                    .message("pinpop_youtube_session_expired")));
        }

        @Bean YoutubeWorkerSession youtubeWorkerSession(YoutubeRuntimeState state, SecretsManagerClient youtubeSecretsClient,
                HttpClient youtubeHttpClient, Environment env, RuntimeBinding binding, ObjectProvider<CheckModelInferenceReadinessUseCase> ready,
                ObjectProvider<RunStructuredPromptUseCase> inference, ObjectProvider<MeterRegistry> registries) {
            String arn = env.getRequiredProperty("PINPOP_YOUTUBE_SESSION_SECRET_ARN");
            if (!arn.matches("arn:aws:secretsmanager:" + binding.region().id() + ":" + binding.account()
                    + ":secret:" + binding.deployment().prefix + "/youtube-session-[A-Za-z0-9]{6}")) {
                throw new IllegalArgumentException("Invalid YouTube Secret reference");
            }
            Clock clock = Clock.systemUTC();
            var meters = registries.getIfUnique();
            return new YoutubeSessionRuntime(state, new YoutubeSessionSecret(youtubeSecretsClient, arn), (version, context, confirmed, normalizeAllowed) -> {
                var exchange = new YoutubeObservedAsk(new YoutubeAskHttpExchange(youtubeHttpClient, version.metadataKey(),
                        version.session(), clock), meters, confirmed);
                YoutubeAskExchange.NormalizeText normalize = (answer, budget) -> {
                    if (!context.permitted().getAsBoolean() || !normalizeAllowed.getAsBoolean()) return null;
                    var check = ready.getIfAvailable();
                    var model = inference.getIfAvailable();
                    if (check == null || model == null || !(check.check() instanceof ModelInferenceReadiness.Ready prepared)) return null;
                    return new YoutubeAskTextNormalizationBridge(model, "gemini-2.5-flash-lite", context.requestId(),
                            prepared.session(), context.admission(), context.cancelled()::getAsBoolean,
                            () -> context.permitted().getAsBoolean() && normalizeAllowed.getAsBoolean())
                            .normalize(answer, budget);
                };
                var reader = new YoutubeAskPlaceReader();
                YoutubeAskExchange.ReadPlaces observed = new YoutubeAskExchange.ReadPlaces() {
                    @Override public YoutubeAskExchange.Parsed read(String answer) {
                        long start = System.nanoTime();
                        var parsed = reader.read(answer);
                        YoutubeObservedAsk.record(meters, "answer_parse", parsed.kind(), start);
                        return parsed;
                    }
                    @Override public YoutubeAskExchange.Parsed readNormalized(String original, String json) {
                        long start = System.nanoTime();
                        var parsed = reader.readNormalized(original, json);
                        YoutubeObservedAsk.record(meters, "text_normalization", parsed.kind(), start);
                        return parsed;
                    }
                };
                return new YoutubeAskAcquisitionService(exchange, observed, normalize, System::nanoTime);
            }, clock);
        }
    }
}
