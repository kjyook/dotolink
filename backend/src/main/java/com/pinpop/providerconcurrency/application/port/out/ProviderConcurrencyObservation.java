package com.pinpop.providerconcurrency.application.port.out;

import java.util.Objects;
import java.util.Set;

public record ProviderConcurrencyObservation(
		String metricName,
		String route,
		String stage,
		String outcome,
		String reason,
		String state,
		long value,
		Long durationNanos) {

	private static final Set<String> METRICS = Set.of(
			"pinpop.provider.concurrency.admission.wait",
			"pinpop.provider.concurrency.admission.depth",
			"pinpop.provider.concurrency.admission.active",
			"pinpop.provider.concurrency.admission.rejected",
			"pinpop.provider.concurrency.stage.wait",
			"pinpop.provider.concurrency.stage.execution",
			"pinpop.provider.concurrency.stage.terminal",
			"pinpop.provider.concurrency.stage.inflight",
			"pinpop.provider.concurrency.request.calls",
			"pinpop.provider.concurrency.task.pending",
			"pinpop.provider.concurrency.task.logical.lanes",
			"pinpop.provider.concurrency.task.submitted",
			"pinpop.provider.concurrency.task.live",
			"pinpop.provider.concurrency.task.runnable",
			"pinpop.provider.concurrency.cancellation.removed",
			"pinpop.provider.concurrency.cleanup.terminal",
			"pinpop.provider.concurrency.residual.waiters",
			"pinpop.provider.concurrency.residual.permits",
			"pinpop.provider.concurrency.residual.tasks",
			"pinpop.provider.concurrency.residual.logical",
			"pinpop.provider.concurrency.residual.dispatcher.workers");
	private static final Set<String> ROUTES = Set.of(
			"PREVIEW", "PLACE_RESOLUTION", "MANUAL_PLACE_SEARCH", "MAP_PLACE_SEARCH", "WALKING_ROUTE", "PLACE_ENRICHMENT", "RECOMMENDATION", "DAY_RECOMMENDATION", "RECOMMENDATION_EMBEDDING", "PET_INTERPRETATION");
	private static final Set<String> STAGES = Set.of(
			"ADMISSION", "APIFY", "CLEANUP", "GEMINI", "KAKAO", "TAVILY", "NAVER_LOCAL", "NAVER_GEOCODE", "NAVER_SERP_DISCOVERY", "NAVER_DIRECT_HTTP", "TERMINAL");
	private static final Set<String> OUTCOMES = Set.of(
			"GRANTED", "REJECTED", "DEADLINE_EXPIRED", "CANCELLED", "SHUTDOWN",
			"SUCCEEDED", "FAILED", "TIMED_OUT", "RATE_LIMITED", "PARTIAL");
	private static final Set<String> REASONS = Set.of(
			"NONE", "CONCURRENCY_LIMITED", "REQUEST_DEADLINE_EXCEEDED",
			"REQUEST_CANCELLED", "EXECUTOR_SHUTDOWN", "PROVIDER_TERMINAL",
			"CLEANUP_FAILED", "CLEANUP_UNCONFIRMED");
	private static final Set<String> STATES = Set.of(
			"QUEUED", "ACQUIRED", "DISPATCHED", "COMPLETED", "RELEASED",
			"REMOVED", "DRAINED");
	private static final Set<String> DURATION_METRICS = Set.of(
			"pinpop.provider.concurrency.admission.wait",
			"pinpop.provider.concurrency.stage.wait",
			"pinpop.provider.concurrency.stage.execution",
			"pinpop.provider.concurrency.stage.terminal");

	public ProviderConcurrencyObservation {
		requireMember(metricName, METRICS, "metricName");
		requireMember(route, ROUTES, "route");
		requireMember(stage, STAGES, "stage");
		requireMember(outcome, OUTCOMES, "outcome");
		requireMember(reason, REASONS, "reason");
		requireMember(state, STATES, "state");
		if (value < 0) {
			throw new IllegalArgumentException("observation value must be nonnegative");
		}
		boolean durationMetric = DURATION_METRICS.contains(metricName);
		if (durationMetric != (durationNanos != null)) {
			throw new IllegalArgumentException("duration presence does not match metric contract");
		}
		if (durationNanos != null && durationNanos < 0) {
			throw new IllegalArgumentException("duration must be nonnegative");
		}
	}

	private static void requireMember(String value, Set<String> allowed, String field) {
		Objects.requireNonNull(value, field);
		if (!allowed.contains(value)) {
			throw new IllegalArgumentException("unknown observation " + field);
		}
	}
}
