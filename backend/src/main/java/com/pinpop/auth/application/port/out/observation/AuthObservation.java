package com.pinpop.auth.application.port.out.observation;

import java.time.Duration;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** Closed low-cardinality auth observation tuple plus numeric latency. */
public record AuthObservation(
		Channel channel,
		Stage stage,
		Outcome outcome,
		Reason reason,
		String provider,
		Duration latency
) {

	private static final Map<Outcome, Set<Reason>> OUTCOME_REASONS = outcomeReasons();

	private static final Map<Stage, Set<Outcome>> STAGE_OUTCOMES = stageOutcomes();

	public AuthObservation {
		if (channel == null || stage == null || outcome == null || reason == null
				|| !("kakao".equals(provider) || "apple".equals(provider)) || latency == null || latency.isNegative()) {
			throw new IllegalArgumentException("invalid auth observation tuple");
		}
		if (!OUTCOME_REASONS.get(outcome).contains(reason)
				|| !STAGE_OUTCOMES.get(stage).contains(outcome)) {
			throw new IllegalArgumentException("incompatible auth observation tuple");
		}
	}

	public enum Channel {
		WEB,
		NATIVE,
		PROVIDER,
		WORKER
	}

	public enum Stage {
		BOOTSTRAP,
		ATTEMPT,
		CALLBACK,
		PROVIDER_TOKEN,
		PROVIDER_PROFILE,
		PROVIDER_POLICY,
		TICKET_EXCHANGE,
		SESSION_CONFIRM,
		ACCESS,
		REFRESH,
		CSRF,
		LOGOUT,
		POLICY,
		WITHDRAWAL,
		UNLINK_WEBHOOK,
		UNLINK_WORKER,
		CLEANUP
	}

	public enum Outcome {
		SUCCESS,
		REJECTED,
		RETRYABLE_FAILURE,
		TERMINAL_FAILURE,
		DISABLED
	}

	public enum Reason {
		NONE,
		DISABLED,
		INVALID_REQUEST,
		INVALID_STATE,
		INVALID_BINDING,
		INVALID_CREDENTIAL,
		CREDENTIAL_CONFLICT,
		CSRF_INVALID,
		RATE_LIMITED,
		POLICY_REQUIRED,
		POLICY_STALE,
		ACCOUNT_UNAVAILABLE,
		SESSION_UNAVAILABLE,
		REFRESH_CONFLICT,
		TICKET_INVALID,
		PROVIDER_CANCELLED,
		PROVIDER_UNAVAILABLE,
		DEPENDENCY_UNAVAILABLE,
		RETRY_EXHAUSTED,
		FORBIDDEN,
		UNEXPECTED
	}

	private static Map<Outcome, Set<Reason>> outcomeReasons() {
		Map<Outcome, Set<Reason>> values = new EnumMap<>(Outcome.class);
		values.put(Outcome.SUCCESS, EnumSet.of(Reason.NONE));
		values.put(Outcome.DISABLED, EnumSet.of(Reason.DISABLED));
		values.put(Outcome.REJECTED, EnumSet.of(
				Reason.INVALID_REQUEST, Reason.INVALID_STATE, Reason.INVALID_BINDING,
				Reason.INVALID_CREDENTIAL, Reason.CREDENTIAL_CONFLICT, Reason.CSRF_INVALID,
				Reason.POLICY_REQUIRED, Reason.ACCOUNT_UNAVAILABLE, Reason.SESSION_UNAVAILABLE,
				Reason.TICKET_INVALID, Reason.PROVIDER_CANCELLED, Reason.FORBIDDEN));
		values.put(Outcome.RETRYABLE_FAILURE, EnumSet.of(
				Reason.CSRF_INVALID, Reason.RATE_LIMITED, Reason.POLICY_STALE,
				Reason.ACCOUNT_UNAVAILABLE, Reason.SESSION_UNAVAILABLE,
				Reason.REFRESH_CONFLICT, Reason.PROVIDER_UNAVAILABLE,
				Reason.DEPENDENCY_UNAVAILABLE, Reason.UNEXPECTED));
		values.put(Outcome.TERMINAL_FAILURE, EnumSet.of(
				Reason.INVALID_REQUEST, Reason.INVALID_STATE, Reason.INVALID_BINDING,
				Reason.INVALID_CREDENTIAL, Reason.ACCOUNT_UNAVAILABLE,
				Reason.SESSION_UNAVAILABLE, Reason.REFRESH_CONFLICT, Reason.TICKET_INVALID,
				Reason.PROVIDER_UNAVAILABLE, Reason.DEPENDENCY_UNAVAILABLE,
				Reason.RETRY_EXHAUSTED, Reason.UNEXPECTED));
		return Map.copyOf(values);
	}

	private static Map<Stage, Set<Outcome>> stageOutcomes() {
		Map<Stage, Set<Outcome>> values = new EnumMap<>(Stage.class);
		values.put(Stage.BOOTSTRAP,
				EnumSet.of(Outcome.SUCCESS, Outcome.RETRYABLE_FAILURE, Outcome.DISABLED));
		values.put(Stage.ATTEMPT, EnumSet.of(
				Outcome.SUCCESS, Outcome.REJECTED, Outcome.RETRYABLE_FAILURE, Outcome.DISABLED));
		Set<Outcome> full = EnumSet.allOf(Outcome.class);
		for (Stage stage : EnumSet.of(
				Stage.CALLBACK, Stage.PROVIDER_TOKEN, Stage.PROVIDER_PROFILE,
				Stage.PROVIDER_POLICY, Stage.TICKET_EXCHANGE, Stage.SESSION_CONFIRM,
				Stage.ACCESS, Stage.REFRESH, Stage.CSRF, Stage.LOGOUT, Stage.POLICY,
				Stage.WITHDRAWAL, Stage.UNLINK_WEBHOOK)) {
			values.put(stage, full);
		}
		Set<Outcome> worker = EnumSet.of(
				Outcome.SUCCESS, Outcome.RETRYABLE_FAILURE, Outcome.TERMINAL_FAILURE,
				Outcome.DISABLED);
		values.put(Stage.UNLINK_WORKER, worker);
		values.put(Stage.CLEANUP, worker);
		return Map.copyOf(values);
	}
}
