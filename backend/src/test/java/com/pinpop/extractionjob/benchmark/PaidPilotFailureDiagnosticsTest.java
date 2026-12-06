package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerFailure;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.pinpop.extractionjob.infrastructure.observability.MicrometerExtractionJobObservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.ObjectMapper;

class PaidPilotFailureDiagnosticsTest {
    @TempDir Path temporary;
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:02Z");
    private static final String PRIVATE = "private-caption https://secret.test/?token=secret";

    private Path directory() throws Exception {
        Path path = temporary.toRealPath();
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"));
        return path;
    }

    @ParameterizedTest @EnumSource(WorkerFailure.class)
    void actualServiceAndBridgePersistDistinctReasonBeforeUnknownStop(WorkerFailure reason) throws Exception {
        for (var profile : ExtractionResultProfile.values()) {
            Path path = Files.createDirectory(directory().resolve(profile.name()),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            UUID job = UUID.randomUUID(), owner = UUID.randomUUID();
            var lease = new ExtractionJobWorkerStore.Lease(job, owner, "https://example.test/private", 1,
                    UUID.randomUUID(), NOW.plusSeconds(300), NOW.plusSeconds(86400), profile, NOW.minusSeconds(2), NOW,profile==ExtractionResultProfile.NAVER_V1?UUID.randomUUID():null);
            var original = mock(ExtractionJobWorkerStore.class);
            when(original.claim(job)).thenReturn(new ExtractionJobWorkerStore.Execute(lease));
            when(original.admitProviderDispatch(lease)).thenReturn(ExtractionJobWorkerStore.DispatchAdmission.STARTED);
            when(original.complete(eq(lease), any())).thenAnswer(invocation -> {
                if (reason == WorkerFailure.COMPLETION_EXCEPTION) throw new IllegalStateException(PRIVATE);
                return false;
            });
            var registry = new SimpleMeterRegistry();
            try (var observations = new PaidPilotRuntimeObservations(path, UUID.randomUUID().toString(), "worker", 1)) {
                var events = new ArrayList<String>();
                var bridge = new PaidPilotJobSignals((type, fields) -> events.add(type),
                        ignored -> new PaidPilotJobSignals.Identity(0, owner, profile),
                        observations.withFailureDiagnostics(new MicrometerExtractionJobObservation(registry, "worker")));
                doAnswer(invocation -> {
                    var json = new ObjectMapper().readTree(Files.readString(path.resolve("worker-failures-1.json")));
                    assertThat(json.path("counts").size()).isOne();
                    assertThat(json.path("counts").get(0).path("reason").asText()).isEqualTo(reason.name());
                    assertThat(json.path("counts").get(0).path("count").asLong()).isOne();
                    assertThat(bridge.failed()).isFalse();
                    bridge.committed(job, profile, ExtractionJobObservation.Outcome.UNKNOWN, 3_000_000_000L);
                    return null;
                }).when(original).failAfterDispatch(lease, ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, true);
                var calls = new AtomicInteger();
                var naverProjection=mock(com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase.class);
                when(naverProjection.encode(any(),any())).thenReturn(new com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase.Encoded("RESULT_INVALID",false,null,0,false,List.of(),null,null,NOW));
                var service = new ExtractionJobWorkerService((ExtractionJobWorkerStore) bridge.wrapStore(original), command -> {
                    calls.incrementAndGet();
                    if (reason == WorkerFailure.PREPARATION_EXCEPTION) throw new IllegalStateException(PRIVATE);
                    return new PreparedAsyncPlaceCandidateResolution(PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE,
                            false, null, null);
                }, Clock.fixed(NOW, ZoneOffset.UTC)).withObservation(bridge).withQuality((ignored, command) -> {
                    calls.incrementAndGet();
                    if (reason == WorkerFailure.PREPARATION_EXCEPTION) throw new IllegalStateException(PRIVATE);
                    return new com.pinpop.placeresolution.application.port.in.PrepareQualityPlaceCandidatesUseCase.Prepared(
                            null, List.of(), null);
                }).withNaver((actualOwner,epoch,command)->{
                    calls.incrementAndGet();if(reason==WorkerFailure.PREPARATION_EXCEPTION)throw new IllegalStateException(PRIVATE);
                    return new com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.Prepared(null,List.of(),null,List.of());
                },naverProjection);
                assertThat(service.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                assertThat(bridge.failed()).isTrue();
                assertThat(events).containsExactly("JOB_STARTED", "JOB_TERMINAL");
                assertThat(calls).hasValue(1);
                verify(original).failAfterDispatch(lease, ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, true);
                var counter = registry.find("pinpop.extraction.jobs.worker.failure").counter();
                assertThat(counter.count()).isEqualTo(1);
                assertThat(counter.getId().getTags()).extracting(tag -> tag.getKey()).containsExactly("profile", "reason", "role");
            } finally { registry.close(); }
            String stored = Files.readString(path.resolve("worker-failures-1.json"));
            assertThat(stored).doesNotContain(PRIVATE, "secret", job.toString(), owner.toString(), "IllegalStateException", "stack");
            assertThat(Files.getPosixFilePermissions(path.resolve("worker-failures-1.json")))
                    .isEqualTo(PosixFilePermissions.fromString("rw-------"));
            assertThat(Files.size(path.resolve("worker-failures-1.json"))).isLessThan(2048);
        }
    }

    @Test void aggregateIsBoundedAndCannotReuseAnotherProcessFile() throws Exception {
        Path path = directory(); String campaign = UUID.randomUUID().toString();
        var sink = new PaidPilotFailureDiagnostics(path, campaign, 1, ExtractionJobObservation.noOp());
        for (var profile : ExtractionResultProfile.values()) for (var reason : WorkerFailure.values()) {
            sink.workerFailure(profile, reason); sink.workerFailure(profile, reason);
        }
        String before = Files.readString(path.resolve("worker-failures-1.json"));
        var json = new ObjectMapper().readTree(before);
        assertThat(json.path("counts").size()).isEqualTo(9);
        for (var row : json.path("counts")) assertThat(row.path("count").asLong()).isEqualTo(2);
        assertThat(json.path("campaign").asText()).isEqualTo(campaign);
        assertThat(json.path("pid").asLong()).isEqualTo(ProcessHandle.current().pid());
        assertThat(json.path("coverage").asText()).isEqualTo("observed-only");
        assertThat(before.length()).isLessThan(2048);
        assertThatThrownBy(() -> new PaidPilotFailureDiagnostics(path, UUID.randomUUID().toString(), 1, ExtractionJobObservation.noOp()))
                .hasMessage("pilot failure diagnostics unavailable");
        assertThat(Files.readString(path.resolve("worker-failures-1.json"))).isEqualTo(before);
        try (var files = Files.list(path)) { assertThat(files.toList()).containsExactly(path.resolve("worker-failures-1.json")); }
    }

    @Test void brokenMetricsStillPreserveFileAndWriterFailureDoesNotMasqueradeAsZero() throws Exception {
        Path path = directory();
        var broken = new ExtractionJobObservation() {
            public void record(Stage stage, ExtractionResultProfile profile, Outcome outcome, long nanos) { }
            public void workerFailure(ExtractionResultProfile profile, WorkerFailure reason) { throw new IllegalStateException(PRIVATE); }
        };
        var sink = new PaidPilotFailureDiagnostics(path, UUID.randomUUID().toString(), 1, broken);
        assertThatThrownBy(() -> sink.workerFailure(ExtractionResultProfile.LEGACY_V1, WorkerFailure.COMPLETION_REJECTED))
                .isInstanceOf(IllegalStateException.class);
        assertThat(Files.readString(path.resolve("worker-failures-1.json"))).contains("COMPLETION_REJECTED").doesNotContain(PRIVATE);
        Files.delete(path.resolve("worker-failures-1.json")); Files.createDirectory(path.resolve("worker-failures-1.json"));
        assertThatThrownBy(() -> sink.workerFailure(ExtractionResultProfile.LEGACY_V1, WorkerFailure.COMPLETION_EXCEPTION))
                .hasMessage("pilot failure diagnostics unavailable").hasNoCause();
        assertThat(Files.isDirectory(path.resolve("worker-failures-1.json"))).isTrue();
    }

    @Test void drainedGenerationRestartPreservesBothSnapshotsWithoutReusingEarlierEvidence() throws Exception {
        Path path = directory(); String campaign = UUID.randomUUID().toString();
        try (var first = new PaidPilotRuntimeObservations(path, campaign, "worker", 1)) {
            first.withFailureDiagnostics(ExtractionJobObservation.noOp());
        }
        String prior = Files.readString(path.resolve("worker-failures-1.json"));
        try (var second = new PaidPilotRuntimeObservations(path, campaign, "worker", 2)) {
            var sink = second.withFailureDiagnostics(ExtractionJobObservation.noOp());
            sink.workerFailure(ExtractionResultProfile.QUALITY_V2, WorkerFailure.PREPARATION_EXCEPTION);
        }
        assertThat(Files.readString(path.resolve("worker-failures-1.json"))).isEqualTo(prior);
        var json = new ObjectMapper().readTree(Files.readString(path.resolve("worker-failures-2.json")));
        assertThat(json.path("generation").asLong()).isEqualTo(2);
        assertThat(json.path("campaign").asText()).isEqualTo(campaign);
        assertThat(json.path("counts").size()).isOne();
        assertThat(json.path("counts").get(0).path("reason").asText()).isEqualTo("PREPARATION_EXCEPTION");
        assertThatThrownBy(() -> new PaidPilotFailureDiagnostics(path, campaign, 2, ExtractionJobObservation.noOp()))
                .hasMessage("pilot failure diagnostics unavailable");
        assertThatThrownBy(() -> new PaidPilotFailureDiagnostics(path, UUID.randomUUID().toString(), 2, ExtractionJobObservation.noOp()))
                .hasMessage("pilot failure diagnostics unavailable");
        assertThatThrownBy(() -> new PaidPilotFailureDiagnostics(path, campaign, 0, ExtractionJobObservation.noOp()))
                .hasMessage("invalid diagnostic generation");
    }
}
