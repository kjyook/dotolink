package com.pinpop.auth.application.port.out.observation;

import java.time.Duration;

import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;

/** Exhaustive many-to-one mapper; adapters cannot invent observation tag values. */
public final class AuthObservationMapper {

	private AuthObservationMapper() {
	}

	public static AuthObservation forProvider(AuthObservation observation,
			com.pinpop.auth.domain.login.OAuthProvider provider) {
		return new AuthObservation(observation.channel(), observation.stage(), observation.outcome(),
				observation.reason(), provider.wireValue(), observation.latency());
	}

	public static AuthObservation providerPolicy(ProviderPolicyResult result, Duration latency) {
		return switch (result) {
			case EXACT_KAUTH_PROOF -> observation(Channel.PROVIDER, Stage.PROVIDER_POLICY,
					Outcome.SUCCESS, Reason.NONE, latency);
			case NO_CURRENT_PROOF -> observation(Channel.PROVIDER, Stage.PROVIDER_POLICY,
					Outcome.REJECTED, Reason.POLICY_REQUIRED, latency);
			case UNAVAILABLE -> observation(Channel.PROVIDER, Stage.PROVIDER_POLICY,
					Outcome.RETRYABLE_FAILURE, Reason.PROVIDER_UNAVAILABLE, latency);
			case UNSAFE_PROTOCOL -> observation(Channel.PROVIDER, Stage.PROVIDER_POLICY,
					Outcome.RETRYABLE_FAILURE, Reason.UNEXPECTED, latency);
		};
	}

	public static AuthObservation provider(ProviderStage stage, ProviderResult result,
			Duration latency) {
		Stage observationStage = switch (stage) {
			case TOKEN -> Stage.PROVIDER_TOKEN;
			case PROFILE -> Stage.PROVIDER_PROFILE;
		};
		return switch (result) {
			case SUCCESS -> observation(Channel.PROVIDER, observationStage,
					Outcome.SUCCESS, Reason.NONE, latency);
			case UNAVAILABLE -> observation(Channel.PROVIDER, observationStage,
					Outcome.RETRYABLE_FAILURE, Reason.PROVIDER_UNAVAILABLE, latency);
			case UNSAFE_PROTOCOL -> observation(Channel.PROVIDER, observationStage,
					Outcome.TERMINAL_FAILURE, Reason.UNEXPECTED, latency);
		};
	}

	public static AuthObservation callback(Channel channel, CallbackResult result,
			Duration latency) {
		return switch (result) {
			case SUCCESS -> observation(channel, Stage.CALLBACK, Outcome.SUCCESS,
					Reason.NONE, latency);
			case POLICY_REQUIRED -> observation(channel, Stage.CALLBACK, Outcome.REJECTED,
					Reason.POLICY_REQUIRED, latency);
			case INVALID_STATE -> observation(channel, Stage.CALLBACK, Outcome.REJECTED,
					Reason.INVALID_STATE, latency);
			case INVALID_BINDING -> observation(channel, Stage.CALLBACK, Outcome.REJECTED,
					Reason.INVALID_BINDING, latency);
			case CANCELLED -> observation(channel, Stage.CALLBACK, Outcome.REJECTED,
					Reason.PROVIDER_CANCELLED, latency);
			case ACCOUNT_UNAVAILABLE_REJECTED -> observation(channel, Stage.CALLBACK,
					Outcome.REJECTED, Reason.ACCOUNT_UNAVAILABLE, latency);
			case ACCOUNT_UNAVAILABLE_RETRYABLE -> observation(channel, Stage.CALLBACK,
					Outcome.RETRYABLE_FAILURE, Reason.ACCOUNT_UNAVAILABLE, latency);
			case PROVIDER_UNAVAILABLE -> observation(channel, Stage.CALLBACK,
					Outcome.RETRYABLE_FAILURE, Reason.PROVIDER_UNAVAILABLE, latency);
			case DEPENDENCY_UNAVAILABLE -> observation(channel, Stage.CALLBACK,
					Outcome.RETRYABLE_FAILURE, Reason.DEPENDENCY_UNAVAILABLE, latency);
			case UNEXPECTED -> observation(channel, Stage.CALLBACK,
					Outcome.TERMINAL_FAILURE, Reason.UNEXPECTED, latency);
		};
	}

	public static AuthObservation policy(Channel channel, PolicyResult result,
			Duration latency) {
		return switch (result) {
			case SUCCESS -> observation(channel, Stage.POLICY, Outcome.SUCCESS,
					Reason.NONE, latency);
			case INVALID_BINDING -> observation(channel, Stage.POLICY, Outcome.REJECTED,
					Reason.INVALID_BINDING, latency);
			case INVALID_CREDENTIAL -> observation(channel, Stage.POLICY, Outcome.REJECTED,
					Reason.INVALID_CREDENTIAL, latency);
			case POLICY_STALE -> observation(channel, Stage.POLICY,
					Outcome.RETRYABLE_FAILURE, Reason.POLICY_STALE, latency);
			case ACCOUNT_UNAVAILABLE_REJECTED -> observation(channel, Stage.POLICY,
					Outcome.REJECTED, Reason.ACCOUNT_UNAVAILABLE, latency);
			case ACCOUNT_UNAVAILABLE_RETRYABLE -> observation(channel, Stage.POLICY,
					Outcome.RETRYABLE_FAILURE, Reason.ACCOUNT_UNAVAILABLE, latency);
		};
	}

