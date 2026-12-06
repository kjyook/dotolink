package com.pinpop.placeenrichment.application.service.consumer;

import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Candidate;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Source;
import com.pinpop.placeimage.application.port.out.ScopedImageFetch;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.Failure;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.FailureReason;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.RetryAfterKind;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.ScopedOutcome;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.ImageEvent.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ScopedPhotoRecoveryTest {
    private final AtomicLong clock = new AtomicLong(1);
    private final SharedEnrichmentTelemetry telemetry = mock(SharedEnrichmentTelemetry.class);

    private ScopedPhotoRecovery.Input input(String origin, String host, String id) {
        Candidate candidate = mock(Candidate.class);
        URI url = URI.create("https://" + host + "/" + id);
        when(candidate.source()).thenReturn(origin == null ? Source.NAVER : Source.TAVILY);
        when(candidate.cohortOrigin()).thenReturn(origin);
        when(candidate.url()).thenReturn(url);
        when(candidate.variants()).thenReturn(List.of(url, url.resolve(id + "-alt")));
        return new ScopedPhotoRecovery.Input(candidate, null);
    }

    private ScopedPhotoRecovery plan(int seconds, ScopedPhotoRecovery.Input... input) {
        return new ScopedPhotoRecovery(List.of(input), clock.get() + Duration.ofSeconds(seconds).toNanos(),
            clock::get, ScopedImageFetch::hostToken, telemetry);
    }

    private Failure http(int code, URI url, int wait) {
        var reason = switch (code) {
            case 401, 403 -> FailureReason.ACCESS_DENIED;
            case 429 -> FailureReason.RATE_LIMITED;
            case 503 -> FailureReason.UNAVAILABLE;
            default -> FailureReason.HTTP_4XX;
        };
        var retry = code != 429 ? RetryAfterKind.NONE : wait > 60 ? RetryAfterKind.OVER_LIMIT : RetryAfterKind.SECONDS;
        int waitSeconds = code == 429 ? Math.clamp(wait, 1, 61) : 0;
        return new Failure(reason, retry == RetryAfterKind.SECONDS ? wait : 0,
            new ScopedOutcome(code, retry, waitSeconds, ScopedImageFetch.hostToken(url), 1, false));
    }

    private void finish(ScopedPhotoRecovery plan, int code) {
        var step = plan.next();
        plan.complete(step, http(code, step.url(), 2), false);
    }

    @ParameterizedTest @ValueSource(ints = {401, 403, 429, 503})
    void exactSameHttpAcrossTwoAttemptedCandidatesSuppressesEveryRecovery(int code) {
        var plan = plan(100, input(null, "one.example", "a"), input(null, "two.example", "b"));
        finish(plan, code);
        finish(plan, code);
        assertThat(plan.next()).isNull();
        assertThat(plan.nanosToWait()).isZero();
        verify(telemetry).imageEvent(ALL_SAME_HTTP, 1);
        verify(telemetry, never()).imageEvent(RECOVERY_ATTEMPT, 1);
    }

    @Test void mixedStatusRecoversOnlyWithObservedVariantAndAfterFirstPass() {
        var plan = plan(100, input(null, "one.example", "a"), input(null, "two.example", "b"));
        finish(plan, 401);
        finish(plan, 403);
        var step = plan.next();
        assertThat(step.recovery()).isTrue();
        assertThat(step.url().getPath()).isEqualTo("/a-alt");
        plan.complete(step, http(403, step.url(), 0), false);
        step = plan.next();
        assertThat(step.url().getPath()).isEqualTo("/b-alt");
        plan.complete(step, null, false);
        assertThat(plan.next()).isNull();
        verify(telemetry, never()).imageEvent(ALL_SAME_HTTP, 1);
    }

    @Test void unresolvedAccessStopsOnlyRemainingRecoveriesAtThatOrigin() {
        var plan = plan(100, input("https://a.example:443", "cdn.example", "a"),
            input("https://a.example:443", "cdn.example", "b"),
            input("https://a.example:8443", "cdn.example", "c"));
        finish(plan, 403);
        finish(plan, 401);
        var retry = plan.next();
        assertThat(retry.url().getPath()).isEqualTo("/a-alt");
        plan.complete(retry, http(403, retry.url(), 0), false);
        var other = plan.next();
        assertThat(other.url().getPath()).isEqualTo("/c");
        assertThat(other.recovery()).isFalse();
        verify(telemetry).imageEvent(SITE_STOPPED, 1);
    }

    @Test void changedRecoveryErrorDoesNotStopTheSiteAndPolicyFailureNeverRetries() {
        var plan = plan(100, input("https://a.example:443", "cdn.example", "a"),
            input("https://a.example:443", "cdn.example", "b"),
            input("https://a.example:443", "cdn.example", "c"));
        finish(plan, 403);
        finish(plan, 401);
        var policy = plan.next();
        plan.complete(policy, new Failure(FailureReason.POLICY_BLOCKED, 0), false);
        var retry = plan.next();
        assertThat(retry.url().getPath()).isEqualTo("/a-alt");
        plan.complete(retry, http(404, retry.url(), 0), false);
        retry = plan.next();
        assertThat(retry.url().getPath()).isEqualTo("/b-alt");
        plan.complete(retry, null, false);
        assertThat(plan.next()).isNull();
        verify(telemetry, never()).imageEvent(SITE_STOPPED, 1);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void laterTerminalAccessDoesNotDiscardEarlierScheduledTavilyRecovery(boolean exhaustsAlternate) {
        String site = "https://site.example:443";
        var early = input(site, "first.example", "a");
        var terminal = input(site, "second.example", "b");
        var terminalUrl = terminal.candidate().url();
        if (!exhaustsAlternate) when(terminal.candidate().variants()).thenReturn(List.of(terminalUrl));
        var later = input(site, "third.example", "c");
        var plan = plan(100, early, terminal, later);
        finish(plan, 429);
        finish(plan, 401);
        finish(plan, 403);

        if (exhaustsAlternate) {
            var laterRecovery = plan.next();
            assertThat(laterRecovery.input()).isEqualTo(terminal);
            assertThat(laterRecovery.recovery()).isTrue();
            plan.complete(laterRecovery, http(403, laterRecovery.url(), 0), false);
        }
        assertThat(plan.next()).isNull();
        assertThat(plan.nanosToWait()).isEqualTo(Duration.ofSeconds(2).toNanos());
        verify(telemetry, never()).imageEvent(SITE_STOPPED, 1);
        clock.addAndGet(plan.nanosToWait());
        var recovery = plan.next();
        assertThat(recovery.input()).isEqualTo(early);
        assertThat(recovery.url()).isEqualTo(early.candidate().url());
        assertThat(recovery.recovery()).isTrue();
        plan.complete(recovery, null, false);
        assertThat(plan.next()).isNull();
        verify(telemetry).imageEvent(SITE_STOPPED, 1);
    }

    @Test void transportMixedWithHttpIsRecoverableAndNeverCountsAsAllSame() {
        var plan = plan(100, input(null, "one.example", "a"), input(null, "two.example", "b"));
        finish(plan, 403);
        var transport = plan.next();
        plan.complete(transport, new Failure(FailureReason.TIMEOUT, 0), false);
        var firstRecovery = plan.next();
        assertThat(firstRecovery.url().getPath()).isEqualTo("/a-alt");
        plan.complete(firstRecovery, null, false);
        assertThat(plan.next()).isNull();
        assertThat(plan.nanosToWait()).isEqualTo(Duration.ofSeconds(1).toNanos());
        clock.addAndGet(plan.nanosToWait());
        var secondRecovery = plan.next();
        assertThat(secondRecovery.url().getPath()).isEqualTo("/b-alt");
        plan.complete(secondRecovery, new Failure(FailureReason.CONNECTION, 0), false);
        assertThat(plan.next()).isNull();
        verify(telemetry, never()).imageEvent(ALL_SAME_HTTP, 1);
    }

    @Test void cooldownPermitsAnotherHostAndRetryUsesOriginalUrl() {
        var plan = plan(100, input(null, "one.example", "a"), input(null, "one.example", "b"), input(null, "two.example", "c"));
        finish(plan, 429);
        var other = plan.next();
        assertThat(other.url().getPath()).isEqualTo("/c");
        plan.complete(other, null, false);
        assertThat(plan.next()).isNull();
        assertThat(plan.nanosToWait()).isEqualTo(Duration.ofSeconds(2).toNanos());
        clock.addAndGet(plan.nanosToWait());
        var first = plan.next();
        assertThat(first.url().getPath()).isEqualTo("/b");
        plan.complete(first, null, false);
        var retry = plan.next();
        assertThat(retry.url().getPath()).isEqualTo("/a");
        assertThat(retry.recovery()).isTrue();
    }

    @ParameterizedTest @ValueSource(ints = {60, 120})
    void excessiveOrUnaffordableWaitIsNeverShortened(int seconds) {
        var plan = plan(50, input(null, "one.example", "a"), input(null, "one.example", "b"));
        var first = plan.next();
        plan.complete(first, http(429, first.url(), seconds), false);
        assertThat(plan.next()).isNull();
        assertThat(plan.nanosToWait()).isZero();
        assertThat(plan.hostWaits()).containsEntry(ScopedImageFetch.hostToken(first.url()), ScopedImageFetch.BLOCKED);
        verify(telemetry, never()).imageEvent(ALL_SAME_HTTP, 1);
    }

    @ParameterizedTest @ValueSource(ints = {0, 1})
    void redirectDeferralConsumesSlotOnlyAfterAGet(int requests) {
        var plan = plan(100, input(null, "one.example", "a"), input(null, "two.example", "b"));
        var first = plan.next();
        plan.complete(first, http(429, first.url(), 2), false);
        var redirect = plan.next();
        plan.complete(redirect, new Failure(FailureReason.HOST_DEFERRED, 0,
            new ScopedOutcome(null, RetryAfterKind.NONE, 0, ScopedImageFetch.hostToken(first.url()), requests, true)), false);
        assertThat(plan.next()).isNull();
        clock.addAndGet(plan.nanosToWait());
        var ready = plan.next();
        if (requests == 1) {
            assertThat(ready.input()).isEqualTo(first.input());
            plan.complete(ready, null, false);
            ready = plan.next();
        }
        assertThat(ready.input()).isEqualTo(redirect.input());
        assertThat(ready.recovery()).isEqualTo(requests > 0);
        verify(telemetry).imageEvent(HOST_DEFERRED, 1);
    }
}
