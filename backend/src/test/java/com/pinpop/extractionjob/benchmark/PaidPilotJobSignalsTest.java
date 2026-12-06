package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;

class PaidPilotJobSignalsTest {
    private static final ExtractionResultProfile PROFILE = ExtractionResultProfile.QUALITY_V2;
    record Event(String type, Map<String, ?> fields) { }
    static ExtractionJobWorkerStore.Lease lease(UUID id, UUID owner) {
        Instant accepted = Instant.parse("2026-01-01T00:00:00Z");
        return new ExtractionJobWorkerStore.Lease(id, owner, "https://www.instagram.com/p/Fixture/", 1,
                UUID.randomUUID(), accepted.plusSeconds(900), accepted.plusSeconds(86400), PROFILE,
                accepted, accepted.plusSeconds(2));
    }
    @Test void queuedExpiryDoesNotReleaseTheOtherActiveJobOrCreateProviderAuthority() {
        UUID active = UUID.randomUUID(), queued = UUID.randomUUID(), owner = UUID.randomUUID();
        var events = new ArrayList<Event>();
        var bridge = new PaidPilotJobSignals((type, fields) -> events.add(new Event(type, fields)),
                id -> new PaidPilotJobSignals.Identity(id.equals(active) ? 0 : 1, owner, PROFILE), ExtractionJobObservation.noOp());
        var lease = lease(active, owner); bridge.claimed(lease);
        bridge.dispatched(lease, ExtractionJobWorkerStore.DispatchAdmission.STARTED);
        bridge.record(ExtractionJobObservation.Stage.CACHE_MISS, PROFILE, ExtractionJobObservation.Outcome.ATTEMPTED, 2);
        bridge.committed(queued, PROFILE, ExtractionJobObservation.Outcome.FAILED, 900_000_000_000L);
        assertThat(bridge.activeSequence()).isZero();
        assertThat(new LinkedHashMap<String, Object>(events.get(1).fields())).containsEntry("serviceMs", null).containsEntry("queueMs", 900000.0)
                .containsEntry("budgetReserved", false).containsEntry("cache", "NONE");
        assertThat(bridge.nextOperation()).isOne();
        bridge.committed(active, PROFILE, ExtractionJobObservation.Outcome.PARTIAL_READY, 5_000_000_000L);
        assertThat(new LinkedHashMap<String, Object>(events.get(2).fields())).containsEntry("e2eMs", 5000.0).containsEntry("queueMs", 2000.0)
                .containsEntry("serviceMs", 3000.0).containsEntry("outcome", "PARTIAL_READY").containsEntry("budgetReserved", true);
        assertThatThrownBy(bridge::activeSequence).isInstanceOf(IllegalStateException.class);
    }
    @Test void wrapperKeepsTheRealClaimAndBudgetDecisionAndDoesNotSignalIgnoredDeliveries() {
        UUID id = UUID.randomUUID(), owner = UUID.randomUUID(); var lease = lease(id, owner);
        var events = new ArrayList<Event>();
        var bridge = new PaidPilotJobSignals((type, fields) -> events.add(new Event(type, fields)),
                ignored -> new PaidPilotJobSignals.Identity(2, owner, PROFILE), ExtractionJobObservation.noOp());
        var original = mock(ExtractionJobWorkerStore.class);
        when(original.claim(id)).thenReturn(new ExtractionJobWorkerStore.Ignore(), new ExtractionJobWorkerStore.Execute(lease));
        when(original.admitProviderDispatch(lease)).thenReturn(ExtractionJobWorkerStore.DispatchAdmission.STARTED);
        var wrapped = (ExtractionJobWorkerStore) bridge.wrapStore(original);
        assertThat(wrapped.claim(id)).isInstanceOf(ExtractionJobWorkerStore.Ignore.class);
        assertThat(events).isEmpty();
        assertThat(wrapped.claim(id)).isEqualTo(new ExtractionJobWorkerStore.Execute(lease));
        assertThat(wrapped.admitProviderDispatch(lease)).isEqualTo(ExtractionJobWorkerStore.DispatchAdmission.STARTED);
        verify(original, times(2)).claim(id); verify(original).admitProviderDispatch(lease);
        assertThat(events).hasSize(1);
    }
    @Test void activeFailureWithoutCacheObservationRemainsUnclassified() {
        UUID id = UUID.randomUUID(), owner = UUID.randomUUID();
        var events = new ArrayList<Event>();
        var bridge = new PaidPilotJobSignals((type, fields) -> events.add(new Event(type, fields)),
                ignored -> new PaidPilotJobSignals.Identity(0, owner, PROFILE), ExtractionJobObservation.noOp());
        var lease = lease(id, owner);
        bridge.claimed(lease);
        bridge.dispatched(lease, ExtractionJobWorkerStore.DispatchAdmission.STARTED);
        bridge.committed(id, PROFILE, ExtractionJobObservation.Outcome.FAILED, 5_000_000_000L);
        assertThat(events).hasSize(2);
        assertThat(events.get(1).type()).isEqualTo("JOB_TERMINAL");
        assertThat(new LinkedHashMap<String, Object>(events.get(1).fields()))
                .containsEntry("cache", "NONE").containsEntry("outcome", "FAILED")
                .containsEntry("budgetReserved", true).containsEntry("serviceMs", 3000.0);
        assertThatThrownBy(bridge::activeSequence).isInstanceOf(IllegalStateException.class);
    }
    @Test void brokenPrivatePipeFailsClosedAndRedactsTheOriginalException() {
        UUID id = UUID.randomUUID(), owner = UUID.randomUUID();
        var bridge = new PaidPilotJobSignals((type, fields) -> { throw new IOException("private-correlation-secret"); },
                ignored -> new PaidPilotJobSignals.Identity(0, owner, PROFILE), ExtractionJobObservation.noOp());
        assertThatThrownBy(() -> bridge.claimed(lease(id, owner))).hasMessageNotContaining("private-correlation-secret");
        assertThat(bridge.failed()).isTrue();
    }
}