	public static AuthObservation ticket(TicketResult result, Duration latency) {
		return switch (result) {
			case SUCCESS -> observation(Channel.NATIVE, Stage.TICKET_EXCHANGE,
					Outcome.SUCCESS, Reason.NONE, latency);
			case INVALID -> observation(Channel.NATIVE, Stage.TICKET_EXCHANGE,
					Outcome.REJECTED, Reason.TICKET_INVALID, latency);
			case ACCOUNT_UNAVAILABLE_REJECTED -> observation(Channel.NATIVE,
					Stage.TICKET_EXCHANGE, Outcome.REJECTED,
					Reason.ACCOUNT_UNAVAILABLE, latency);
			case ACCOUNT_UNAVAILABLE_RETRYABLE -> observation(Channel.NATIVE,
					Stage.TICKET_EXCHANGE, Outcome.RETRYABLE_FAILURE,
					Reason.ACCOUNT_UNAVAILABLE, latency);
		};
	}

	public static AuthObservation worker(WorkerResult result, Duration latency) {
		return switch (result) {
			case COMMITTED, ALREADY_PROCESSED -> observation(Channel.WORKER,
					Stage.UNLINK_WORKER, Outcome.SUCCESS, Reason.NONE, latency);
			case FUTURE_RETRY -> observation(Channel.WORKER, Stage.UNLINK_WORKER,
					Outcome.RETRYABLE_FAILURE, Reason.UNEXPECTED, latency);
			case DEPENDENCY_UNAVAILABLE -> observation(Channel.WORKER, Stage.UNLINK_WORKER,
					Outcome.RETRYABLE_FAILURE, Reason.DEPENDENCY_UNAVAILABLE, latency);
			case STALE, RETRY_EXHAUSTED -> observation(Channel.WORKER, Stage.UNLINK_WORKER,
					Outcome.TERMINAL_FAILURE, Reason.RETRY_EXHAUSTED, latency);
			case INVARIANT_FAILURE -> observation(Channel.WORKER, Stage.UNLINK_WORKER,
					Outcome.TERMINAL_FAILURE, Reason.UNEXPECTED, latency);
		};
	}

	public static AuthObservation problem(Channel channel, Stage stage, ProblemResult result,
			Duration latency) {
		return switch (result) {
			case INVALID_REQUEST -> observation(channel, stage, Outcome.REJECTED,
					Reason.INVALID_REQUEST, latency);
			case INVALID_BINDING -> observation(channel, stage, Outcome.REJECTED,
					Reason.INVALID_BINDING, latency);
			case INVALID_CREDENTIAL -> observation(channel, stage, Outcome.REJECTED,
					Reason.INVALID_CREDENTIAL, latency);
			case ACCOUNT_DISABLED -> observation(channel, stage, Outcome.REJECTED,
					Reason.ACCOUNT_UNAVAILABLE, latency);
			case ACCOUNT_DELETION_PENDING, PRE_FENCE -> observation(channel, stage,
					Outcome.RETRYABLE_FAILURE, Reason.ACCOUNT_UNAVAILABLE, latency);
			case POLICY_STALE -> observation(channel, stage, Outcome.RETRYABLE_FAILURE,
					Reason.POLICY_STALE, latency);
			case DEPENDENCY_UNAVAILABLE -> observation(channel, stage, Outcome.RETRYABLE_FAILURE,
					Reason.DEPENDENCY_UNAVAILABLE, latency);
		};
	}

	private static AuthObservation observation(Channel channel, Stage stage, Outcome outcome,
			Reason reason, Duration latency) {
		return new AuthObservation(channel, stage, outcome, reason, "kakao", latency);
	}

	public enum ProviderPolicyResult {
		EXACT_KAUTH_PROOF,
		NO_CURRENT_PROOF,
		UNAVAILABLE,
		UNSAFE_PROTOCOL
	}

	public enum ProviderStage {
		TOKEN,
		PROFILE
	}

	public enum ProviderResult {
		SUCCESS,
		UNAVAILABLE,
		UNSAFE_PROTOCOL
	}

	public enum CallbackResult {
		SUCCESS,
		POLICY_REQUIRED,
		INVALID_STATE,
		INVALID_BINDING,
		CANCELLED,
		ACCOUNT_UNAVAILABLE_REJECTED,
		ACCOUNT_UNAVAILABLE_RETRYABLE,
		PROVIDER_UNAVAILABLE,
		DEPENDENCY_UNAVAILABLE,
		UNEXPECTED
	}

	public enum PolicyResult {
		SUCCESS,
		INVALID_BINDING,
		INVALID_CREDENTIAL,
		POLICY_STALE,
		ACCOUNT_UNAVAILABLE_REJECTED,
		ACCOUNT_UNAVAILABLE_RETRYABLE
	}

	public enum TicketResult {
		SUCCESS,
		INVALID,
		ACCOUNT_UNAVAILABLE_REJECTED,
		ACCOUNT_UNAVAILABLE_RETRYABLE
	}

	public enum WorkerResult {
		COMMITTED,
		ALREADY_PROCESSED,
		STALE,
		FUTURE_RETRY,
		DEPENDENCY_UNAVAILABLE,
		RETRY_EXHAUSTED,
		INVARIANT_FAILURE
	}

	public enum ProblemResult {
		INVALID_REQUEST,
		INVALID_BINDING,
		INVALID_CREDENTIAL,
		ACCOUNT_DISABLED,
		ACCOUNT_DELETION_PENDING,
		PRE_FENCE,
		POLICY_STALE,
		DEPENDENCY_UNAVAILABLE
	}
}
