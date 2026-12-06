package com.pinpop.extraction.application.port.in;

/**
 * Echo of the validated input: platform, trailing-slash canonical URL and route fact. The raw
 * submitted URL is never reflected back.
 */
public record InputDescriptor(String platform, String normalizedUrl, InputRouteKind inputRouteKind) {

	public InputDescriptor {
		if (!PreviewContract.INPUT_PLATFORM.equals(platform)) {
			throw new IllegalArgumentException("input platform must be " + PreviewContract.INPUT_PLATFORM);
		}
		if (inputRouteKind == null) {
			throw new IllegalArgumentException("inputRouteKind must be present");
		}
		if (!(InstagramUrlValidation.validate(normalizedUrl) instanceof InstagramUrlValidation.Valid valid)
				|| !valid.url().normalizedUrl().equals(normalizedUrl)) {
			throw new IllegalArgumentException("normalizedUrl must be a trailing-slash canonical Instagram URL");
		}
		if (valid.url().inputRouteKind() != inputRouteKind) {
			throw new IllegalArgumentException("inputRouteKind must match the normalizedUrl route spelling");
		}
	}
}
