package com.pinpop.modelinference.infrastructure.gemini;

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

/** JDK transport that applies the request deadline to headers and the full bounded body. */
public final class JdkGeminiHttpTransport implements GeminiHttpTransport {

	private static final Duration FALLBACK_TIMEOUT = Duration.ofSeconds(3);
	private static final Duration SHUTDOWN_GRACE = Duration.ofSeconds(5);

	private final HttpClient httpClient;

	public JdkGeminiHttpTransport(HttpClient httpClient) {
		if (httpClient == null) {
			throw new IllegalArgumentException("httpClient must be present");
		}
		this.httpClient = httpClient;
	}

	@Override
	public GeminiBoundedResponse send(HttpRequest request, int capBytes)
			throws IOException, InterruptedException, GeminiResponseTooLargeException,
			GeminiProtocolException {
        return sendObserved(request, capBytes, ignored -> {});
    }

    @Override
    public GeminiBoundedResponse sendObserved(HttpRequest request,int capBytes,
            java.util.function.Consumer<ResponseHeaders> headers)
            throws IOException, InterruptedException, GeminiResponseTooLargeException, GeminiProtocolException {
		/*
		 * Cancellation is refused before this seam is reached, so an InterruptedException from
		 * here always means an exchange that was already dispatched. A second pre-dispatch
		 * guard would make an aborted call indistinguishable from one that never happened.
		 */
		CompletableFuture<HttpResponse<byte[]>> exchange = this.httpClient
			.sendAsync(request, responseInfo -> {
                Integer retry=responseInfo.statusCode()==429
                    ?GeminiErrorDiagnostics.boundedSeconds(responseInfo.headers().allValues("Retry-After")):null;
                try { headers.accept(new ResponseHeaders(responseInfo.statusCode(),retry)); }
                catch(RuntimeException ignored) { /* Observation must not alter the body contract. */ }
                return bodySubscriber(responseInfo,capBytes);
            });
		Duration timeout = request.timeout().orElse(FALLBACK_TIMEOUT);
		try {
			HttpResponse<byte[]> response = exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
			Integer retryAfter = response.statusCode() == 429
                    ? GeminiErrorDiagnostics.boundedSeconds(response.headers().allValues("Retry-After")) : null;
            return new GeminiBoundedResponse(response.statusCode(), response.body(), retryAfter);
		}
		catch (TimeoutException exception) {
			exchange.cancel(true);
			throw new HttpTimeoutException("Gemini exchange exceeded the request timeout");
		}
		catch (InterruptedException exception) {
			exchange.cancel(true);
			throw exception;
		}
		catch (ExecutionException exception) {
			exchange.cancel(true);
			throwChecked(exception.getCause());
			throw new AssertionError("unreachable");
		}
	}

	/**
	 * A malformed or negative declared length is refused before any body is read. Both guards
	 * are unreachable through a conforming server and exist for a hostile or broken one.
	 */
	private static HttpResponse.BodySubscriber<byte[]> bodySubscriber(
			HttpResponse.ResponseInfo responseInfo, int capBytes) {
		OptionalLong declaredLength;
		try {
			declaredLength = responseInfo.headers().firstValueAsLong("Content-Length");
		}
		catch (NumberFormatException exception) {
			return GeminiBoundedBodySubscriber.rejecting(new GeminiProtocolException());
		}
		if (declaredLength.isPresent() && declaredLength.getAsLong() < 0) {
			return GeminiBoundedBodySubscriber.rejecting(new GeminiProtocolException());
		}
		if (declaredLength.isPresent() && declaredLength.getAsLong() > capBytes) {
			return GeminiBoundedBodySubscriber.rejecting(new GeminiResponseTooLargeException());
		}
		return new GeminiBoundedBodySubscriber(capBytes);
	}

	private static void throwChecked(Throwable cause)
			throws IOException, GeminiResponseTooLargeException, GeminiProtocolException {
		if (cause instanceof GeminiResponseTooLargeException tooLarge) {
			throw tooLarge;
		}
		if (cause instanceof GeminiProtocolException framing) {
			throw framing;
		}
		if (cause instanceof CompletionException completion && completion.getCause() != null) {
			throwChecked(completion.getCause());
			return;
		}
		if (cause instanceof UncheckedIOException unchecked) {
			throw unchecked.getCause();
		}
		if (cause instanceof IOException failure) {
			throw failure;
		}
		throw new IOException("unclassified Gemini transport failure");
	}

	/**
	 * Shutdown is bounded: an exchange that is still in flight must not hold the application
	 * context open past its own deadline.
	 */
	@Override
	public void close() {
		this.httpClient.shutdownNow();
		try {
			this.httpClient.awaitTermination(SHUTDOWN_GRACE);
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		}
	}
}
