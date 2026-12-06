package com.pinpop.extraction.infrastructure.apify;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * The single outbound seam of this adapter.
 *
 * <p>An implementation must deliver at most {@code capBytes} of response body and must finish
 * within the request's own timeout — headers <em>and</em> body. Returning as soon as the headers
 * arrive would leave the body read unbounded, letting a slow or stalled provider outlast the
 * acquisition and cleanup deadlines while holding the provider-phase lease.
 */
@FunctionalInterface
public interface ApifyHttpTransport {

    /** Carries the owning stage's original deadline across admission without resetting it. */
    default BoundedResponse send(HttpRequest request, int capBytes, long deadlineNanos,
            LongSupplier clock, ApifyTransportObservation observation)
            throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
        long remaining = deadlineNanos - clock.getAsLong();
        if (remaining <= 0) throw new HttpTimeoutException("Apify stage deadline elapsed before send");
        long perCall = request.timeout().orElseThrow(() -> new IOException("Apify request timeout missing")).toNanos();
        HttpRequest bounded = HttpRequest.newBuilder(request, (name, value) -> true)
                .timeout(Duration.ofNanos(Math.min(perCall, remaining))).build();
        return send(bounded, capBytes, observation);
    }

	/**
	 * @param capBytes the approved cap for this endpoint; a body exceeding it must abort the
	 * exchange rather than be buffered and measured afterwards
	 * @throws ResponseTooLargeException if the declared or streamed body exceeds {@code capBytes}
	 * @throws ApifyProtocolException if the response framing itself is unusable
	 * @throws java.net.http.HttpTimeoutException if the exchange does not complete in time
	 */
    /** Compatibility default for existing transport lambdas; JDK overrides header-time capture. */
    default BoundedResponse send(HttpRequest request, int capBytes, ApifyTransportObservation observation)
            throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
        var capture = ApifyTransportObservation.safe(observation);
        capture.invoked();
        BoundedResponse response = send(request, capBytes);
        capture.headers(response.statusCode());
        return response;
    }

	BoundedResponse send(HttpRequest request, int capBytes)
			throws IOException, InterruptedException, ResponseTooLargeException,
			ApifyProtocolException;
}
