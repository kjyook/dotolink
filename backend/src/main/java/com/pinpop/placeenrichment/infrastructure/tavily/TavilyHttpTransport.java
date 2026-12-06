package com.pinpop.placeenrichment.infrastructure.tavily;

import java.io.IOException;
import java.net.http.HttpRequest;

/** Status-before-body outbound seam: non-200 bodies must be discarded without inspection. */
@FunctionalInterface
public interface TavilyHttpTransport extends AutoCloseable {

	TavilyBoundedResponse send(HttpRequest request, int successBodyCapBytes)
			throws IOException, InterruptedException, TavilyResponseTooLargeException,
			TavilyTransportProtocolException;

	@Override
	default void close() {
		// Stateless fakes do not own a client.
	}
}
