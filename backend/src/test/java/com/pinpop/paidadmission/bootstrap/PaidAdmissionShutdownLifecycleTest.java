package com.pinpop.paidadmission.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import org.junit.jupiter.api.Test;

class PaidAdmissionShutdownLifecycleTest {
	@Test
	void highestPhaseStopClosesAdmissionBeforeCompletingTheLifecycleCallback() {
		SyncExtractionAdmission admission = mock(SyncExtractionAdmission.class);
		PaidAdmissionShutdownLifecycle lifecycle = new PaidAdmissionShutdownLifecycle(admission);
		var callback = mock(Runnable.class);

		assertThat(lifecycle.getPhase()).isEqualTo(Integer.MAX_VALUE);
		assertThat(lifecycle.isRunning()).isTrue();
		lifecycle.stop(callback);

		verify(admission).beginShutdown();
		verify(callback).run();
		assertThat(lifecycle.isRunning()).isFalse();
	}
}
