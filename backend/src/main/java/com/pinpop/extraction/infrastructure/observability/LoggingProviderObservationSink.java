package com.pinpop.extraction.infrastructure.observability;

import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Rebuilds log arguments from closed metadata; never logs the observation itself. */
public final class LoggingProviderObservationSink implements ProviderObservationSink {

	private final Logger logger;

	public LoggingProviderObservationSink() {
		this(LoggerFactory.getLogger(LoggingProviderObservationSink.class));
	}

	LoggingProviderObservationSink(Logger logger) {
		this.logger = Objects.requireNonNull(logger, "logger");
	}

	@Override
	public void record(ProviderObservation observation) {
		try {
			this.logger.info(
					"pipeline provider=APIFY stage={} event=OBSERVED outcome={} reason={} calls={} latency={} target={}",
					observation.stage(), observation.outcome(), reason(observation.reasonCode()),
					Math.min(observation.providerCallCount(), 1_000), observation.latencyBucket(),
					observation.cleanupTarget());
		}
		catch (RuntimeException ignored) {
			// Even a broken sink must leave acquisition and mandatory cleanup unchanged.
		}
		if (observation.stage() == ProviderObservation.Stage.ACQUISITION) {
			try {
				this.logger.info(
						"pipeline provider=APIFY stage=ACQUISITION event=PROVIDER_ERROR outcome={} reason={} provider_error_code={} provider_error_parse={}",
						observation.outcome(), reason(observation.reasonCode()),
						observation.providerError().code(), observation.providerError().parse());
			}
			catch (RuntimeException ignored) {
				// The detail attempt is independent of the original observation attempt.
			}
		}
	}

    @Override
    public void recordCreateDetail(ProviderExecutionDetail.Create detail) {
        try {
            logger.info("pipeline provider=APIFY stage=CREATE event=CREATE_DETAIL invocation={} failure={} run_id_known={} http_status={} elapsed_ms={} elapsed_saturated={} request_timeout_ms={} connect_timeout_ms={}",
                    detail.invocation(), detail.failure(), detail.runIdKnown(), detail.httpStatus(),
                    detail.elapsedMillis(), detail.elapsedSaturated(), detail.requestTimeoutMillis(), detail.connectTimeoutMillis());
        } catch (RuntimeException ignored) { /* Detail logging cannot change provider work. */ }
    }

    @Override
    public void recordCleanupDetail(ProviderExecutionDetail.Cleanup detail) {
        try {
            logger.info("pipeline provider=APIFY stage=CLEANUP event=CLEANUP_DETAIL disposition={} outcome={} reason={} control_invocations={} delete_invocations={} counts_saturated={}",
                    detail.disposition(), detail.outcome(), detail.reason(), detail.controlInvocations(),
                    detail.deleteInvocations(), detail.countsSaturated());
        } catch (RuntimeException ignored) { /* Independent from create and legacy logging. */ }
    }

    /** The private event uses the same closed projection as ordinary telemetry. */
    public static String safeReasonCode(String code) { return reason(code).name(); }

	private static Reason reason(String code) {
		if (code == null) {
			return Reason.NONE;
		}
		try {
			return Reason.valueOf(code);
		}
		catch (IllegalArgumentException ignored) {
			return Reason.OTHER;
		}
	}

	private enum Reason {
		NONE, OTHER, INTERNAL_ERROR, CONCURRENCY_LIMITED, APIFY_BUILD_MISMATCH,
		APIFY_BUILD_UNAVAILABLE, APIFY_COST_LIMIT_UNAVAILABLE, APIFY_RESULT_EMPTY,
		APIFY_RESULT_FANOUT, APIFY_RESULT_SHAPE_INVALID, APIFY_RUN_FAILED,
		APIFY_RUN_ID_UNKNOWN, APIFY_RUN_TIMED_OUT, APIFY_RATE_LIMITED,
		SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED, SOURCE_TARGET_MISMATCH,
		PROVIDER_RESPONSE_TOO_LARGE, PROVIDER_CLEANUP_FAILED,
		PROVIDER_CLEANUP_UNCONFIRMED, UPSTREAM_UNAVAILABLE
	}
}
