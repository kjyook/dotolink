package com.pinpop.extraction.infrastructure.apify;

import com.pinpop.extraction.infrastructure.apify.ApifyConfiguration;
import com.pinpop.extraction.application.port.out.AcquisitionOutcome;

/**
 * The approved safety invariants every observed run must satisfy before its output may be adopted:
 * a known shape and status, exact numeric build equality, exact configured cost-cap equality, and
 * zero restart, reboot and resurrect counts.
 *
 * <p>Each check fails closed. An unavailable fact is treated exactly like a violated one.
 */
final class RunInvariants {

	/**
	 * @param requireTerminalStats whether the run is expected to be terminal, in which case absent
	 * restart statistics are themselves a shape failure rather than a not-yet-reported value
	 * @return the failure outcome, or {@code null} when every invariant holds
	 */
	static AcquisitionOutcome check(
			RunSnapshot run,
			ApifyConfiguration configuration,
			boolean requireTerminalStats) {
		if (!run.shapeValid() || !run.hasKnownStatus()) {
			return ProviderOutcomes.failed("APIFY_RESULT_SHAPE_INVALID");
		}
		if (run.buildNumber() == null) {
			return ProviderOutcomes.failed("APIFY_BUILD_UNAVAILABLE");
		}
		if (!configuration.providerBuild().equals(run.buildNumber())) {
			return ProviderOutcomes.failed("APIFY_BUILD_MISMATCH");
		}
		if (run.maxTotalChargeUsd() == null
				|| run.maxTotalChargeUsd().compareTo(configuration.maxTotalChargeUsd()) != 0) {
			return ProviderOutcomes.failed("APIFY_COST_LIMIT_UNAVAILABLE");
		}
		if (requireTerminalStats && !run.hasCompleteRestartStats()) {
			return ProviderOutcomes.failed("APIFY_RESULT_SHAPE_INVALID");
		}
		if (run.hasNonzeroRuntimeRestart()) {
			return ProviderOutcomes.failed("APIFY_RUN_FAILED");
		}
		return null;
	}

	private RunInvariants() {
	}
}
