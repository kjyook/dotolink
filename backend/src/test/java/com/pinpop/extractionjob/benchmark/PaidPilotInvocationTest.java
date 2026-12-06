package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import org.junit.jupiter.api.Test;

class PaidPilotInvocationTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private static ExtractionJobWorkerStore.Lease job(UUID id) {
        return new ExtractionJobWorkerStore.Lease(id, UUID.randomUUID(), "https://example.invalid/redacted", 7,
                UUID.randomUUID(), NOW.plusSeconds(300), NOW.plusSeconds(3600), ExtractionResultProfile.QUALITY_V2,
                NOW.minusSeconds(2), NOW);
    }

    private static final class OriginalLease implements AdmissionLease {
        final AtomicBoolean active = new AtomicBoolean(true);
        @Override public ProviderRoute route() { return ProviderRoute.PLACE_RESOLUTION; }
        @Override public boolean isActive() { return active.get(); }
        @Override public boolean isCancellationRequested() { return false; }
        @Override public void close() { active.set(false); }
    }

    @Test void originalLeaseAndTaskResidualCannotBeReportedAsQuiescent() {
        UUID id = UUID.randomUUID(); var tracker = new PaidPilotInvocation(); var token = tracker.begin(id);
        var lease = new OriginalLease(); tracker.claimed(job(id), 1);
        tracker.coordinatorBegin(token); tracker.coordinatorEnd(token, lease, false);
        tracker.terminal(id, 7, true);
        assertThatThrownBy(() -> tracker.returned(token, RunExtractionJobUseCase.Outcome.ACK, 0))
                .hasMessage("pilot original invocation evidence differs");
        assertThat(tracker.failed()).isTrue();

        var second = new PaidPilotInvocation(); var other = second.begin(id); second.claimed(job(id), 1);
        var drained = new OriginalLease(); second.coordinatorBegin(other); second.coordinatorEnd(other, drained, false);
        second.taskSnapshot(drained, 1, 0, 0); drained.close(); second.terminal(id, 7, true);
        assertThatThrownBy(() -> second.returned(other, RunExtractionJobUseCase.Outcome.ACK, 0))
                .hasMessage("pilot original invocation evidence differs");
    }

    @Test void unconfirmedHttpAndWrongDurableFenceNeverCreateExecutionEnd() {
        UUID id = UUID.randomUUID(); var tracker = new PaidPilotInvocation(); var token = tracker.begin(id);
        tracker.claimed(job(id), 3);
        tracker.httpIntent(); tracker.httpOperation(token, 3, 1, "apify");
        tracker.terminal(id, 7, true);
        assertThatThrownBy(() -> tracker.returned(token, RunExtractionJobUseCase.Outcome.ACK, 1))
                .hasMessage("pilot original invocation evidence differs");

        var other = new PaidPilotInvocation(); other.begin(id); other.claimed(job(id), 3);
        assertThatThrownBy(() -> other.terminal(id, 8, true)).hasMessage("pilot original invocation evidence differs");
    }

    @Test void originalCoordinatorObjectDrainsAndStaleOldTokenCannotAdoptNextJob() {
        UUID id = UUID.randomUUID(); var tracker = new PaidPilotInvocation(); var token = tracker.begin(id);
        tracker.claimed(job(id), 4);
        var original = mock(ProviderConcurrencyCoordinator.class);
        var command = mock(RequestAdmissionCommand.class);
        var lease = new OriginalLease();
        when(original.acquireRequest(command)).thenReturn(new AdmissionResult.Granted(lease));
        var observed = new PaidPilotCoordinatorObservation(original, tracker);
        assertThat(((AdmissionResult.Granted) observed.acquireRequest(command)).lease()).isSameAs(lease);
        observed.recordRequestTaskSnapshot(lease, 1, 1, 1);
        observed.recordRequestTaskSnapshot(lease, 0, 0, 0);
        verify(original, times(2)).recordRequestTaskSnapshot(any(), anyLong(), anyLong(), anyLong());
        lease.close(); tracker.terminal(id, 7, true);
        assertThat(tracker.returned(token, RunExtractionJobUseCase.Outcome.ACK, 0)).isNotNull();
        tracker.ended(token);

        UUID next = UUID.randomUUID(); tracker.begin(next);
        assertThatThrownBy(() -> tracker.requestOwner(lease)).hasMessage("pilot original invocation evidence differs");
        assertThat(tracker.failed()).isTrue();
    }

    @Test void terminalMustPrecedeReturnedAckAndCannotBeDuplicated() {
        UUID id = UUID.randomUUID(); var early = new PaidPilotInvocation(); var earlyToken = early.begin(id);
        early.claimed(job(id), 5);
        assertThatThrownBy(() -> early.returned(earlyToken, RunExtractionJobUseCase.Outcome.ACK, 0))
                .hasMessage("pilot original invocation evidence differs");
        assertThat(early.failed()).isTrue();

        var duplicate = new PaidPilotInvocation(); duplicate.begin(id); duplicate.claimed(job(id), 5);
        duplicate.terminal(id, 7, true);
        assertThatThrownBy(() -> duplicate.terminal(id, 7, true))
                .hasMessage("pilot original invocation evidence differs");
    }

    @Test void lateKakaoTaskAndOriginalPendingCoordinatorCannotReleaseNextOffer() {
        UUID id = UUID.randomUUID(); var pending = new PaidPilotInvocation(); var token = pending.begin(id);
        pending.claimed(job(id), 8); pending.coordinatorBegin(token); pending.terminal(id, 7, true);
        assertThatThrownBy(() -> pending.returned(token, RunExtractionJobUseCase.Outcome.ACK, 0))
                .hasMessage("pilot original invocation evidence differs");

        var late = new PaidPilotInvocation(); var other = late.begin(id); late.claimed(job(id), 8);
        var lease = new OriginalLease(); late.coordinatorBegin(other); late.coordinatorEnd(other, lease, false);
        late.kakaoStage(other, lease); late.taskSnapshot(lease, 0, 0, 0);
        lease.close(); late.terminal(id, 7, true);
        assertThat(late.returned(other, RunExtractionJobUseCase.Outcome.ACK, 0)).isNotNull();
        assertThatThrownBy(() -> late.taskSnapshot(lease, 1, 1, 1))
                .hasMessage("pilot original invocation evidence differs");
        assertThat(late.failed()).isTrue();
    }
}
