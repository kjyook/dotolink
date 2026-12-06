package com.pinpop.extraction.infrastructure.apify;

import java.io.IOException;

/**
 * The exchange failed for a reason this adapter cannot attribute to the network or to the
 * provider's response.
 *
 * <p>It is an {@link IOException} so the transport contract stays narrow, but it is distinguishable
 * so the failure is not reported as a retryable upstream outage: retrying an unclassified defect
 * would bill another run without any reason to expect a different result.
 */
final class UnclassifiedTransportException extends IOException {

	private static final long serialVersionUID = 1L;

	UnclassifiedTransportException() {
		// No message and no cause: provider free text must never reach a log or a public reason.
		super();
	}

	@Override
	public synchronized Throwable fillInStackTrace() {
		return this;
	}
}
