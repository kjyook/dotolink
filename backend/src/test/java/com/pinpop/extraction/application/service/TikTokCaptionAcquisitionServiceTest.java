package com.pinpop.extraction.application.service;

import static com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase.Status.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase.Command;
import com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase.Fallback;
import com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase.Status;
import com.pinpop.extraction.application.port.in.TikTokPostUrl;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TikTokCaptionAcquisitionServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-14T00:00:00Z");
    private static final TikTokPostUrl.Post POST = TikTokPostUrl.parseCanonical(
            "https://www.tiktok.com/@fixture/video/1234").orElseThrow();
    private static final Command COMMAND = new Command(POST, Duration.ofSeconds(5), () -> false);

    @Test void successRestrictionsRateLimitingAndUnknownTerminationIssueNoActorCall() {
        for (var status : new Status[]{ACQUIRED, RESTRICTED, ACCESS_UNCONFIRMED, RATE_LIMITED,
                TERMINATION_UNKNOWN, CANCELLED, DEADLINE, WRONG_TARGET, BUSY}) {
            var calls = new AtomicInteger();
            assertThat(workflow(direct(status), calls).acquire(COMMAND, fallback(95, true)).status()).isEqualTo(status);
            assertThat(calls).hasValue(0);
        }
    }

    @Test void confirmedIncompleteOrTransientFailureCanUseOnlyOneActorWithFreshAuthority() {
        for (var status : new Status[]{INCOMPLETE, TEMPORARY_FAILURE}) {
            var calls = new AtomicInteger();
            var workflow = workflow(direct(status), calls);
            assertThat(workflow.acquire(COMMAND, fallback(94, true)).status()).isEqualTo(status);
            assertThat(workflow.acquire(COMMAND, fallback(120, false)).status()).isEqualTo(status);
            assertThat(workflow.acquire(COMMAND).status()).isEqualTo(status);
            assertThat(calls).hasValue(0);
            assertThat(workflow.acquire(COMMAND, fallback(95, true)).status()).isEqualTo(ACQUIRED);
            assertThat(calls).hasValue(1);
        }
    }

    private static TikTokCaptionAcquisitionService workflow(TikTokAcquisitionData.Result direct, AtomicInteger calls) {
        return new TikTokCaptionAcquisitionService((command, normalize) -> direct, (post, expectedType, authority, normalize) -> {
            calls.incrementAndGet();
            return direct(ACQUIRED);
        }, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static TikTokAcquisitionData.Result direct(Status status) {
        var target = new TikTokAcquisitionData.Target(POST.normalizedUrl(), TikTokAcquisitionData.Route.VIDEO, POST.postId());
        var observation = status == ACQUIRED
                ? new TikTokAcquisitionData.Observation(target, TikTokAcquisitionData.ContentType.VIDEO,
                        TikTokAcquisitionData.Channel.DIRECT, "", null, NOW) : null;
        return new TikTokAcquisitionData.Result(TikTokAcquisitionData.Status.valueOf(status.name()), observation, target, status != TERMINATION_UNKNOWN);
    }

    private static Fallback fallback(long seconds, boolean authorized) {
        return new Fallback(UUID.randomUUID().toString(), "fixture", new BigDecimal("0.05"),
                NOW.plusSeconds(1), NOW.plusSeconds(seconds), () -> authorized);
    }
}
