package com.pinpop.modelinference.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ModelInferenceReadinessTest {

	@Test
	void readyCarriesTheApprovedSessionSnapshot() {
		ModelInferenceSession session = PortContractFixtures.session();

		assertThat(new ModelInferenceReadiness.Ready(session).session()).isSameAs(session);
		assertThatThrownBy(() -> new ModelInferenceReadiness.Ready(null))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("session");
	}

	@Test
	void notReadyRequiresAClosedReason() {
		assertThat(new ModelInferenceReadiness.NotReady(
				ModelInferenceReadiness.NotReady.Reason.DISABLED).reason())
			.isEqualTo(ModelInferenceReadiness.NotReady.Reason.DISABLED);
		assertThatThrownBy(() -> new ModelInferenceReadiness.NotReady(null))
			.isInstanceOf(NullPointerException.class)
			.hasMessageContaining("reason");
	}
}
