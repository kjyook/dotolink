package com.pinpop.auth.architecture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper.ProviderPolicyResult;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper.WorkerResult;

import org.junit.jupiter.api.Test;

class AuthObservationContractTest {

	@Test
	void exactClosedVocabularyAndOutcomeReasonMatrixAreEnforced() {
		assertThat(Channel.values()).hasSize(4);
		assertThat(Stage.values()).hasSize(17);
		assertThat(Outcome.values()).hasSize(5);
		assertThat(Reason.values()).hasSize(21);

		Map<Outcome, Set<Reason>> allowed = new EnumMap<>(Outcome.class);
		allowed.put(Outcome.SUCCESS, EnumSet.of(Reason.NONE));
		allowed.put(Outcome.DISABLED, EnumSet.of(Reason.DISABLED));
		allowed.put(Outcome.REJECTED, EnumSet.of(
				Reason.INVALID_REQUEST, Reason.INVALID_STATE, Reason.INVALID_BINDING,
				Reason.INVALID_CREDENTIAL, Reason.CREDENTIAL_CONFLICT, Reason.CSRF_INVALID,
				Reason.POLICY_REQUIRED, Reason.ACCOUNT_UNAVAILABLE, Reason.SESSION_UNAVAILABLE,
				Reason.TICKET_INVALID, Reason.PROVIDER_CANCELLED, Reason.FORBIDDEN));
		allowed.put(Outcome.RETRYABLE_FAILURE, EnumSet.of(
				Reason.CSRF_INVALID, Reason.RATE_LIMITED, Reason.POLICY_STALE,
				Reason.ACCOUNT_UNAVAILABLE, Reason.SESSION_UNAVAILABLE, Reason.REFRESH_CONFLICT,
				Reason.PROVIDER_UNAVAILABLE, Reason.DEPENDENCY_UNAVAILABLE, Reason.UNEXPECTED));
		allowed.put(Outcome.TERMINAL_FAILURE, EnumSet.of(
				Reason.INVALID_REQUEST, Reason.INVALID_STATE, Reason.INVALID_BINDING,
				Reason.INVALID_CREDENTIAL, Reason.ACCOUNT_UNAVAILABLE,
				Reason.SESSION_UNAVAILABLE, Reason.REFRESH_CONFLICT, Reason.TICKET_INVALID,
				Reason.PROVIDER_UNAVAILABLE, Reason.DEPENDENCY_UNAVAILABLE,
				Reason.RETRY_EXHAUSTED, Reason.UNEXPECTED));

		for (Outcome outcome : Outcome.values()) {
			for (Reason reason : Reason.values()) {
				if (allowed.get(outcome).contains(reason)) {
					assertThatCode(() -> new AuthObservation(Channel.WEB, Stage.CALLBACK,
							outcome, reason, "kakao", Duration.ZERO)).doesNotThrowAnyException();
				}
				else {
					assertThatThrownBy(() -> new AuthObservation(Channel.WEB, Stage.CALLBACK,
							outcome, reason, "kakao", Duration.ZERO))
						.isInstanceOf(IllegalArgumentException.class);
				}
			}
		}
	}

	@Test
	void providerAndLatencyShapeAllowOnlyKakaoAppleAndNumericLatency() {
		assertThatCode(() -> new AuthObservation(Channel.NATIVE, Stage.CALLBACK,
				Outcome.SUCCESS, Reason.NONE, "apple", Duration.ZERO)).doesNotThrowAnyException();
		for (String provider : new String[] { null, "KAKAO", "APPLE", "google", "" }) {
			assertThatThrownBy(() -> new AuthObservation(Channel.WEB, Stage.CALLBACK,
					Outcome.SUCCESS, Reason.NONE, provider, Duration.ZERO))
					.isInstanceOf(IllegalArgumentException.class);
		}
		assertThatThrownBy(() -> new AuthObservation(Channel.WEB, Stage.CALLBACK,
				Outcome.SUCCESS, Reason.NONE, "kakao", Duration.ofNanos(-1)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void stageOutcomeMatrixAndProviderPolicyMappingStayClosed() {
		Map<Stage, Set<Outcome>> allowed = new EnumMap<>(Stage.class);
		allowed.put(Stage.BOOTSTRAP,
				EnumSet.of(Outcome.SUCCESS, Outcome.RETRYABLE_FAILURE, Outcome.DISABLED));
		allowed.put(Stage.ATTEMPT, EnumSet.of(
				Outcome.SUCCESS, Outcome.REJECTED, Outcome.RETRYABLE_FAILURE, Outcome.DISABLED));
		for (Stage stage : EnumSet.range(Stage.CALLBACK, Stage.UNLINK_WEBHOOK)) {
			allowed.put(stage, EnumSet.allOf(Outcome.class));
		}
		for (Stage stage : EnumSet.of(Stage.UNLINK_WORKER, Stage.CLEANUP)) {
			allowed.put(stage, EnumSet.of(
					Outcome.SUCCESS, Outcome.RETRYABLE_FAILURE,
					Outcome.TERMINAL_FAILURE, Outcome.DISABLED));
		}

		for (Stage stage : Stage.values()) {
			for (Outcome outcome : Outcome.values()) {
				Reason compatibleReason = switch (outcome) {
					case SUCCESS -> Reason.NONE;
					case REJECTED -> Reason.INVALID_REQUEST;
					case RETRYABLE_FAILURE -> Reason.UNEXPECTED;
					case TERMINAL_FAILURE -> Reason.UNEXPECTED;
					case DISABLED -> Reason.DISABLED;
				};
				if (allowed.get(stage).contains(outcome)) {
					assertThatCode(() -> new AuthObservation(Channel.WEB, stage, outcome,
							compatibleReason, "kakao", Duration.ZERO)).doesNotThrowAnyException();
				}
				else {
					assertThatThrownBy(() -> new AuthObservation(Channel.WEB, stage, outcome,
							compatibleReason, "kakao", Duration.ZERO))
						.isInstanceOf(IllegalArgumentException.class);
				}
			}
		}

		assertThat(AuthObservationMapper.providerPolicy(
				ProviderPolicyResult.EXACT_KAUTH_PROOF, Duration.ofMillis(1)))
			.extracting(AuthObservation::channel, AuthObservation::stage,
					AuthObservation::outcome, AuthObservation::reason)
			.containsExactly(Channel.PROVIDER, Stage.PROVIDER_POLICY,
					Outcome.SUCCESS, Reason.NONE);
	}

	@Test
	void workerReplayCutoffIsTerminalWhileCommittedReceiptsRemainSuccessful() {
		assertThat(AuthObservationMapper.worker(WorkerResult.STALE, Duration.ofMillis(1)))
			.extracting(AuthObservation::channel, AuthObservation::stage,
					AuthObservation::outcome, AuthObservation::reason)
			.containsExactly(Channel.WORKER, Stage.UNLINK_WORKER,
					Outcome.TERMINAL_FAILURE, Reason.RETRY_EXHAUSTED);

		for (WorkerResult committed : EnumSet.of(
				WorkerResult.COMMITTED, WorkerResult.ALREADY_PROCESSED)) {
			assertThat(AuthObservationMapper.worker(committed, Duration.ofMillis(1)))
				.extracting(AuthObservation::outcome, AuthObservation::reason)
				.containsExactly(Outcome.SUCCESS, Reason.NONE);
		}
	}
}
