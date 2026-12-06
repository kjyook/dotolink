package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerCause;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerFailure;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerPhase;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class PaidPilotDetailedDiagnosticsTest {
    @TempDir Path temporary;

    @Test void firstDirectCauseAndLaterStoreOutcomeStaySeparateWithoutPrivateText() throws Exception {
        Path directory = temporary.toRealPath();
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        var details = new PaidPilotDetailedDiagnostics(directory, 1, "a".repeat(64), 105);
        details.execute(1, ExtractionResultProfile.QUALITY_V2);
        details.failure(1, WorkerFailure.COMPLETION_REJECTED, WorkerPhase.RESULT_COMMIT,
                WorkerCause.STORE_RETURNED_FALSE, "gemini");
        details.complete(1, false, null);
        details.failAfterDispatch(1, new IllegalStateException("private caption https://secret.invalid/"));
        details.terminal(1, "FAILED", "PROCESSING_OUTCOME_UNKNOWN");
        details.run(1, "ACK"); details.quiescent(1, 3);
        Path file = directory.resolve("worker-diagnostics-1.json");
        String text = Files.readString(file);
        var document = new ObjectMapper().readTree(text);
        assertThat(document.path("plannedRows").asInt()).isEqualTo(105);
        assertThat(document.path("rows").size()).isOne();
        var row = document.path("rows").get(0);
        assertThat(row.path("firstFailure").path("cause").asText()).isEqualTo("STORE_RETURNED_FALSE");
        assertThat(row.path("firstFailure").path("lastObservedProvider").asText()).isEqualTo("gemini");
        assertThat(row.path("complete").asText()).isEqualTo("RETURN_FALSE");
        assertThat(row.path("failAfterDispatchCalls").asInt()).isOne();
        assertThat(row.path("failAfterDispatchThrow").asText()).isEqualTo("OTHER_RUNTIME");
        assertThat(row.path("afterCommitObserved").asBoolean()).isTrue();
        assertThat(row.path("quiescent").asBoolean()).isTrue();
        assertThat(text).doesNotContain("private caption", "secret.invalid", "IllegalStateException");
        assertThat(Files.getPosixFilePermissions(file)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        assertThat(Files.size(file)).isLessThan(1_048_576);
        assertThatThrownBy(() -> new PaidPilotDetailedDiagnostics(directory, 1, "a".repeat(64), 105))
                .hasMessage("pilot detail diagnostics unavailable");
        assertThat(Files.readString(file)).isEqualTo(text);
    }

    @Test void omittedSnapshotDoesNotBecomeZeroOrASecondFailure() throws Exception {
        Path directory = temporary.toRealPath();
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        var details = new PaidPilotDetailedDiagnostics(directory, 2, "b".repeat(64), 105);
        details.execute(7, ExtractionResultProfile.LEGACY_V1);
        var row = new ObjectMapper().readTree(Files.readString(directory.resolve("worker-diagnostics-2.json")))
                .path("rows").get(0);
        assertThat(row.path("run").isNull()).isTrue();
        assertThat(row.path("terminal").isNull()).isTrue();
        assertThat(row.path("quiescent").isNull()).isTrue();
        details.failure(7, WorkerFailure.PREPARATION_EXCEPTION, WorkerPhase.PREPARATION,
                WorkerCause.INVALID_STATE, null);
        details.failure(7, WorkerFailure.COMPLETION_EXCEPTION, WorkerPhase.RESULT_COMMIT,
                WorkerCause.OTHER_RUNTIME, null);
        assertThat(details.failed()).isTrue();
        var after = new ObjectMapper().readTree(Files.readString(directory.resolve("worker-diagnostics-2.json")))
                .path("rows").get(0);
        assertThat(after.path("firstFailure").path("reason").asText()).isEqualTo("PREPARATION_EXCEPTION");
    }
}
