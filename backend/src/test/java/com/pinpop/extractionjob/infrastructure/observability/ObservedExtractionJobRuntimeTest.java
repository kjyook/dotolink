package com.pinpop.extractionjob.infrastructure.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import com.pinpop.extractionjob.application.port.out.ExtractionPushGateway;
import com.pinpop.extractionjob.infrastructure.observability.ExtractionJobRuntimeObservation.*;
import org.junit.jupiter.api.Test;

class ObservedExtractionJobRuntimeTest {
	@Test
	void dispositionsAndOriginalExceptionsAreUnchangedEvenWhenObservationFails() {
		var observation = mock(ExtractionJobRuntimeObservation.class);
		doThrow(new IllegalStateException()).when(observation).processed(any(), anyLong());
		doThrow(new IllegalStateException()).when(observation).cleanupSucceeded();
		doThrow(new IllegalStateException()).when(observation).pushed(any());
		var observed = new ObservedExtractionJobRuntime(observation);
		for (var outcome : Outcome.values()) assertThat(observed.run(() -> outcome, value -> value)).isSameAs(outcome);
		var failure = new IllegalArgumentException("private");
		assertThatThrownBy(() -> observed.run(() -> { throw failure; }, value -> Outcome.ACK)).isSameAs(failure);
		observed.maintain(() -> { });
		assertThatThrownBy(() -> observed.maintain(() -> { throw failure; })).isSameAs(failure);
		var response = new ExtractionPushGateway.Response(200, "private");
		assertThat(observed.push(request -> response).send(null)).isSameAs(response);
		assertThatThrownBy(() -> observed.push(request -> { throw failure; }).send(null)).isSameAs(failure);
		verify(observation).cleanupSucceeded();
	}
	@Test
	void pushUsesClosedOutcomesAndNeverExportsProviderReason() {
		var observation = mock(ExtractionJobRuntimeObservation.class);
		var observed = new ObservedExtractionJobRuntime(observation);
		int[] statuses = {200, 403, 410, 400, 429, 503, 418};
		PushOutcome[] outcomes = {PushOutcome.ACCEPTED, PushOutcome.CREDENTIAL_REJECTED,
				PushOutcome.DEVICE_INVALID, PushOutcome.DEVICE_INVALID, PushOutcome.RATE_LIMITED,
				PushOutcome.SERVER_ERROR, PushOutcome.OTHER_REJECTED};
		for (int i = 0; i < statuses.length; i++) {
			reset(observation);
			var response = new ExtractionPushGateway.Response(statuses[i], statuses[i] == 400 ? "BadDeviceToken" : "private");
			assertThat(observed.push(request -> response).send(null)).isSameAs(response);
			verify(observation).pushed(outcomes[i]);
		}
	}
}
