package com.pinpop.extraction.application.port.out;

import java.time.Duration;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;

/** Application port for the single structured place-extraction provider call. */
@FunctionalInterface
public interface PlaceExtraction {

	/** Opaque, adapter-owned immutable state captured by the combined preflight. */
	interface Context {
	}

	/**
	 * Applies the remaining request budget at the outbound boundary. The budget is mandatory so no
	 * adapter can silently bypass the aggregate request deadline.
	 */
	PlaceExtractionResult extract(
			String requestId,
			InputRouteKind routeKind,
			String boundedCaption,
			Context context,
			Duration remainingRequestBudget,
			AdmissionLease admissionLease);
}
