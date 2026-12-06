package com.pinpop.placeenrichment.infrastructure.tavily;

import java.net.http.HttpHeaders;

/** Final status and headers plus a body only for accepted synchronous or Research success statuses. */
public record TavilyBoundedResponse(int statusCode, HttpHeaders headers, byte[] body,
		com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.Call observation) {

	public TavilyBoundedResponse(int statusCode, HttpHeaders headers, byte[] body) {
		this(statusCode,headers,body,new com.pinpop.placeenrichment.application.port.out.research.ProviderUsageObserver.Call() { });
	}

	void complete(String outcome) { observation.result(outcome); }

	public TavilyBoundedResponse {
		if (statusCode < 100 || statusCode > 599 || headers == null || body == null) {
			throw new IllegalArgumentException("invalid Tavily response");
		}
		body = body.clone();
		if (statusCode != 200 && statusCode != 201 && statusCode != 202 && body.length != 0) {
			throw new IllegalArgumentException("rejected Tavily responses must discard their body");
		}
	}

	@Override
	public byte[] body() {
		return this.body.clone();
	}
}
