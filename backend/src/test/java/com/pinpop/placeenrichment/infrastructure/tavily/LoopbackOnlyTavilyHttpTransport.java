package com.pinpop.placeenrichment.infrastructure.tavily;

import java.io.IOException;
import java.net.http.HttpRequest;

/** Test sentinel proving an accidental non-loopback adapter destination cannot reach a delegate. */
final class LoopbackOnlyTavilyHttpTransport implements TavilyHttpTransport {

	private final TavilyHttpTransport delegate;

	LoopbackOnlyTavilyHttpTransport(TavilyHttpTransport delegate) {
		this.delegate = delegate;
	}

	@Override
	public TavilyBoundedResponse send(HttpRequest request, int successBodyCapBytes)
			throws IOException, InterruptedException, TavilyResponseTooLargeException,
			TavilyTransportProtocolException {
		if (!"http".equals(request.uri().getScheme())
				|| !"127.0.0.1".equals(request.uri().getHost())) {
			throw new AssertionError("test transport blocked a non-loopback Tavily request");
		}
		return this.delegate.send(request, successBodyCapBytes);
	}
}
