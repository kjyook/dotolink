package com.pinpop.extraction.infrastructure.apify;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.pinpop.extraction.infrastructure.apify.ApifyConfiguration;
import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.PreviewContract;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail.CleanupDisposition;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail.CleanupReason;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail.Flag;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.CleanupTarget;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ComparisonResult;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.LatencyBucket;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.Outcome;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.PricingCategory;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.RestartZeroCheck;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.Stage;
import com.pinpop.extraction.infrastructure.observability.ProviderObservationSink;

/**
 * Request-scoped counters and sanitized provider facts, and the only place that emits them.
 *
 * <p>Acquisition and cleanup control calls are counted separately on purpose: an abort or a cleanup
 * poll is a cleanup cost and must not inflate the acquisition stage's call count. The aggregate
 * {@link ApifyCallSummary} still reports their sum as the run-control total.
 *
 * <p>Nothing recorded here may identify content: no URL, shortcode, caption, credential, or
 * provider run/storage identifier ever reaches an observation.
 */
final class RequestTelemetry {

	private final long startedNanos;
    private final CreateRequestDiagnostics createDetail;
    private int cleanupControlInvocations;
    private int cleanupDeleteInvocations;
    private boolean cleanupCountsSaturated;
	private java.math.BigDecimal lastUsageUsd;
	private boolean createdRun;
	private boolean terminalRun;
	private boolean usageSettled;

	private int runCreateCalls;
	private int acquisitionControlCalls;
	private int cleanupControlCalls;
	private int datasetCalls;
	private int cleanupDeleteCalls;

	private RunFacts acquisitionRunFacts = RunFacts.notEvaluated();
	private RunFacts cleanupRunFacts;
	private ProviderObservation.ProviderErrorDiagnostic providerError =
			ProviderObservation.ProviderErrorDiagnostic.notEvaluated();

	private final EnumMap<CleanupTarget, CleanupRecord> cleanupRecords =
			new EnumMap<>(CleanupTarget.class);

	RequestTelemetry(long startedNanos) {
		this(startedNanos, System::nanoTime);
	}

    RequestTelemetry(long startedNanos, java.util.function.LongSupplier clock) {
        this.startedNanos = startedNanos;
        this.createDetail = new CreateRequestDiagnostics(clock);
    }

    CreateRequestDiagnostics createDetail() { return this.createDetail; }

    ApifyTransportObservation cleanupObserver(boolean delete) {
        // Each HTTP send has one observer: transport and caller callbacks cannot double count it.
        return new ApifyTransportObservation() {
            private boolean counted;
            @Override public synchronized void invoked() {
                if (counted) return;
                counted = true;
                if (delete) {
                    if (cleanupDeleteInvocations < 1000) cleanupDeleteInvocations++;
                    else cleanupCountsSaturated = true;
                } else {
                    if (cleanupControlInvocations < 1000) cleanupControlInvocations++;
                    else cleanupCountsSaturated = true;
                }
            }
        };
    }

    void emitDetails(ProviderObservationSink sink, boolean runIdKnown, CleanupOutcome cleanup) {
        // Independent boundaries: a failed acquisition/detail logger cannot suppress the other.
        try { sink.recordCreateDetail(this.createDetail.snapshot()); }
        catch (RuntimeException ignored) { /* Diagnostics do not control provider results. */ }
        try {
            var status = cleanup == null ? null : cleanup.status();
            var reason = CleanupReason
                    .from(cleanup == null ? null : cleanup.reasonCode());
            boolean attempted = cleanupControlInvocations + cleanupDeleteInvocations > 0;
            CleanupDisposition disposition;
            if (attempted) {
                if (status == CleanupStatus.SUCCEEDED) disposition = CleanupDisposition.ATTEMPTED_SUCCEEDED;
                else if (status == CleanupStatus.FAILED && reason == CleanupReason.PROVIDER_CLEANUP_FAILED)
                    disposition = CleanupDisposition.ATTEMPTED_FAILED;
                else disposition = CleanupDisposition.ATTEMPTED_UNCONFIRMED;
            } else if (status == CleanupStatus.NOT_APPLICABLE) {
                disposition = CleanupDisposition.NOT_APPLICABLE;
            } else if (!runIdKnown && status != null) {
                disposition = CleanupDisposition.NOT_ATTEMPTED_NO_RUN_ID;
            } else disposition = CleanupDisposition.NOT_ATTEMPTED_UNCONFIRMED;
            sink.recordCleanupDetail(new ProviderExecutionDetail.Cleanup(
                    disposition, status, reason, cleanupControlInvocations, cleanupDeleteInvocations,
                    cleanupCountsSaturated ? Flag.YES
                            : Flag.NO));
        } catch (RuntimeException ignored) { /* Diagnostics do not control provider results. */ }
    }

