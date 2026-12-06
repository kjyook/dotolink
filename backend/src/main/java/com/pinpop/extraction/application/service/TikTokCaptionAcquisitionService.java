package com.pinpop.extraction.application.service;

import com.pinpop.extraction.application.port.in.TikTokCaptionAcquisitionUseCase;
import com.pinpop.extraction.application.port.in.TikTokPostUrl;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData;
import com.pinpop.extraction.application.port.out.TikTokActorAcquisition;
import com.pinpop.extraction.application.port.out.TikTokDirectAcquisition;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

public final class TikTokCaptionAcquisitionService implements TikTokCaptionAcquisitionUseCase {
    private static final Duration FALLBACK_WINDOW = Duration.ofSeconds(95);
    private final TikTokDirectAcquisition direct;
    private final TikTokActorAcquisition actor;
    private final Clock clock;

    public TikTokCaptionAcquisitionService(TikTokDirectAcquisition direct,
            TikTokActorAcquisition actor, Clock clock) {
        this.direct = Objects.requireNonNull(direct);
        this.actor = Objects.requireNonNull(actor);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override public com.pinpop.extraction.application.port.in.InstagramOcrMediaUseCase.Photos openCarousel(
            Observation photo, Duration budget, java.util.function.BooleanSupplier cancelled) {
        if (photo.carouselSlides().isEmpty() || cancelled.getAsBoolean() || budget.isNegative() || budget.isZero()) return null;
        var session = direct.openCarousel(photo.carouselSlides(), budget, cancelled);
        return session == null ? null : new InstagramOcrMediaService.PhotoSession(session);
    }

    @Override public Result acquire(Command command) {
        return acquire(command, null);
    }

    @Override public Result acquire(Command command, Fallback fallback) {
        var outbound = new TikTokAcquisitionData.Command(target(command.submitted()), command.directBudget(), command.cancelled());
        var observed = direct.acquire(outbound, TikTokCaptionAcquisitionService::normalize);
        if (fallback == null || observed.resolved() == null || !observed.taskTerminated()
                || observed.status() != TikTokAcquisitionData.Status.INCOMPLETE
                    && observed.status() != TikTokAcquisitionData.Status.TEMPORARY_FAILURE) return inbound(observed);
        var now = clock.instant();
        if (command.cancelled().getAsBoolean() || Thread.currentThread().isInterrupted()
                || now.isAfter(fallback.latestStart()) || Duration.between(now, fallback.cleanupBy()).compareTo(FALLBACK_WINDOW) < 0
                || !fallback.stillAuthorized().getAsBoolean()) return inbound(observed);
        var authority = new TikTokAcquisitionData.Fallback(fallback.capacityTicket(), fallback.credential(), fallback.maxTotalChargeUsd(),
                fallback.latestStart(), fallback.cleanupBy(),
                () -> !command.cancelled().getAsBoolean() && fallback.stillAuthorized().getAsBoolean());
        return inbound(actor.acquire(observed.resolved(), observed.verifiedContentType(), authority, TikTokCaptionAcquisitionService::normalize));
    }

    private static TikTokAcquisitionData.Target normalize(String url) {
        return TikTokPostUrl.parse(url).map(TikTokCaptionAcquisitionService::target).orElse(null);
    }

    private static TikTokAcquisitionData.Target target(TikTokPostUrl input) {
        if (input instanceof TikTokPostUrl.Post post) {
            return new TikTokAcquisitionData.Target(post.normalizedUrl(), TikTokAcquisitionData.Route.valueOf(post.route().name()), post.postId());
        }
        return new TikTokAcquisitionData.Target(input.normalizedUrl(), null, null);
    }

    private static Result inbound(TikTokAcquisitionData.Result result) {
        var status = Status.valueOf(result.status().name());
        var resolved = result.resolved() == null ? null
                : TikTokPostUrl.parseCanonical(result.resolved().normalizedUrl()).orElseThrow();
        var source = result.observation();
        var observation = source == null ? null : new Observation(resolved, ContentType.valueOf(source.contentType().name()),
                Channel.valueOf(source.channel().name()), source.caption(), source.previewUrl(), source.observedAt(),
                source.carouselSlides());
        return new Result(status, observation, resolved, result.taskTerminated());
    }
}
