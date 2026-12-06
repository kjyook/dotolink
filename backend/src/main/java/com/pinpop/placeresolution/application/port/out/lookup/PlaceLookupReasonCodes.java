package com.pinpop.placeresolution.application.port.out.lookup;

/** Sanitized public-contract spellings carried by lookup failures. */
public final class PlaceLookupReasonCodes {

	public static final String KAKAO_TIMED_OUT = "KAKAO_TIMED_OUT";

	public static final String KAKAO_RATE_LIMITED = "KAKAO_RATE_LIMITED";

	public static final String KAKAO_UPSTREAM_UNAVAILABLE = "KAKAO_UPSTREAM_UNAVAILABLE";

	public static final String KAKAO_PROTOCOL_ERROR = "KAKAO_PROTOCOL_ERROR";

	private PlaceLookupReasonCodes() {
	}
}
