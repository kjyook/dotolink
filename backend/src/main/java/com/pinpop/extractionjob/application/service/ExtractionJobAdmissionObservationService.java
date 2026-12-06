package com.pinpop.extractionjob.application.service;

import com.pinpop.extractionjob.application.port.in.ObserveExtractionJobAdmissionUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import java.util.Objects;

public final class ExtractionJobAdmissionObservationService implements ObserveExtractionJobAdmissionUseCase {
    private final ExtractionJobObservation observation;

    public ExtractionJobAdmissionObservationService(ExtractionJobObservation observation) {
        this.observation = Objects.requireNonNull(observation);
    }

    @Override public void record(Profile profile, Outcome outcome, long nanos) {
        try { observation.record(ExtractionJobObservation.Stage.ACCEPT_RESPONSE,
                ExtractionResultProfile.valueOf(profile.name()), ExtractionJobObservation.Outcome.valueOf(outcome.name()), nanos); }
        catch (RuntimeException ignored) { /* Observation never changes the admission response. */ }
    }
}
