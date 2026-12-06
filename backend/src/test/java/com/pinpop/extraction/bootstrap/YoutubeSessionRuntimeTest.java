package com.pinpop.extraction.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase;
import com.pinpop.extraction.application.port.in.YoutubeAskAcquisitionUseCase.Status;
import com.pinpop.extraction.application.port.out.YoutubeAskExchange;
import com.pinpop.extraction.application.service.YoutubeAskAcquisitionService;
import com.pinpop.extraction.infrastructure.youtube.YoutubeAskPlaceReader;
import com.pinpop.extraction.infrastructure.youtube.YoutubeRuntimeState;
import com.pinpop.extraction.infrastructure.youtube.YoutubeRuntimeState.SessionStatus;
import com.pinpop.extraction.infrastructure.youtube.YoutubeSessionSecret.Version;
import com.pinpop.extractionjob.application.port.in.YoutubeAdmissionPolicy;
import com.pinpop.extractionjob.application.port.in.YoutubeWorkerSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

public class YoutubeSessionRuntimeTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String VIDEO = "TESTONLY001";
    private static final String OLD = YoutubeRuntimeState.digest("version:original");
    private static final String NEW = YoutubeRuntimeState.digest("version:rotated");

    @Test void aLimitedVideoDoesNotExpireTheSessionAndAnExpiredGenerationStopsBothWorkers() {
        var state = new SharedState();
        var version = new AtomicReference<>(OLD);
        var result = new AtomicReference<>(Status.UNSUPPORTED);
        var attempts = new AtomicInteger();
        var first = worker(state, version, result, attempts);
        var second = worker(state, version, result, attempts);

        assertThat(run(first.open().orElseThrow()).status()).isEqualTo(Status.UNSUPPORTED);
        assertThat(state.status(OLD)).isEqualTo(SessionStatus.NEW);
        result.set(Status.SESSION_EXPIRED);
        assertThat(run(second.open().orElseThrow()).status()).isEqualTo(Status.SESSION_EXPIRED);
        assertThat(first.open()).isEmpty();
        assertThat(second.open()).isEmpty();
        assertThat(attempts).hasValue(2);

        var notifications = new AtomicInteger();
        new YoutubeSessionAlerts(state, () -> { throw new IllegalStateException("simulated unavailable"); }).deliver();
        assertThat(state.pendingAlerts()).containsExactly(OLD);

        version.set(NEW);
        new YoutubeSessionAlerts(state, notifications::incrementAndGet).deliver();
        assertThat(notifications).hasValue(1);
        assertThat(state.pendingAlerts()).isEmpty();

        result.set(Status.NO_PLACES);
        // Two opens can observe NEW, but only one can commit the expected NEW state.
        var firstProbe = first.open().orElseThrow();
        var secondProbe = second.open().orElseThrow();
        assertThat(run(firstProbe).status()).isEqualTo(Status.NO_PLACES);
        assertThat(run(secondProbe).status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(state.finish(OLD, "old-attempt", SessionStatus.EXPIRED)).isFalse();
        assertThat(state.status(NEW)).isEqualTo(SessionStatus.READY);
        assertThat(run(second.open().orElseThrow()).status()).isEqualTo(Status.NO_PLACES);
        assertThat(attempts).hasValue(4);
    }

    @Test void anUnconfirmedWriteNeverRedispatchesTheSameVersionAcrossRestart() {
        var state = new SharedState();
        var version = new AtomicReference<>(OLD);
        var status = new AtomicReference<>(Status.OUTCOME_UNKNOWN);
        var calls = new AtomicInteger();
        state.failAfterBegin = true;
        assertThat(run(worker(state, version, status, calls).open().orElseThrow()).status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(calls).hasValue(0);
        state.failAfterBegin = false;
        assertThat(worker(state, version, status, calls).open()).isEmpty();

        version.set(NEW);
        state.failBeforeFinish = true;
        assertThat(run(worker(state, version, status, calls).open().orElseThrow()).status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(calls).hasValue(1);
        state.failBeforeFinish = false;
        assertThat(worker(state, version, status, calls).open()).isEmpty();
    }

    @Test void unreadableStateDoesNotDispatchAcrossReplicas() {
        var state = new SharedState();
        var version = new AtomicReference<>(OLD);
        var status = new AtomicReference<>(Status.NO_PLACES);
        var calls = new AtomicInteger();
        state.failRead = true;
        assertThat(worker(state, version, status, calls).open()).isEmpty();
        assertThat(worker(state, version, status, calls).open()).isEmpty();
        assertThat(calls).hasValue(0);
        state.failRead = false;
        assertThat(run(worker(state, version, status, calls).open().orElseThrow()).status()).isEqualTo(Status.NO_PLACES);
        assertThat(calls).hasValue(1);
    }

    @Test void withdrawnOrUnconfirmedRightsPreventDispatchAndCompletion() {
        var state = new SharedState();
        var version = new AtomicReference<>(OLD);
        var calls = new AtomicInteger();
        var worker = worker(state, version, new AtomicReference<>(Status.NO_PLACES), calls);
        var attempt = worker.open().orElseThrow();
        assertThat(attempt.permits(OWNER, NOW, VIDEO)).isTrue();
        assertThat(attempt.permits(UUID.randomUUID(), NOW, VIDEO)).isFalse();
        assertThat(attempt.permits(OWNER, NOW, "TESTONLY002")).isFalse();
        state.rights = null;
        assertThat(run(attempt).status()).isEqualTo(Status.UNAVAILABLE);
        assertThat(attempt.permits(OWNER, NOW, VIDEO)).isFalse();
        assertThat(worker.open()).isEmpty();
        assertThat(calls).hasValue(0);
    }

    @Test void normalizationUsesOneApprovalThatIncludesTheCurrentOwnerAndVideo() {
        var state = new SharedState();
        var worker = new YoutubeSessionRuntime(state, () -> Optional.of(new Version(OLD, null, null)),
                (version, context, confirmed, normalizeAllowed) -> command -> {
                    var previous = state.rights;
                    assertThat(normalizeAllowed.getAsBoolean()).isFalse();
                    state.rights = new YoutubeRuntimeState.Rights(previous.expiresAt(), previous.owners(), previous.videos(), true);
                    assertThat(normalizeAllowed.getAsBoolean()).isTrue();
                    state.rights = new YoutubeRuntimeState.Rights(previous.expiresAt(), previous.owners(),
                            Set.of(YoutubeRuntimeState.digest("video:TESTONLY002")), true);
                    assertThat(normalizeAllowed.getAsBoolean()).isFalse();
                    return new YoutubeAskAcquisitionUseCase.Result(Status.NOT_AUTHORIZED, List.of());
                }, CLOCK);
        assertThat(run(worker.open().orElseThrow()).status()).isEqualTo(Status.NOT_AUTHORIZED);
    }

    @Test void aNewReferenceOrPolicyFormCannotAuthorizeAnInFlightAttempt() {
        var state = new SharedState();
        var fixed = state.rights;
        var approved = new YoutubeRuntimeState.Rights(fixed.expiresAt(), fixed.owners(), Set.of(), false, "first-grant");
        var replacement = new YoutubeRuntimeState.Rights(fixed.expiresAt(), fixed.owners(), Set.of(), false, "other-grant");
        state.rights = approved;
        var worker = worker(state, new AtomicReference<>(OLD), new AtomicReference<>(Status.NO_PLACES), new AtomicInteger());

        var first = worker.open().orElseThrow();
        assertThat(first.permits(OWNER, NOW, "TESTONLY002")).isTrue();
        assertThat(first.unrestrictedAccess("TESTONLY002")).isTrue();
        assertThat(first.unrestrictedAccess(VIDEO)).isFalse();
        state.rights = replacement;
        assertThat(first.permits(OWNER, NOW, "TESTONLY002")).isFalse();
        state.rights = approved;
        assertThat(first.unrestrictedAccess("TESTONLY002")).isFalse();

        var second = worker.open().orElseThrow();
        assertThat(second.permits(OWNER, NOW, VIDEO)).isTrue();
        state.rights = fixed;
        assertThat(second.unrestrictedAccess(VIDEO)).isFalse();

        var third = worker.open().orElseThrow();
        assertThat(third.permits(OWNER, NOW, "TESTONLY002")).isFalse();
        assertThat(third.permits(OWNER, NOW, VIDEO)).isTrue();
    }

    public static YoutubeWorkerSession withSyntheticAsk(YoutubeRuntimeState state, YoutubeAskExchange exchange) {
        return new YoutubeSessionRuntime(state, () -> Optional.of(new Version(OLD, null, null)),
                (version, context, confirmed, normalizeAllowed) -> new YoutubeAskAcquisitionService(
                        new YoutubeObservedAsk(exchange, null, confirmed), new YoutubeAskPlaceReader(), null, System::nanoTime),
                Clock.systemUTC());
    }

    public static YoutubeAdmissionPolicy admission(YoutubeRuntimeState state) {
        return new YoutubeRuntimeConfiguration.Admission().youtubeAdmissionPolicy(state);
    }

    private static YoutubeSessionRuntime worker(SharedState state, AtomicReference<String> version,
            AtomicReference<Status> result, AtomicInteger attempts) {
        return new YoutubeSessionRuntime(state, () -> Optional.of(new Version(version.get(), null, null)),
                (session, context, probeConfirmed, normalizeAllowed) -> command -> {
                    attempts.incrementAndGet();
                    if (result.get() == Status.NO_PLACES) probeConfirmed.run();
                    return new YoutubeAskAcquisitionUseCase.Result(result.get(), List.of());
                }, CLOCK);
    }

    private static YoutubeAskAcquisitionUseCase.Result run(YoutubeWorkerSession.Attempt attempt) {
        var context = new YoutubeWorkerSession.AcquisitionContext("synthetic", null, () -> false,
                () -> attempt.permits(OWNER, NOW, VIDEO));
        return attempt.acquisition(context).acquire(new YoutubeAskAcquisitionUseCase.Command(
                VIDEO, Duration.ofSeconds(1), context.permitted(), () -> true, () -> false, stage -> true));
    }

    private static final class SharedState implements YoutubeRuntimeState {
        private record Stored(SessionStatus status, String attempt) { }
        private final Map<String, Stored> versions = new HashMap<>();
        private final Set<String> alerts = new java.util.HashSet<>();
        private boolean failAfterBegin;
        private boolean failBeforeFinish;
        private boolean failRead;
        private Rights rights = new Rights(NOW.plusSeconds(120), Set.of(YoutubeRuntimeState.digest("owner:" + OWNER)),
                Set.of(YoutubeRuntimeState.digest("video:" + VIDEO)), false);

        @Override public Optional<Rights> rights() { return Optional.ofNullable(rights); }
        @Override public SessionStatus status(String generation) {
            if (failRead) throw new IllegalStateException("simulated unavailable state read");
            return versions.getOrDefault(generation, new Stored(SessionStatus.NEW, null)).status();
        }
        @Override public boolean begin(String generation, SessionStatus expected, String attempt) {
            if (status(generation) != expected) return false;
            versions.put(generation, new Stored(SessionStatus.IN_FLIGHT, attempt));
            if (failAfterBegin) throw new IllegalStateException("simulated ambiguous write");
            return true;
        }
        @Override public boolean finish(String generation, String attempt, SessionStatus outcome) {
            if (failBeforeFinish) throw new IllegalStateException("simulated write failure");
            if (!new Stored(SessionStatus.IN_FLIGHT, attempt).equals(versions.get(generation))) return false;
            versions.put(generation, new Stored(outcome, null));
            if (outcome == SessionStatus.EXPIRED) alerts.add(generation);
            return true;
        }
        @Override public List<String> pendingAlerts() { return List.copyOf(alerts); }
        @Override public void acknowledgeAlert(String generation) { alerts.remove(generation); }
    }
}
