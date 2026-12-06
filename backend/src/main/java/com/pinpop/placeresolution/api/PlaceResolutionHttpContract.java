package com.pinpop.placeresolution.api;

import java.time.Duration;

import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;

/** HTTP-only limits for the place-candidate resolution endpoint. */
final class PlaceResolutionHttpContract {

	static final int REQUEST_BODY_CURRENT_CAP_BYTES = 4_096;

	static final int REQUEST_BODY_ABSOLUTE_CEILING_BYTES = 8_192;

	static final int RESPONSE_BODY_CURRENT_CAP_BYTES = 512 * 1_024;

	static final int RESPONSE_BODY_ABSOLUTE_CEILING_BYTES = 512 * 1_024;

	/**
	 * Container fail-safe only. The application-owned 120-second deadline must win first so an
	 * ordinary deadline expiry is serialized as the typed HTTP-200 TIMED_OUT result instead of
	 * racing Spring's timeout callback into an untyped 500.
	 */
	static final Duration ASYNC_COMPLETION_GRACE = Duration.ofSeconds(5);

	static final Duration ASYNC_REQUEST_TIMEOUT =
			PlaceResolutionContract.OVERALL_DEADLINE.plus(ASYNC_COMPLETION_GRACE);

	private PlaceResolutionHttpContract() {
	}
}
