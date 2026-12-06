package com.pinpop.placeenrichment.application.service.consumer;

import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Candidate;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Source;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.Failure;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.FailureReason;
import java.net.URI;
import java.time.Duration;
import java.util.*;
import java.util.function.Function;
import java.util.function.LongSupplier;

import static com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.ImageEvent.*;

/** One delivery, with two slots per frozen candidate and separate source and host boundaries. */
final class ScopedPhotoRecovery {
    private static final long BLOCKED = Long.MAX_VALUE;

    record Input(Candidate candidate, SharedEnrichmentSourceProfile pin) {}
    record Step(Input input, URI url, boolean recovery) {
        @Override public String toString() { return "ScopedPhotoStep[redacted]"; }
    }

    private static final Set<FailureReason> TRANSIENT = EnumSet.of(
        FailureReason.CONNECTION, FailureReason.TIMEOUT, FailureReason.UNAVAILABLE);
    private static final Set<FailureReason> QUALITY = EnumSet.of(
        FailureReason.CONTENT_TYPE, FailureReason.FORMAT, FailureReason.ANIMATION, FailureReason.LOW_RESOLUTION);

    private static final class Entry {
        final Input input;
        URI next;
        String redirectHost;
        boolean firstDone;
        Integer firstStatus;
        boolean unresolvedAccess;
        long earliest = Long.MIN_VALUE;
        Entry(Input input) { this.input = input; this.next = input.candidate().url(); }
    }
    private static final class Cohort {
        final boolean tavily;
        final List<Entry> entries = new ArrayList<>();
        boolean classified;
        Cohort(boolean tavily) { this.tavily = tavily; }
    }

    private final List<Cohort> cohorts;
    private final Map<String, Long> waits = new HashMap<>();
    private final long end;
    private final LongSupplier clock;
    private final Function<URI, String> hostToken;
    private final SharedEnrichmentTelemetry telemetry;
    private long nextWake;
    private Entry current;

    ScopedPhotoRecovery(List<Input> inputs, long end, LongSupplier clock, Function<URI, String> hostToken,
                        SharedEnrichmentTelemetry telemetry) {
        var groups = new LinkedHashMap<String, Cohort>();
        inputs.stream().limit(8).forEach(input -> {
            var candidate = input.candidate();
            boolean tavily = candidate.source() == Source.TAVILY;
            String key = tavily ? candidate.cohortOrigin() : "";
            if (key != null) groups.computeIfAbsent(key, ignored -> new Cohort(tavily)).entries.add(new Entry(input));
        });
        this.cohorts = List.copyOf(groups.values());
        this.end = end;
        this.clock = clock;
        this.hostToken = hostToken;
        this.telemetry = telemetry;
    }

    Step next() {
        long now = clock.getAsLong();
        nextWake = end;
        for (var cohort : cohorts) {
            if (!cohort.classified) {
                var first = ready(cohort, false, now);
                if (first != null) return step(first, false);
                if (cohort.entries.stream().anyMatch(entry -> !entry.firstDone)) continue;
                cohort.classified = true;
                Integer code = cohort.entries.getFirst().firstStatus;
                if (cohort.entries.size() >= 2 && code != null && cohort.entries.stream().allMatch(e -> code.equals(e.firstStatus))) {
                    cohort.entries.forEach(e -> { e.next = null; e.unresolvedAccess = false; });
                    telemetry.imageEvent(ALL_SAME_HTTP, 1);
                }
            }
            long priorWake = nextWake;
            var recovery = ready(cohort, true, now);
            if (cohort.entries.stream().noneMatch(entry -> entry.next != null)) nextWake = priorWake;
            if (recovery != null) return step(recovery, true);
        }
        return null;
    }

