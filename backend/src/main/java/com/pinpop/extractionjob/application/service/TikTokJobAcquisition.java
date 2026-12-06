package com.pinpop.extractionjob.application.service;

import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase;
import com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase.Observation;
import com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase.Result;
import com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase.Status;
import com.pinpop.extraction.application.port.in.TikTokPostUrl;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.Lease;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.CarouselPhoto;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.CarouselPhotos;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.PhotoOmission;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.TikTokCaption;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.TikTokCarousel;
import com.pinpop.placeresolution.application.port.in.TikTokSelectionSource;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** Binds caption acquisition to an already dispatched Job. */
public final class TikTokJobAcquisition {
    private static final Duration DIRECT_LIMIT = Duration.ofSeconds(5);
    private static final BigDecimal MAX_PRODUCT_CHARGE = new BigDecimal("0.05");
    private final TikTokCaptionAcquisitionUseCase acquisition;
    private final SharedRunCapacity capacity;
    private final Clock clock;
    private final boolean previewAuthorized;
    private final ProductFallback fallback;

    public record ProductFallback(String credential, BigDecimal maxChargeUsd) {
        public ProductFallback {
            if (credential == null || credential.isBlank() || maxChargeUsd == null || maxChargeUsd.signum() <= 0
                    || maxChargeUsd.compareTo(MAX_PRODUCT_CHARGE) > 0) {
                throw new IllegalArgumentException("invalid TikTok product fallback configuration");
            }
        }

        @Override public String toString() { return "TikTokProductFallback[redacted]"; }
    }

    public TikTokJobAcquisition(TikTokCaptionAcquisitionUseCase acquisition, SharedRunCapacity capacity,
            Clock clock, boolean previewAuthorized, ProductFallback fallback) {
        this.acquisition = Objects.requireNonNull(acquisition);
        this.capacity = Objects.requireNonNull(capacity);
        this.clock = Objects.requireNonNull(clock);
        this.previewAuthorized = previewAuthorized;
        this.fallback = fallback;
    }

    TikTokCaption prepareCaption(Lease lease, Instant pipelineDeadline, BooleanSupplier current,
            Predicate<Duration> enterApifyStage, boolean allowCarousel) {
        var result = acquire(lease, pipelineDeadline, current, enterApifyStage);
        var status = TikTokCaption.Status.valueOf(result.status().name());
        var observed = result.observation();
        if (observed == null) return new TikTokCaption(status, null, null, false, result.taskTerminated());
        var source = new TikTokSelectionSource("TIKTOK", observed.post().postId(), observed.post().normalizedUrl(),
                TikTokSelectionSource.ContentType.valueOf(observed.contentType().name()), observed.previewUrl(),
                observed.observedAt().truncatedTo(ChronoUnit.SECONDS));
        var carousel = allowCarousel && !observed.carouselSlides().isEmpty()
                ? new TikTokCarousel(observed.carouselSlides().size(),
                    (budget, cancelled) -> openCarousel(observed, budget, cancelled))
                : null;
        return new TikTokCaption(status, source, observed.caption(),
                observed.channel() == TikTokCaptionAcquisitionUseCase.Channel.APIFY, result.taskTerminated(), carousel);
    }

    private CarouselPhotos openCarousel(Observation photo, Duration budget, BooleanSupplier cancelled) {
        var session = acquisition.openCarousel(photo, budget, cancelled);
        if (session == null) return null;
        return new CarouselPhotos() {
            @Override public Optional<CarouselPhoto> next() {
                return session.next().map(image -> new CarouselPhoto(image.ordinal(), image.bytes(),
                        image.omission() == null ? null : PhotoOmission.valueOf(image.omission().name()), image.attempts()));
            }

            @Override public void close() { session.close(); }
        };
    }

    Result acquire(Lease lease, Instant pipelineDeadline, BooleanSupplier current,
            Predicate<Duration> enterApifyStage) {
        var target = TikTokPostUrl.parse(lease.normalizedUrl());
        if (target.isEmpty()) return failure(Status.WRONG_TARGET);
        var command = new TikTokCaptionAcquisitionUseCase.Command(target.orElseThrow(), DIRECT_LIMIT,
                () -> !current.getAsBoolean() || !clock.instant().isBefore(pipelineDeadline));
        if (command.cancelled().getAsBoolean()) return failure(Status.CANCELLED);

        Result result;
        if (fallback != null && capacity.mode() == SharedRunCapacity.Mode.SHARED) {
            result = acquireWithFallback(lease, pipelineDeadline, current, command, enterApifyStage);
        } else {
            result = acquisition.acquire(command);
        }
        if (result.observation() != null && !previewAuthorized) {
            var source = result.observation();
            var filtered = new Observation(source.post(), source.contentType(), source.channel(),
                    source.caption(), null, source.observedAt(), source.carouselSlides());
            return new Result(result.status(), filtered, result.resolved(), result.taskTerminated());
        }
        return result;
    }

    private Result acquireWithFallback(Lease lease, Instant deadline, BooleanSupplier current,
            TikTokCaptionAcquisitionUseCase.Command command, Predicate<Duration> enterApifyStage) {
        Instant latestStart = earliest(deadline.minusSeconds(95), lease.claimedAt().plusSeconds(30));
        latestStart = earliest(latestStart, lease.processingDeadlineAt().minusSeconds(120));
        latestStart = earliest(latestStart, lease.leaseUntil().minusSeconds(120));
        if (!clock.instant().isBefore(latestStart)) return acquisition.acquire(command);
        var ticket = UUID.randomUUID();
        var startBy = latestStart;
        var authorization = new BooleanSupplier() {
            private SharedRunCapacity.WorkerArmOutcome arm;
            private boolean reserved;

            @Override public boolean getAsBoolean() {
                if (!current.getAsBoolean() || capacity.mode() != SharedRunCapacity.Mode.SHARED) return false;
                if (arm == null) {
                    var remaining = Duration.between(clock.instant(), startBy);
                    if (!enterApifyStage.test(remaining) || !current.getAsBoolean()) {
                        arm = SharedRunCapacity.WorkerArmOutcome.REJECTED;
                        return false;
                    }
                    try {
                        reserved = capacity.tryReserveWorker(ticket, lease.jobId(), startBy);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedFallback();
                    }
                    if (!reserved) {
                        arm = SharedRunCapacity.WorkerArmOutcome.REJECTED;
                        return false;
                    }
                    arm = capacity.armWorkerOutcome(ticket, lease.jobId(), lease.processingFence(), lease.leaseToken());
                }
                if (arm == SharedRunCapacity.WorkerArmOutcome.RESPONSE_UNKNOWN)
                    throw new UnknownArm();
                return arm == SharedRunCapacity.WorkerArmOutcome.ARMED;
            }
        };
        try {
            return acquisition.acquire(command, new TikTokCaptionAcquisitionUseCase.Fallback(
                    ticket.toString(), fallback.credential(), fallback.maxChargeUsd(), latestStart, deadline, authorization));
        } catch (UnknownArm unknown) {
            return new Result(Status.TERMINATION_UNKNOWN, null, null, false);
        } catch (InterruptedFallback interrupted) {
            return failure(Status.CANCELLED);
        } finally {
            if (authorization.reserved) capacity.cancelBeforeStart(ticket);
        }
    }

    private static final class UnknownArm extends RuntimeException { }
    private static final class InterruptedFallback extends RuntimeException { }

    private static Instant earliest(Instant one, Instant other) {
        return one.isBefore(other) ? one : other;
    }

    private static Result failure(Status status) {
        return new Result(status, null, null, true);
    }
}
