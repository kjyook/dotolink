package com.pinpop.extractionjob.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData;
import com.pinpop.extraction.application.service.TikTokCaptionAcquisitionService;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.Lease;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TikTokJobAcquisitionTest {
    private static final Instant NOW = Instant.parse("2026-11-15T11:50:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String URL = "https://www.tiktok.com/@fixture/photo/7694871619164032276";
    private static final String PREVIEW = "https://p16-common-sign.tiktokcdn.com/fixture";
    private static final List<URI> SLIDES = List.of(
            URI.create("https://p16-common-sign.tiktokcdn.com/slide-1?sig=1"),
            URI.create("https://p16-common-sign.tiktokcdn.com/slide-2?sig=2"));
    private final Lease lease = new Lease(UUID.randomUUID(), UUID.randomUUID(), URL, 1, UUID.randomUUID(),
            NOW.plusSeconds(900), NOW.plusSeconds(86_400), ExtractionResultProfile.NAVER_V1, NOW, NOW,
            UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE, NOW.plusSeconds(150), true);
    private final SharedRunCapacity capacity = mock(SharedRunCapacity.class);
    private final AtomicInteger actorCalls = new AtomicInteger();

    @Test void verifiedDirectKeepsCaptionAndDoesNotArmOrDiscloseUnapprovedPreview() throws Exception {
        enableReservation();
        var result = acquisition(TikTokAcquisitionData.Status.ACQUIRED, TikTokAcquisitionData.Status.ACQUIRED, false)
                .acquire(lease, NOW.plusSeconds(120), () -> true, TikTokJobAcquisitionTest::timeRemaining);
        assertThat(result.observation().channel()).isEqualTo(TikTokCaptionAcquisitionUseCase.Channel.DIRECT);
        assertThat(result.observation().caption()).isEqualTo("공개 테스트 캡션");
        assertThat(result.observation().previewUrl()).isNull();
        assertThat(result.observation().carouselSlides()).containsExactlyElementsOf(SLIDES);
        assertThat(actorCalls).hasValue(0);
        verify(capacity, never()).armWorkerOutcome(any(), any(), anyLong(), any());
        verify(capacity, never()).tryReserveWorker(any(), any(), any());
        verify(capacity, never()).cancelBeforeStart(any());
    }

    @Test void eligibleFallbackArmsOnceAndReturnsOnlyOneCleanedActorObservation() throws Exception {
        enableReservation();
        when(capacity.armWorkerOutcome(any(), eq(lease.jobId()), eq(1L), eq(lease.leaseToken())))
                .thenReturn(SharedRunCapacity.WorkerArmOutcome.ARMED);
        var result = acquisition(TikTokAcquisitionData.Status.INCOMPLETE, TikTokAcquisitionData.Status.ACQUIRED, true)
                .acquire(lease, NOW.plusSeconds(120), () -> true, TikTokJobAcquisitionTest::timeRemaining);
        assertThat(result.observation().channel()).isEqualTo(TikTokCaptionAcquisitionUseCase.Channel.APIFY);
        assertThat(result.observation().previewUrl()).isEqualTo(PREVIEW);
        assertThat(result.observation().carouselSlides()).isEmpty();
        assertThat(actorCalls).hasValue(1);
        verify(capacity).armWorkerOutcome(any(), eq(lease.jobId()), eq(1L), eq(lease.leaseToken()));
    }

    @Test void unknownArmAndUnknownActorCleanupExposeNoCaption() throws Exception {
        enableReservation();
        when(capacity.armWorkerOutcome(any(), eq(lease.jobId()), eq(1L), eq(lease.leaseToken())))
                .thenReturn(SharedRunCapacity.WorkerArmOutcome.RESPONSE_UNKNOWN, SharedRunCapacity.WorkerArmOutcome.ARMED);
        var acquire = acquisition(TikTokAcquisitionData.Status.TEMPORARY_FAILURE,
                TikTokAcquisitionData.Status.TERMINATION_UNKNOWN, true);
        assertThat(acquire.acquire(lease, NOW.plusSeconds(120), () -> true, TikTokJobAcquisitionTest::timeRemaining).status())
                .isEqualTo(TikTokCaptionAcquisitionUseCase.Status.TERMINATION_UNKNOWN);
        assertThat(actorCalls).hasValue(0);
        var uncertain = acquire.acquire(lease, NOW.plusSeconds(120), () -> true, TikTokJobAcquisitionTest::timeRemaining);
        assertThat(uncertain.status()).isEqualTo(TikTokCaptionAcquisitionUseCase.Status.TERMINATION_UNKNOWN);
        assertThat(uncertain.observation()).isNull();
        assertThat(actorCalls).hasValue(1);
    }

    @ParameterizedTest
    @EnumSource(names = {"RESTRICTED", "RATE_LIMITED", "ACCESS_UNCONFIRMED", "DEADLINE", "TERMINATION_UNKNOWN"})
    void restrictionsAndUnknownDirectNeverArmOrCallActor(TikTokAcquisitionData.Status direct) throws Exception {
        enableReservation();
        var result = acquisition(direct, TikTokAcquisitionData.Status.ACQUIRED, true)
                .acquire(lease, NOW.plusSeconds(120), () -> true, TikTokJobAcquisitionTest::timeRemaining);
        assertThat(result.status().name()).isEqualTo(direct.name());
        assertThat(actorCalls).hasValue(0);
        verify(capacity, never()).armWorkerOutcome(any(), any(), anyLong(), any());
    }

    @Test void notEnoughTimeOrLegacyCapacityNeverRequestsATicket() throws Exception {
        when(capacity.mode()).thenReturn(SharedRunCapacity.Mode.SHARED, SharedRunCapacity.Mode.LEGACY);
        var acquire = acquisition(TikTokAcquisitionData.Status.INCOMPLETE, TikTokAcquisitionData.Status.ACQUIRED, true);
        acquire.acquire(lease, NOW.plusSeconds(94), () -> true, TikTokJobAcquisitionTest::timeRemaining);
        acquire.acquire(lease, NOW.plusSeconds(120), () -> true, TikTokJobAcquisitionTest::timeRemaining);
        verify(capacity, never()).tryReserveWorker(any(), any(), any());
        assertThat(actorCalls).hasValue(0);
        assertThatThrownBy(() -> new TikTokJobAcquisition.ProductFallback("fixture", new BigDecimal("0.50")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void rejectsFallbackWhenTheApifyStageCannotBeAcquired() throws Exception {
        enableReservation();
        var result = acquisition(TikTokAcquisitionData.Status.INCOMPLETE, TikTokAcquisitionData.Status.ACQUIRED, true)
                .acquire(lease, NOW.plusSeconds(120), () -> true, remaining -> false);
        assertThat(result.status()).isEqualTo(TikTokCaptionAcquisitionUseCase.Status.INCOMPLETE);
        assertThat(actorCalls).hasValue(0);
        verify(capacity, never()).tryReserveWorker(any(), any(), any());
        verify(capacity, never()).armWorkerOutcome(any(), any(), anyLong(), any());
    }

    private static boolean timeRemaining(Duration remaining) {
        return !remaining.isNegative() && !remaining.isZero();
    }

    private void enableReservation() throws InterruptedException {
        when(capacity.mode()).thenReturn(SharedRunCapacity.Mode.SHARED);
        when(capacity.tryReserveWorker(any(), eq(lease.jobId()), eq(NOW.plusSeconds(25)))).thenReturn(true);
    }

    private TikTokJobAcquisition acquisition(TikTokAcquisitionData.Status direct,
            TikTokAcquisitionData.Status actor, boolean preview) {
        var service = new TikTokCaptionAcquisitionService((command, normalize) -> {
            assertThat(command.directBudget()).isEqualTo(Duration.ofSeconds(5));
            return outcome(direct, command.submitted(), TikTokAcquisitionData.Channel.DIRECT);
        }, (target, expected, authority, normalize) -> {
            assertThat(UUID.fromString(authority.capacityTicket())).isNotNull();
            try {
                verify(capacity, atLeastOnce()).tryReserveWorker(UUID.fromString(authority.capacityTicket()),
                        lease.jobId(), NOW.plusSeconds(25));
            } catch (InterruptedException interrupted) {
                throw new AssertionError(interrupted);
            }
            assertThat(authority.latestStart()).isEqualTo(NOW.plusSeconds(25));
            assertThat(authority.cleanupBy()).isEqualTo(NOW.plusSeconds(120));
            assertThat(authority.stillAuthorized().getAsBoolean()).isTrue();
            actorCalls.incrementAndGet();
            return outcome(actor, target, TikTokAcquisitionData.Channel.APIFY);
        }, CLOCK);
        return new TikTokJobAcquisition(service, capacity, CLOCK, preview,
                new TikTokJobAcquisition.ProductFallback("fixture", new BigDecimal("0.05")));
    }

    private static TikTokAcquisitionData.Result outcome(TikTokAcquisitionData.Status status,
            TikTokAcquisitionData.Target target, TikTokAcquisitionData.Channel channel) {
        var caption = status != TikTokAcquisitionData.Status.ACQUIRED ? null :
                new TikTokAcquisitionData.Observation(target, TikTokAcquisitionData.ContentType.PHOTO,
                        channel, "공개 테스트 캡션", PREVIEW, NOW,
                        channel == TikTokAcquisitionData.Channel.DIRECT ? SLIDES : List.of());
        return new TikTokAcquisitionData.Result(status, caption, target,
                status != TikTokAcquisitionData.Status.TERMINATION_UNKNOWN);
    }
}
