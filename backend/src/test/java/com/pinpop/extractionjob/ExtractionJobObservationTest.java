package com.pinpop.extractionjob;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.infrastructure.observability.MicrometerExtractionJobObservation;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class ExtractionJobObservationTest {
    @Test
    void admissionMapsOnlyClosedPortOutcomes() {
        var events = new java.util.ArrayList<ExtractionJobObservation.Outcome>();
        var service = new com.pinpop.extractionjob.application.service.ExtractionJobAdmissionObservationService(
                (stage, profile, outcome, nanos) -> events.add(outcome));
        for (var outcome : com.pinpop.extractionjob.application.port.in.ObserveExtractionJobAdmissionUseCase.Outcome.values())
            service.record(com.pinpop.extractionjob.application.port.in.ObserveExtractionJobAdmissionUseCase.Profile.LEGACY_V1, outcome, 10);
        assertThat(events).containsExactly(ExtractionJobObservation.Outcome.ACCEPTED,
                ExtractionJobObservation.Outcome.REQUEST_INVALID, ExtractionJobObservation.Outcome.UNAUTHORIZED,
                ExtractionJobObservation.Outcome.CONFLICT, ExtractionJobObservation.Outcome.RATE_LIMITED,
                ExtractionJobObservation.Outcome.UNAVAILABLE, ExtractionJobObservation.Outcome.UNKNOWN,
                ExtractionJobObservation.Outcome.REJECTED);
    }

    @Test
    void registryContainsOnlyClosedAggregateLabels() {
        var registry = new SimpleMeterRegistry();
        try {
            var observation = new MicrometerExtractionJobObservation(registry, "worker");
            observation.record(ExtractionJobObservation.Stage.QUEUE_WAIT,
                    ExtractionResultProfile.QUALITY_V2, ExtractionJobObservation.Outcome.ACCEPTED, 123);
            var timer = registry.find("pinpop.extraction.jobs.stage").timer();
            assertThat(timer).isNotNull();
            assertThat(timer.count()).isEqualTo(1);
            assertThat(timer.getId().getTags()).extracting(tag -> tag.getKey() + "=" + tag.getValue())
                    .containsExactly("outcome=accepted", "profile=QUALITY_V2", "role=worker", "stage=queue_wait");
        } finally {
            registry.close();
        }
    }

    @Test
    void privateTerminalCorrelationIsDiscardedByProductionMetrics() {
        var registry = new SimpleMeterRegistry();
        try {
            var observation = new MicrometerExtractionJobObservation(registry, "worker");
            var jobIds = java.util.List.of(java.util.UUID.randomUUID(), java.util.UUID.randomUUID());
            for (var jobId : jobIds) {
                observation.committed(jobId, ExtractionResultProfile.QUALITY_V2,
                        ExtractionJobObservation.Outcome.FAILED, 100);
            }
            assertThat(registry.find("pinpop.extraction.jobs.stage").timers()).hasSize(1);
            assertThat(registry.getMeters()).allSatisfy(meter ->
                    assertThat(meter.getId().getTags()).allSatisfy(tag -> {
                        assertThat(tag.getKey()).isIn("outcome", "profile", "role", "stage", "le");
                        assertThat(tag.getValue()).isNotIn(jobIds.stream().map(Object::toString).toList());
                    }));
            var timer = registry.find("pinpop.extraction.jobs.stage").timer();
            assertThat(timer.count()).isEqualTo(2);
            assertThat(timer.getId().getTags()).extracting(tag -> tag.getKey() + "=" + tag.getValue())
                    .containsExactly("outcome=failed", "profile=QUALITY_V2", "role=worker", "stage=accept_to_terminal");
        } finally { registry.close(); }
    }
}
