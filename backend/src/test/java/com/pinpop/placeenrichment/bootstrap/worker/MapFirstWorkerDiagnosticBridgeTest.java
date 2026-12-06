package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;

import java.util.ArrayList;
import java.util.List;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;
import com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticContext;
import com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticObserver;
import com.pinpop.placeenrichment.worker.messaging.ManualPlaceEnrichmentDelivery;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;

class MapFirstWorkerDiagnosticBridgeTest {
    @Test void sameObserverNestedWrongOrderWrongThreadAndDoubleCloseRetainActualAckInOriginatingInvocation() throws Exception {
        List<MapFirstDiagnosticEvent> events = new ArrayList<>();
        var observer = WorkerDiagnosticObserver.safe(new MapFirstWorkerDiagnosticBridge(event -> { events.add(event); return Delivery.EMITTED_LOCAL; }));
        var outer = observer.open();
        String outerTrace = events.getFirst().invocationTrace();
        var inner = observer.open();
        String innerTrace = events.getLast().invocationTrace();
        outer.close();
        Thread wrong = Thread.startVirtualThread(inner::close); wrong.join();
        Channel channel = mock(Channel.class);
        new ManualPlaceEnrichmentDelivery(observer).complete(channel, 7L, ManualPlaceEnrichmentDelivery.Outcome.ACK);
        assertThat(events.getLast().reason()).isEqualTo(Reason.ACTUAL_ACK_RETURNED);
        assertThat(events.getLast().invocationTrace()).isEqualTo(innerTrace);
        inner.close(); inner.close();
        observer.event(WorkerDiagnosticObserver.Boundary.CONSUMER, WorkerDiagnosticObserver.Result.PASSED);
        assertThat(events.getLast().invocationTrace()).isEqualTo(outerTrace);
        outer.close(); outer.close();
        int count = events.size();
        observer.event(WorkerDiagnosticObserver.Boundary.CONSUMER, WorkerDiagnosticObserver.Result.PASSED);
        assertThat(events).hasSize(count);
        assertThat(events.stream().filter(e -> e.kind() == Kind.INVOCATION_END)).hasSize(2)
                .anyMatch(e -> e.invocationTrace().equals(innerTrace) && e.outcome() == Outcome.ACK)
                .anyMatch(e -> e.invocationTrace().equals(outerTrace) && e.outcome() == Outcome.UNKNOWN);
        verify(channel).basicAck(7L, false); verifyNoMoreInteractions(channel);
    }
}
