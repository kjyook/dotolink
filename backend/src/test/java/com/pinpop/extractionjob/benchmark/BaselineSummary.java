package com.pinpop.extractionjob.benchmark;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Test-only aggregate calculation. Inputs deliberately have no URL, ID or content fields. */
final class BaselineSummary {
    static final long DEADLINE_MILLIS = 15 * 60 * 1_000L;

    enum Outcome { READY, NO_CANDIDATE, FAILED, UNKNOWN, REJECTED }

    record Sample(boolean newRequest, Outcome outcome, Long acceptedToTerminalMillis,
            int selectableCandidates, boolean proofIssuable, boolean qualityPartial) {
        Sample {
            Objects.requireNonNull(outcome);
            if (selectableCandidates < 0 || acceptedToTerminalMillis != null && acceptedToTerminalMillis < 0)
                throw new IllegalArgumentException("invalid synthetic sample");
            if (outcome == Outcome.REJECTED && acceptedToTerminalMillis != null)
                throw new IllegalArgumentException("rejected request has no terminal duration");
        }

        boolean validReady() {
            return newRequest && outcome == Outcome.READY && acceptedToTerminalMillis != null
                    && acceptedToTerminalMillis <= DEADLINE_MILLIS
                    && selectableCandidates > 0 && proofIssuable;
        }
    }

    record Result(int offeredNew, int validReady, int partialValidReady, int rejected,
            int failed, int unknown, int terminal, long p50Millis, long observedP95Millis) {
        double validReadyRatio() { return offeredNew == 0 ? 0 : (double) validReady / offeredNew; }
        Result withCommittedLatencies(List<Long> values) {
            if (values.size() != terminal) throw new IllegalStateException("committed timing count mismatch");
            var sorted = values.stream().sorted().toList();
            return new Result(offeredNew, validReady, partialValidReady, rejected, failed, unknown, terminal,
                    percentile(sorted, 50), percentile(sorted, 95));
        }
    }

    static Result summarize(List<Sample> samples) {
        int offered = 0, valid = 0, partial = 0, rejected = 0, failed = 0, unknown = 0, terminal = 0;
        List<Long> durations = new ArrayList<>();
        for (Sample sample : samples) {
            if (!sample.newRequest()) continue;
            offered++;
            if (sample.validReady()) {
                valid++;
                if (sample.qualityPartial()) partial++;
            }
            switch (sample.outcome()) {
                case REJECTED -> rejected++;
                case FAILED -> { failed++; terminal++; }
                case UNKNOWN -> { unknown++; terminal++; }
                default -> terminal++;
            }
            if (sample.acceptedToTerminalMillis() != null) durations.add(sample.acceptedToTerminalMillis());
        }
        durations.sort(Comparator.naturalOrder());
        return new Result(offered, valid, partial, rejected, failed, unknown, terminal,
                percentile(durations, 50), percentile(durations, 95));
    }

    private static long percentile(List<Long> sorted, int percentile) {
        if (sorted.isEmpty()) return 0;
        int rank = (int) Math.ceil(sorted.size() * percentile / 100.0);
        return sorted.get(Math.max(0, rank - 1));
    }
}
