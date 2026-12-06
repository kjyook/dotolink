package com.pinpop.extraction.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.ProviderPhaseGate;
import com.pinpop.extraction.application.port.out.ProviderPreflightResult;
import org.junit.jupiter.api.Test;

class LocalProviderPhaseGateTest {

	@Test
	void failsFastAtCapacityOneAndReleasesExactlyOnce() {
		ProviderPhaseGate gate = new LocalProviderPhaseGate();
		ProviderPhaseGate.Lease lease = gate.tryAcquire().orElseThrow();

		assertThat(gate.tryAcquire()).isEmpty();
		ProviderPreflightResult.Rejected busy = gate.busyResult();
		assertThat(busy.acquisition().status()).isEqualTo(AcquisitionStatus.BUSY);
		assertThat(busy.acquisition().reasonCode()).isEqualTo("CONCURRENCY_LIMITED");
		assertThat(busy.acquisition().retryable()).isTrue();
		assertThat(busy.cleanup().status()).isEqualTo(CleanupStatus.NOT_APPLICABLE);
		assertThat(busy.extraction().status()).isEqualTo(ExtractionStatus.NOT_STARTED);

		lease.close();
		lease.close();
		assertThat(gate.tryAcquire()).isPresent();
		assertThat(gate.tryAcquire()).isEmpty();
	}
}
