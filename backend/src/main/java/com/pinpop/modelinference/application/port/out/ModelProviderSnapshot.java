package com.pinpop.modelinference.application.port.out;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Provider configuration resolved once by the readiness preflight and reused unchanged for the
 * invocation it approved, so a credential or endpoint change between preflight and dispatch
 * cannot alter the call. The credential never leaves this capability.
 */
public record ModelProviderSnapshot(String credential, URI baseUri, Duration requestTimeout) {

	/** Printable ASCII without space, so the credential is always placeable in a header value. */
	private static final Pattern TRANSMISSIBLE_CREDENTIAL = Pattern.compile("[\\x21-\\x7e]+");

	public static final Duration MAX_REQUEST_TIMEOUT = Duration.ofSeconds(60);

	public ModelProviderSnapshot {
		if (credential == null || !TRANSMISSIBLE_CREDENTIAL.matcher(credential).matches()) {
			throw new IllegalArgumentException("credential must be transmissible as a header value");
		}
		Objects.requireNonNull(baseUri, "baseUri");
		Objects.requireNonNull(requestTimeout, "requestTimeout");
		if (requestTimeout.isNegative() || requestTimeout.isZero()
				|| requestTimeout.compareTo(MAX_REQUEST_TIMEOUT) > 0) {
			throw new IllegalArgumentException(
					"requestTimeout must be positive and at most " + MAX_REQUEST_TIMEOUT);
		}
	}

	@Override
	public String toString() {
		return "ModelProviderSnapshot[credential=<redacted>, baseUri=" + this.baseUri
				+ ", requestTimeout=" + this.requestTimeout + "]";
	}
}
