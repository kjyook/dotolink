package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase;
import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.SubjectLookup;

import org.junit.jupiter.api.Test;

class ObservedUnlinkEventProcessorTest {

	@Test
	void canonicalFutureIsRetryableUntilOnlyAttemptThreeExhausts() {
		List<AuthObservation> recorded = new ArrayList<>();
		ObservedUnlinkEventProcessor retryable = new ObservedUnlinkEventProcessor(
				event -> ProcessUnlinkEventUseCase.Outcome.FUTURE_RETRY, recorded::add);

		retryable.process(event(2));
		retryable.process(event(3));

		assertTuple(recorded.get(0), Outcome.RETRYABLE_FAILURE, Reason.UNEXPECTED);
		assertTuple(recorded.get(1), Outcome.TERMINAL_FAILURE, Reason.RETRY_EXHAUSTED);
	}

	@Test
	void staleDeliveryIsTerminalAndMutationFreeAckObservation() {
		List<AuthObservation> recorded = new ArrayList<>();
		ObservedUnlinkEventProcessor processor = new ObservedUnlinkEventProcessor(
				event -> ProcessUnlinkEventUseCase.Outcome.STALE_ACK, recorded::add);

		assertThat(processor.process(event(0)))
				.isEqualTo(ProcessUnlinkEventUseCase.Outcome.STALE_ACK);
		assertTuple(recorded.getFirst(), Outcome.TERMINAL_FAILURE, Reason.RETRY_EXHAUSTED);
	}

	@Test
	void dependencyFailureRemainsRetryableAndIsRethrownForNack() {
		List<AuthObservation> recorded = new ArrayList<>();
		ObservedUnlinkEventProcessor processor = new ObservedUnlinkEventProcessor(event -> {
			throw new IllegalStateException("database unavailable");
		}, recorded::add);

		assertThatThrownBy(() -> processor.process(event(0)))
				.isInstanceOf(IllegalStateException.class);
		assertTuple(recorded.getFirst(), Outcome.RETRYABLE_FAILURE,
				Reason.DEPENDENCY_UNAVAILABLE);
	}

	private static UnlinkEvent event(int attempt) {
		return new UnlinkEvent(UUID.randomUUID(), attempt,
				new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]),
				Instant.parse("2026-08-20T00:00:00Z"), UnlinkReferrer.OTHER);
	}

	private static void assertTuple(AuthObservation observation,
			Outcome outcome, Reason reason) {
		assertThat(observation).extracting(AuthObservation::channel, AuthObservation::stage,
				AuthObservation::outcome, AuthObservation::reason)
				.containsExactly(Channel.WORKER, Stage.UNLINK_WORKER, outcome, reason);
	}
}
