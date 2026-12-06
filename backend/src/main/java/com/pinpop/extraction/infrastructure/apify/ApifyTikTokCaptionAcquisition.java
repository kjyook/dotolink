package com.pinpop.extraction.infrastructure.apify;

import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.ContentType;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Fallback;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Result;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Status;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Target;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Normalizer;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.RemoteRunCapacity;
import com.pinpop.extraction.application.port.out.TikTokActorAcquisition;
import com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Uses the shared durable permit, single-run lifecycle and bounded Apify cleanup. */
public final class ApifyTikTokCaptionAcquisition implements TikTokActorAcquisition {
    private static final BigDecimal MAX_CHARGE = new BigDecimal("0.05");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64)
                            .maxDocumentLength(ApifyProtocol.RUN_RESPONSE_CAP_BYTES).build()).build())
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private final ApifyHttp http;
    private final Clock clock;
    private final RemoteRunCapacity capacity;
    private final ProviderUsageObserver usage;

    public ApifyTikTokCaptionAcquisition(URI origin, ApifyHttpTransport transport, Clock clock, LongSupplier nanos,
            RemoteRunCapacity capacity, ProviderUsageObserver usage) {
        this.usage = ProviderUsageObserver.safe(usage);
        this.http = new ApifyHttp(origin, transport, nanos, this.usage);
        this.clock = Objects.requireNonNull(clock);
        this.capacity = Objects.requireNonNull(capacity);
    }

    @Override public Result acquire(Target post, ContentType expectedType, Fallback authority, Normalizer normalize) {
        if (post.postId() == null || !post.equals(normalize.parse(post.normalizedUrl()))
                || authority.maxTotalChargeUsd().signum() <= 0 || authority.maxTotalChargeUsd().compareTo(MAX_CHARGE) > 0
                || authority.credential().isBlank() || !validTicket(authority.capacityTicket()))
            return failure(Status.WRONG_TARGET, post);
        var now = clock.instant();
        Duration available = Duration.between(now, authority.cleanupBy());
        if (now.isAfter(authority.latestStart()) || available.compareTo(Duration.ofSeconds(95)) < 0
                || !authority.stillAuthorized().getAsBoolean() || Thread.currentThread().isInterrupted())
            return failure(Status.DEADLINE, post);
        var configuration = new ApifyConfiguration(authority.credential(), TikTokActorProtocol.BUILD, authority.maxTotalChargeUsd());
        var telemetry = new RequestTelemetry(http.nowNanos(), http::nowNanos);
        var stage = new AcquisitionStage(http, JSON, post, configuration, telemetry, capacity,
                authority.capacityTicket(), clock, ApifyProtocol.ACQUISITION_DEADLINE,
                () -> !clock.instant().isAfter(authority.latestStart()) && authority.stillAuthorized().getAsBoolean(), normalize);
        AcquisitionStage.Result result = null;
        CleanupStatus cleanup = CleanupStatus.NOT_APPLICABLE;
        boolean interrupted = false;
        try {
            result = stage.execute();
        } catch (InterruptedException stopped) {
            interrupted = true;
        } catch (IOException | ResponseTooLargeException | ApifyProtocolException unavailable) {
            // Without an attributed run, provider submission may still have occurred.
        } finally {
            try {
                if (stage.currentRun() != null) {
                    interrupted |= Thread.interrupted();
                    var left = Duration.between(clock.instant(), authority.cleanupBy());
                    Duration budget = left.compareTo(ApifyProtocol.CLEANUP_DEADLINE) < 0 ? left : ApifyProtocol.CLEANUP_DEADLINE;
                    if (budget.isPositive()) {
                        var completed = new CleanupStage(http, JSON, configuration, telemetry, true)
                                .execute(stage.currentRun(), budget);
                        cleanup = completed.outcome().status();
                        interrupted |= completed.interrupted();
                    } else cleanup = CleanupStatus.FAILED;
                }
            } finally {
                stage.finishCapacity(cleanup == CleanupStatus.SUCCEEDED && stage.tiktokCostConfirmed());
                telemetry.settleUsage(usage, stage.tiktokCostConfirmed());
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
        if (stage.runMayExist() && (cleanup != CleanupStatus.SUCCEEDED || !stage.tiktokCostConfirmed()))
            return failure(Status.TERMINATION_UNKNOWN, post);
        if (interrupted || !authority.stillAuthorized().getAsBoolean()) return failure(Status.CANCELLED, post);
        if (result != null && result.tiktokObservation() != null && cleanup == CleanupStatus.SUCCEEDED) {
            if (expectedType != null && result.tiktokObservation().contentType() != expectedType)
                return failure(Status.WRONG_TARGET, post);
            return new Result(Status.ACQUIRED, result.tiktokObservation(), post, true);
        }
        return failure(result != null && result.outcome().status() == AcquisitionStatus.RATE_LIMITED
                ? Status.RATE_LIMITED : Status.INCOMPLETE, post);
    }

    private static boolean validTicket(String candidate) {
        try { return UUID.fromString(candidate).toString().equals(candidate); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    private static Result failure(Status status, Target post) {
        return new Result(status, null, post, status != Status.TERMINATION_UNKNOWN);
    }
}
