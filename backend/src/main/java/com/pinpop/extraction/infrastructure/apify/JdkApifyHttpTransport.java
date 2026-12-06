package com.pinpop.extraction.infrastructure.apify;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * JDK {@link HttpClient} transport that bounds the whole exchange.
 *
 * <p>{@code HttpClient.send} with a streaming body handler returns as soon as the response headers
 * arrive, and the request timeout does not extend to reading the body afterwards — a provider that
 * answers promptly and then trickles or stalls the body would run past every deadline this adapter
 * sets. So the exchange is driven asynchronously with a {@link BoundedBodySubscriber}: the future
 * completes only once the body is complete, and the request timeout is applied to that future,
 * cancelling the exchange when it expires.
 */
public final class JdkApifyHttpTransport implements ApifyHttpTransport {

    /** Only thrown before sendAsync is invoked; ordinary interruption remains ambiguous. */
    static final class BeforeSubmissionInterruptedException extends InterruptedException { }

	private static final Duration FALLBACK_TIMEOUT = Duration.ofSeconds(3);

	private final HttpClient httpClient;

	public JdkApifyHttpTransport(HttpClient httpClient) {
		this.httpClient = httpClient;
	}

	@Override
	public BoundedResponse send(HttpRequest request, int capBytes)
			throws IOException, InterruptedException, ResponseTooLargeException,
			ApifyProtocolException {
        return send(request, capBytes, ApifyTransportObservation.NONE);
    }

    @Override
    public BoundedResponse send(HttpRequest request, int capBytes, ApifyTransportObservation observation)
            throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
        var capture = ApifyTransportObservation.safe(observation);
        capture.invoked();
        if (capture != ApifyTransportObservation.NONE) {
            try { capture.connectTimeout(this.httpClient.connectTimeout().orElse(null)); }
            catch (RuntimeException ignored) { /* Unknown configuration; same transport behavior. */ }
        }
        if (Thread.currentThread().isInterrupted()) throw new BeforeSubmissionInterruptedException();
		CompletableFuture<HttpResponse<byte[]>> exchange = this.httpClient
			.sendAsync(request, responseInfo -> {
                    capture.headers(responseInfo.statusCode());
                    return bodySubscriber(responseInfo, capBytes);
                });
		Duration timeout = request.timeout().orElse(FALLBACK_TIMEOUT);
		try {
			HttpResponse<byte[]> response = exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
			return new BoundedResponse(response.statusCode(), response.body());
		}
		catch (TimeoutException exception) {
			exchange.cancel(true);
			throw new HttpTimeoutException("Apify exchange exceeded the request timeout");
		}
		catch (InterruptedException exception) {
			exchange.cancel(true);
			throw exception;
		}
		catch (ExecutionException exception) {
			exchange.cancel(true);
			throw asCheckedFailure(exception.getCause());
		}
	}

	private static HttpResponse.BodySubscriber<byte[]> bodySubscriber(
			HttpResponse.ResponseInfo responseInfo, int capBytes) {
		OptionalLong declaredLength;
		try {
			declaredLength = responseInfo.headers().firstValueAsLong("Content-Length");
		}
		catch (NumberFormatException exception) {
			return BoundedBodySubscriber.rejecting(new ApifyProtocolException());
		}
		if (declaredLength.isPresent() && declaredLength.getAsLong() < 0) {
			return BoundedBodySubscriber.rejecting(new ApifyProtocolException());
		}
		if (declaredLength.isPresent() && declaredLength.getAsLong() > capBytes) {
			// Reject on the declared length so an oversized body is never streamed at all.
			return BoundedBodySubscriber.rejecting(new ResponseTooLargeException());
		}
		return new BoundedBodySubscriber(capBytes);
	}

	/**
	 * Restores the original failure. The body subscriber reports the adapter's own cap and framing
	 * failures through the exchange future, so they must surface as themselves rather than as a
	 * generic execution failure.
	 */
	private static IOException asCheckedFailure(Throwable cause)
			throws ResponseTooLargeException, ApifyProtocolException {
		if (cause instanceof ResponseTooLargeException tooLarge) {
			throw tooLarge;
		}
		if (cause instanceof ApifyProtocolException framingFailure) {
			throw framingFailure;
		}
		if (cause instanceof CompletionException completion && completion.getCause() != null) {
			return asCheckedFailure(completion.getCause());
		}
		if (cause instanceof UncheckedIOException unchecked) {
			return unchecked.getCause();
		}
		if (cause instanceof IOException failure) {
			return failure;
		}
		return new UnclassifiedTransportException();
	}
}
