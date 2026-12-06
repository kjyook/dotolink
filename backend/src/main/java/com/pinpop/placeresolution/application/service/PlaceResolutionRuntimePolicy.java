package com.pinpop.placeresolution.application.service;

/**
 * Secret-free local admission snapshot supplied by the later bootstrap work.
 *
 * <p>The actual Kakao key remains inside its infrastructure adapter. Application only needs to
 * know whether an enabled adapter has a valid server-side credential before it acquires a caption.
 */
public record PlaceResolutionRuntimePolicy(
		boolean resolutionEnabled,
		boolean kakaoEnabled,
		boolean kakaoConfigured,
		boolean sourceContextCacheEnabled,
		boolean sourceContextCacheReady) {

	public PlaceResolutionRuntimePolicy(
			boolean resolutionEnabled,
			boolean kakaoEnabled,
			boolean kakaoConfigured) {
		this(resolutionEnabled, kakaoEnabled, kakaoConfigured, false, false);
	}
}