	long startedNanos() {
		return this.startedNanos;
	}

	void countRunCreate() {
		this.runCreateCalls++;
	}

	void countAcquisitionControl() {
		this.acquisitionControlCalls++;
	}

	void countCleanupControl() {
		this.cleanupControlCalls++;
	}

	void countDataset() {
		this.datasetCalls++;
	}

	void countCleanupDelete() {
		this.cleanupDeleteCalls++;
	}

	int cleanupControlCalls() {
		return this.cleanupControlCalls;
	}

	int cleanupDeleteCalls() {
		return this.cleanupDeleteCalls;
	}

	void observeAcquisitionRun(RunSnapshot run, ApifyConfiguration configuration) {
		this.acquisitionRunFacts = RunFacts.of(run, configuration);
		observeUsage(run);
	}

	void observeCleanupRun(RunSnapshot run, ApifyConfiguration configuration) {
		this.cleanupRunFacts = RunFacts.of(run, configuration);
		observeUsage(run);
	}

	private void observeUsage(RunSnapshot run) {
		createdRun = true;
		terminalRun |= run.isTerminal();
		if (run.usageTotalUsd() != null) lastUsageUsd = run.usageTotalUsd();
	}

	void settleUsage(com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver observer) {
		settleUsage(observer, true);
	}

	void settleUsage(com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver observer, boolean costVerified) {
		if (runCreateCalls == 0 || usageSettled) return;
		usageSettled = true;
		observer.open("actor_run", "none").usage(createdRun ? Map.of("run", java.math.BigDecimal.ONE) : Map.of(),
				costVerified && createdRun && terminalRun && lastUsageUsd != null, null, costVerified ? lastUsageUsd : null);
	}

	void observeProviderError(ProviderObservation.ProviderErrorDiagnostic diagnostic) {
		this.providerError = java.util.Objects.requireNonNull(diagnostic, "diagnostic");
	}

	void recordCleanupTarget(CleanupTarget target, boolean succeeded, int providerCallCount) {
		this.cleanupRecords.put(target, new CleanupRecord(succeeded, providerCallCount));
	}

	ApifyCallSummary callSummary() {
		return new ApifyCallSummary(
				this.runCreateCalls,
				this.acquisitionControlCalls + this.cleanupControlCalls,
				this.datasetCalls,
				this.cleanupDeleteCalls);
	}

	/**
	 * Emits one acquisition observation plus one observation per attempted cleanup target.
	 *
	 * <p>Observability must never change a provider outcome, so any sink failure is contained here.
	 */
	void emit(
			ProviderObservationSink sink,
			String requestId,
			NormalizedInstagramUrl target,
			ApifyConfiguration configuration,
			AcquisitionOutcome acquisition,
			CleanupOutcome cleanup,
			long finishedNanos) {
		LatencyBucket totalLatency = latencyBucket(Math.max(0, finishedNanos - this.startedNanos));
		try {
			sink.record(acquisitionObservation(
					requestId, target.inputRouteKind(), configuration, acquisition, totalLatency));
			if (cleanup.status() != CleanupStatus.NOT_APPLICABLE && this.cleanupRecords.isEmpty()) {
				recordCleanupTarget(CleanupTarget.TERMINAL_CONFIRMATION, false, 0);
			}
			for (Map.Entry<CleanupTarget, CleanupRecord> entry : this.cleanupRecords.entrySet()) {
				sink.record(cleanupObservation(
						requestId,
						target.inputRouteKind(),
						configuration,
						cleanup,
						entry.getKey(),
						entry.getValue(),
						totalLatency));
			}
		}
		catch (RuntimeException ignored) {
			// Observability must never alter provider stage outcomes.
		}
	}

