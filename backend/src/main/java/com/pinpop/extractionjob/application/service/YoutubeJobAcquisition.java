package com.pinpop.extractionjob.application.service;

import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase;
import com.pinpop.extraction.application.port.in.YoutubeVideoUrl;
import com.pinpop.extractionjob.application.port.in.YoutubeWorkerSession;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.port.out.YoutubeWorkerSlot;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.YoutubeAnalysis;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.YoutubePlace;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;

import java.time.Duration;
import java.util.EnumSet;
import java.util.function.BooleanSupplier;

/** A single attempt bound to a committed dispatch and a pinned session version. */
final class YoutubeJobAcquisition {
    private final YoutubeWorkerSession.Attempt session;
    private final YoutubeWorkerSlot.Lease slot;
    private final ExtractionJobWorkerStore.Lease job;
    private final YoutubeVideoUrl video;
    private final EnumSet<YoutubeAskAcquisitionUseCase.Stage> reserved =
            EnumSet.noneOf(YoutubeAskAcquisitionUseCase.Stage.class);

    YoutubeJobAcquisition(YoutubeWorkerSession.Attempt session, YoutubeWorkerSlot.Lease slot,
            ExtractionJobWorkerStore.Lease job) {
        this.session = session;
        this.slot = slot;
        this.job = job;
        this.video = YoutubeVideoUrl.parseCanonical(job.normalizedUrl()).orElseThrow();
    }

    YoutubeVideoUrl video() {
        return video;
    }

    boolean permitted() {
        return YoutubeWorkerSession.POLICY_VERSION.equals(session.policyVersion())
                && session.permits(job.ownerId(), job.acceptedAt(), video.videoId())
                && (!reserved.contains(YoutubeAskAcquisitionUseCase.Stage.QUESTION) || session.unrestrictedAccess(video.videoId()));
    }

    YoutubeAnalysis acquire(String requestId, Object requestPermit, Duration remaining,
            BooleanSupplier cancelled, Runnable verifyAskAnswer) {
        if (!(requestPermit instanceof AdmissionLease admission)) {
            throw new IllegalArgumentException("YouTube request permit required");
        }
        BooleanSupplier permitted = () -> !cancelled.getAsBoolean() && slot.current() && permitted();
        var context = new YoutubeWorkerSession.AcquisitionContext(requestId, admission, cancelled, permitted);
        var result = session.acquisition(context).acquire(new YoutubeAskAcquisitionUseCase.Command(
                video.videoId(), remaining, this::permitted, () -> session.unrestrictedAccess(video.videoId()),
                cancelled, stage -> {
                    if (!permitted.getAsBoolean() || !reserved.add(stage)) return false;
                    if (stage == YoutubeAskAcquisitionUseCase.Stage.NORMALIZATION) verifyAskAnswer.run();
                    return true;
                }));
        if (result.status() == YoutubeAskAcquisitionUseCase.Status.SESSION_EXPIRED) session.expired();
        var places = result.places().stream()
                .map(place -> new YoutubePlace(place.name(), place.branchHint(), place.region(), place.addressHint()))
                .toList();
        return new YoutubeAnalysis(YoutubeAnalysis.Status.valueOf(result.status().name()), places);
    }
}
