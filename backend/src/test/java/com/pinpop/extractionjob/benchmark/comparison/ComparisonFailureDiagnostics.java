package com.pinpop.extractionjob.benchmark.comparison;

import java.nio.file.Path;
import java.util.*;

import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;

/** Bounded aggregate evidence survives JVM shutdown; no correlation or exception text enters this sink. */
final class ComparisonFailureDiagnostics implements ExtractionJobObservation {
    private final Path destination;
    private final ExtractionJobObservation delegate;
    private final String campaign;
    private final long generation;
    private final Map<ExtractionResultProfile, EnumMap<WorkerFailure, Long>> counts = new EnumMap<>(ExtractionResultProfile.class);

    ComparisonFailureDiagnostics(Path directory, String campaign, long generation, ExtractionJobObservation delegate) {
        if (generation < 1) throw new IllegalArgumentException("invalid diagnostic generation");
        this.generation = generation;
        this.destination = directory.resolve("worker-failures-" + generation + ".json");
        this.delegate = Objects.requireNonNull(delegate);
        this.campaign = UUID.fromString(campaign).toString();
        // A prior process/campaign's file must never be silently reused or reset.
        publish(false);
    }

    @Override public void record(Stage stage, ExtractionResultProfile profile, Outcome outcome, long nanos) {
        delegate.record(stage, profile, outcome, nanos);
    }

    @Override public void committed(UUID jobId, ExtractionResultProfile profile, Outcome outcome, long nanos) {
        delegate.committed(jobId, profile, outcome, nanos);
    }

    @Override public synchronized void workerFailure(ExtractionResultProfile profile, WorkerFailure reason) {
        Objects.requireNonNull(profile); Objects.requireNonNull(reason);
        try { delegate.workerFailure(profile, reason); }
        finally {
            counts.computeIfAbsent(profile, ignored -> new EnumMap<>(WorkerFailure.class))
                    .merge(reason, 1L, Math::addExact);
            publish(true);
        }
    }

    private void publish(boolean replace) {
        var rows = new ArrayList<Map<String, Object>>();
        counts.forEach((key, values) -> values.forEach((failure, count) ->
                rows.add(Map.of("profile", key.name(), "reason", failure.name(), "count", count))));
        try {
            // Synchronous publication precedes failAfterDispatch and the UNKNOWN watchdog exit.
            // This file survives observation.close(); operator retention cleanup owns it.
            // Counts are observed lower bounds, not proof that unobserved failures did not occur.
            ComparisonRuntimeObservations.write(destination, Map.of("version", 1, "campaign", campaign,
                    "role", "worker", "generation", generation, "pid", ProcessHandle.current().pid(),
                    "startedAt", ProcessHandle.current().info().startInstant().orElseThrow().toEpochMilli(),
                    "coverage", "observed-only", "counts", rows), replace);
        } catch (Exception unavailable) {
            throw new IllegalStateException("pilot failure diagnostics unavailable");
        }
    }
}
