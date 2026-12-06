package com.pinpop.modelinference.infrastructure.gemini;

import java.io.IOException;
import java.net.http.HttpRequest;

/**
 * Single outbound seam for Gemini. Implementations must bound the streamed response body at
 * {@code capBytes}, both from a declared length and while it arrives; header size stays with
 * the underlying client's own limit.
 */
@FunctionalInterface
public interface GeminiHttpTransport extends AutoCloseable {

	GeminiBoundedResponse send(HttpRequest request, int capBytes)
			throws IOException, InterruptedException, GeminiResponseTooLargeException,
			GeminiProtocolException;

    record ResponseHeaders(int statusCode, Integer retryAfterSeconds) {}
    default GeminiBoundedResponse sendObserved(HttpRequest request, int capBytes,
            java.util.function.Consumer<ResponseHeaders> headers)
            throws IOException, InterruptedException, GeminiResponseTooLargeException, GeminiProtocolException {
        var response=send(request,capBytes);
        headers.accept(new ResponseHeaders(response.statusCode(),response.retryAfterSeconds()));
        return response;
    }

	@Override
	default void close() {
		// Stateless and test transports do not need lifecycle work.
	}
}