    private Entry ready(Cohort cohort, boolean recovery, long now) {
        boolean earlierPending = false;
        for (var entry : cohort.entries) {
            if (entry.firstDone != recovery) continue;
            if (entry.next != null) {
                long available = Math.max(entry.earliest, Math.max(hostWait(hostToken.apply(entry.next)), hostWait(entry.redirectHost)));
                if (available < end && available <= now) return entry;
                if (available < end) {
                    nextWake = Math.min(nextWake, available);
                    earlierPending = true;
                    continue;
                }
                telemetry.imageEvent(HOST_SKIPPED, 1);
                entry.next = null;
                if (!recovery) entry.firstDone = true;
            }
            if (recovery && entry.unresolvedAccess && cohort.tavily) {
                if (!earlierPending) stop(cohort);
                break;
            }
        }
        return null;
    }

    private Step step(Entry entry, boolean recovery) {
        current = entry;
        return new Step(entry.input, entry.next, recovery);
    }

    long nanosToWait() {
        return nextWake == end ? 0 : Math.max(1, nextWake - clock.getAsLong());
    }

    Map<String, Long> hostWaits() {
        long now = clock.getAsLong();
        var wire = new HashMap<String, Long>();
        waits.forEach((host, until) -> {
            if (until == BLOCKED) wire.put(host, until);
            else if (until > now) wire.put(host, until - now);
        });
        return Map.copyOf(wire);
    }

    void excluded() {
        current.firstDone = true;
        current.next = null;
        current.unresolvedAccess = false;
    }

    void complete(Step step, Failure failure, boolean smallImage) {
        var outcome = failure == null ? null : failure.outcome();
        if (outcome != null && outcome.deferred()) {
            telemetry.imageEvent(HOST_DEFERRED, 1);
            current.redirectHost = outcome.hostToken();
            if (outcome.requests() == 0) return;
        }
        boolean attempted = failure == null || failure.reason() != FailureReason.QUEUE_TIMEOUT
            && failure.reason() != FailureReason.INVALID_TARGET && failure.reason() != FailureReason.STORAGE;
        if (attempted) {
            telemetry.imageEvent(ATTEMPT, 1);
            telemetry.imageEvent(step.recovery() ? RECOVERY_ATTEMPT : FIRST_ATTEMPT, 1);
        }
        Integer status = outcome == null ? null : outcome.status();
        boolean access = status != null && (status == 401 || status == 403 || status == 429);
        long now = clock.getAsLong();
        if (status != null && status == 429) {
            int seconds = outcome.waitSeconds();
            long until = now + Duration.ofSeconds(seconds).toNanos();
            waits.merge(outcome.hostToken(), seconds > 60 || until >= end ? BLOCKED : until, Math::max);
            telemetry.imageEvent(HOST_COOLDOWN, 1);
        }
        current.next = null;
        current.unresolvedAccess = access;
        if (step.recovery()) return;
        current.firstDone = true;
        boolean blocked = failure != null && failure.reason() == FailureReason.POLICY_BLOCKED;
        current.firstStatus = blocked ? null : status;
        URI alternate = current.input.candidate().variants().stream().filter(uri -> !uri.equals(step.url())).findFirst().orElse(null);
        if (outcome != null && outcome.deferred()) {
            current.next = step.url();
        } else {
            current.redirectHost = null;
            if (!blocked && status != null && status == 429) {
                current.next = step.url();
                current.redirectHost = outcome.hostToken();
            } else if (!blocked && (access || smallImage || failure != null && QUALITY.contains(failure.reason()))) {
                current.next = alternate;
            } else if (failure != null && TRANSIENT.contains(failure.reason())) {
                current.next = alternate == null ? step.url() : alternate;
                current.earliest = now + Duration.ofSeconds(1).toNanos();
            }
        }
    }

    private long hostWait(String token) { return token == null ? Long.MIN_VALUE : waits.getOrDefault(token, Long.MIN_VALUE); }

    private void stop(Cohort cohort) {
        cohort.entries.forEach(entry -> { entry.next = null; entry.unresolvedAccess = false; });
        telemetry.imageEvent(SITE_STOPPED, 1);
    }
}
