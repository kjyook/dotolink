package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.placeresolution.concurrencystudy.adapter.StudyEvent;
import org.junit.jupiter.api.Test;

class BaselineConformanceTest {

	@Test
	void actualGateAndCaptionSessionMatchTheRequiredControl() {
		var result = BaselineConformance.verify();

		assertThat(result.pass()).isTrue();
		assertThat(result.checks()).containsOnly(
				org.assertj.core.api.Assertions.entry("capacityOne", true),
				org.assertj.core.api.Assertions.entry("queueZeroFailFast", true),
				org.assertj.core.api.Assertions.entry("typedBusy", true),
				org.assertj.core.api.Assertions.entry("actualCaptionSession", true),
				org.assertj.core.api.Assertions.entry("wholePipelineLease", true),
				org.assertj.core.api.Assertions.entry("exactlyOnceRelease", true),
				org.assertj.core.api.Assertions.entry("requestLocalKakaoTwo", true));
		assertThat(result.snapshot().events()).extracting(StudyEvent::kind)
				.containsSubsequence(
						StudyEvent.Kind.OFFERED,
						StudyEvent.Kind.ADMITTED,
						StudyEvent.Kind.PROVIDER_DISPATCHED,
						StudyEvent.Kind.TASK_COMPLETED,
						StudyEvent.Kind.CLEANUP_COMPLETED,
						StudyEvent.Kind.TERMINAL_COMMITTED,
						StudyEvent.Kind.PERMIT_RELEASED);
		assertThat(result.snapshot().counters())
				.containsEntry("providerCallCount", 1L)
				.containsEntry("safetyViolationCount", 0L);
	}

	@Test
	void productionAndSimulatorAdaptersPassTheSameRunnerAndDigestContract() {
		StudyArtifacts.validateAdapterParityFixture();
	}
}
