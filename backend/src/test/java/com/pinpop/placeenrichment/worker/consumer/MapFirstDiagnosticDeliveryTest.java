package com.pinpop.placeenrichment.worker.consumer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticObserver;
import com.pinpop.placeenrichment.worker.messaging.ManualPlaceEnrichmentDelivery;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;

class MapFirstDiagnosticDeliveryTest {
	@Test void actualChannelReturnIsRecordedOnlyAfterThatMethodReturnedForAllThreeActions() throws Exception {
		for (var action : ManualPlaceEnrichmentDelivery.Outcome.values()) {
			List<WorkerDiagnosticObserver.Boundary> events = new ArrayList<>();
			Channel channel = mock(Channel.class);
			WorkerDiagnosticObserver observer = observer(events, false);
			var delivery = new ManualPlaceEnrichmentDelivery(observer);
			doAnswer(call -> {
				assertThat(events).containsExactly(WorkerDiagnosticObserver.Boundary.DELIVERY_INTENT);
				return null;
			}).when(channel).basicAck(7L, false);
			doAnswer(call -> { assertThat(events).hasSize(1); return null; }).when(channel).basicNack(7L, false, true);
			doAnswer(call -> { assertThat(events).hasSize(1); return null; }).when(channel).basicReject(7L, false);
			delivery.complete(channel, 7L, action);
			assertThat(events).containsExactly(WorkerDiagnosticObserver.Boundary.DELIVERY_INTENT, WorkerDiagnosticObserver.Boundary.DELIVERY_RETURN);
		}
	}

	@Test void channelIOExceptionRemainsSameExceptionAndDoesNotBecomeReturnedAck() throws Exception {
		Channel channel = mock(Channel.class);
		IOException failure = new IOException("PRIVATE_ERROR_CANARY");
		doThrow(failure).when(channel).basicAck(7L, false);
		List<WorkerDiagnosticObserver.Result> results = new ArrayList<>();
		var delivery = new ManualPlaceEnrichmentDelivery(new WorkerDiagnosticObserver() {
			public Scope open() { return () -> {}; }
			public void job(UUID job) { }
			public void event(Boundary boundary, Result result) { results.add(result); }
		});
		assertThatThrownBy(() -> delivery.complete(channel, 7L, ManualPlaceEnrichmentDelivery.Outcome.ACK)).isSameAs(failure);
		assertThat(results).containsExactly(WorkerDiagnosticObserver.Result.ACK, WorkerDiagnosticObserver.Result.IO_FAILURE);
	}

	@Test void observerExceptionCannotPreventOrDuplicateRealAck() throws Exception {
		Channel channel = mock(Channel.class);
		var delivery = new ManualPlaceEnrichmentDelivery(observer(new ArrayList<>(), true));
		assertThatCode(() -> delivery.complete(channel, 7L, ManualPlaceEnrichmentDelivery.Outcome.ACK)).doesNotThrowAnyException();
		verify(channel, times(1)).basicAck(7L, false);
		verifyNoMoreInteractions(channel);
	}

	private static WorkerDiagnosticObserver observer(List<WorkerDiagnosticObserver.Boundary> events, boolean broken) {
		return new WorkerDiagnosticObserver() {
			public Scope open() { return () -> {}; }
			public void job(UUID job) { }
			public void event(Boundary boundary, Result result) {
				if (broken) throw new IllegalStateException("PRIVATE_AUTH_CANARY");
				events.add(boundary);
			}
		};
	}
}