	private ProviderObservation acquisitionObservation(
			String requestId,
			InputRouteKind routeKind,
			ApifyConfiguration configuration,
			AcquisitionOutcome acquisition,
			LatencyBucket latencyBucket) {
		return new ProviderObservation(
				requestId,
				routeKind,
				Stage.ACQUISITION,
				acquisitionOutcome(acquisition),
				acquisition.reasonCode(),
				this.runCreateCalls + this.acquisitionControlCalls + this.datasetCalls,
				latencyBucket,
				configuration.providerBuild(),
				this.acquisitionRunFacts.returnedProviderVersion(),
				this.acquisitionRunFacts.configuredReturnedCap(),
				this.acquisitionRunFacts.pricingCategory(),
				this.acquisitionRunFacts.restartZeroCheck(),
				null,
				null,
				false, this.providerError);
	}

	private ProviderObservation cleanupObservation(
			String requestId,
			InputRouteKind routeKind,
			ApifyConfiguration configuration,
			CleanupOutcome cleanup,
			CleanupTarget target,
			CleanupRecord record,
			LatencyBucket latencyBucket) {
		RunFacts facts = this.cleanupRunFacts == null ? this.acquisitionRunFacts : this.cleanupRunFacts;
		return new ProviderObservation(
				requestId,
				routeKind,
				Stage.CLEANUP,
				record.succeeded() ? Outcome.SUCCEEDED : Outcome.FAILED,
				record.succeeded() ? null : cleanup.reasonCode(),
				record.providerCallCount(),
				latencyBucket,
				configuration.providerBuild(),
				facts.returnedProviderVersion(),
				facts.configuredReturnedCap(),
				facts.pricingCategory(),
				facts.restartZeroCheck(),
				null,
				target,
				false);
	}

	private static Outcome acquisitionOutcome(AcquisitionOutcome acquisition) {
		return switch (acquisition.status()) {
			case SUCCEEDED -> Outcome.SUCCEEDED;
			case TIMED_OUT -> Outcome.TIMED_OUT;
			case RATE_LIMITED -> Outcome.RATE_LIMITED;
			case BUSY -> Outcome.REJECTED;
			default -> Outcome.FAILED;
		};
	}

	private static LatencyBucket latencyBucket(long nanos) {
		if (nanos < TimeUnit.MILLISECONDS.toNanos(100)) {
			return LatencyBucket.LT_100_MS;
		}
		if (nanos < TimeUnit.SECONDS.toNanos(1)) {
			return LatencyBucket.LT_1_S;
		}
		if (nanos < TimeUnit.SECONDS.toNanos(5)) {
			return LatencyBucket.LT_5_S;
		}
		if (nanos < TimeUnit.SECONDS.toNanos(20)) {
			return LatencyBucket.LT_20_S;
		}
		return LatencyBucket.GTE_20_S;
	}

	/** Low-cardinality provider facts learned from one run response. */
	private record RunFacts(
			String returnedProviderVersion,
			ComparisonResult configuredReturnedCap,
			PricingCategory pricingCategory,
			RestartZeroCheck restartZeroCheck) {

		static RunFacts notEvaluated() {
			return new RunFacts(
					null,
					ComparisonResult.NOT_EVALUATED,
					PricingCategory.NOT_EVALUATED,
					RestartZeroCheck.NOT_EVALUATED);
		}

		static RunFacts of(RunSnapshot run, ApifyConfiguration configuration) {
			return new RunFacts(
					numericBuildOrNull(run.buildNumber()),
					capComparison(run, configuration),
					run.pricingCategory(),
					restartZeroCheck(run));
		}

		private static String numericBuildOrNull(String buildNumber) {
			return buildNumber != null
					&& PreviewContract.NUMERIC_BUILD_PATTERN.matcher(buildNumber).matches()
							? buildNumber
							: null;
		}

		private static ComparisonResult capComparison(
				RunSnapshot run, ApifyConfiguration configuration) {
			if (run.maxTotalChargeUsd() == null) {
				return ComparisonResult.UNAVAILABLE;
			}
			return run.maxTotalChargeUsd().compareTo(configuration.maxTotalChargeUsd()) == 0
					? ComparisonResult.MATCH
					: ComparisonResult.MISMATCH;
		}

		private static RestartZeroCheck restartZeroCheck(RunSnapshot run) {
			if (!run.hasCompleteRestartStats()) {
				return RestartZeroCheck.UNAVAILABLE;
			}
			return run.hasNonzeroRuntimeRestart() ? RestartZeroCheck.NONZERO : RestartZeroCheck.ZERO;
		}
	}

	private record CleanupRecord(boolean succeeded, int providerCallCount) {
	}
}
