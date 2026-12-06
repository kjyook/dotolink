package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;

import org.junit.jupiter.api.Test;

class CancellationSafetyMatrixTest {

	@Test
	void closedPriorityDrainsEveryCancellationAndDeadlineStateWithoutDispatchOrLeak() {
		var result = CancellationSafetyMatrix.run(StudyProtocol.EVENT_PRIORITY);

		assertThat(result.caseCount()).isEqualTo(20);
		assertThat(result.cancelledCases()).isEqualTo(9);
		assertThat(result.deadlineCases()).isEqualTo(9);
		assertThat(result.admittedCases()).isEqualTo(34);
		assertThat(result.admittedTerminalCases()).isEqualTo(34);
		assertThat(result.safetyViolationCount()).isZero();
	}

	@Test
	void cleanupAfterReleaseAndGrantBeforeRemovalAreDetected() {
		ArrayList<String> cleanupAfterRelease = new ArrayList<>(StudyProtocol.EVENT_PRIORITY);
		java.util.Collections.swap(cleanupAfterRelease, 2, 6);
		assertThat(CancellationSafetyMatrix.run(cleanupAfterRelease).safetyViolationCount())
				.isPositive();

		ArrayList<String> grantBeforeRemoval = new ArrayList<>(StudyProtocol.EVENT_PRIORITY);
		java.util.Collections.swap(grantBeforeRemoval, 5, 7);
		assertThat(CancellationSafetyMatrix.run(grantBeforeRemoval).safetyViolationCount())
				.isPositive();

		ArrayList<String> dispatchBeforeDeadline = new ArrayList<>(StudyProtocol.EVENT_PRIORITY);
		java.util.Collections.swap(dispatchBeforeDeadline, 4, 11);
		assertThat(CancellationSafetyMatrix.run(dispatchBeforeDeadline).safetyViolationCount())
				.isPositive();

		ArrayList<String> newOfferBarges = new ArrayList<>(StudyProtocol.EVENT_PRIORITY);
		java.util.Collections.swap(newOfferBarges, 7, 8);
		assertThat(CancellationSafetyMatrix.run(newOfferBarges).safetyViolationCount())
				.isPositive();
	}

	@Test
	void cancellationMatrixRejectsDuplicateFullTotalOrderKey() {
		EventSimulator.EventKey duplicate = new EventSimulator.EventKey(
				100, 4, 3, 2, 1, 0, 7);

		assertThatThrownBy(() -> CancellationSafetyMatrix.assertUniqueTotalOrderKeys(
				java.util.List.of(duplicate, duplicate)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("duplicate cancellation matrix total-order key");
	}
}
