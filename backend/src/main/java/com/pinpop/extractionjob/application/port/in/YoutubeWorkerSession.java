package com.pinpop.extractionjob.application.port.in;

import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** A versioned operating-account session and policy supplied by Worker runtime composition. */
@FunctionalInterface
public interface YoutubeWorkerSession {
    String POLICY_VERSION = ExtractionJobRequestDigests.YOUTUBE_ASK_POLICY_VERSION;

    /** Empty during a pause or while a usable session is unavailable. No provider calls here. */
    Optional<Attempt> open();

    interface Attempt {
        String policyVersion();
        YoutubeAskAcquisitionUseCase acquisition(AcquisitionContext context);
        boolean permits(UUID owner, Instant acceptedAt, String videoId);
        boolean unrestrictedAccess(String videoId);
        /** Stops this session version only, including on other replicas. */
        void expired();
    }

    /** Keeps optional model normalization in the request's existing permit and time budget. */
    record AcquisitionContext(String requestId, AdmissionLease admission, BooleanSupplier cancelled,
            BooleanSupplier permitted) { }
}
