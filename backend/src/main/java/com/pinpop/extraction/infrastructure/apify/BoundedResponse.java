package com.pinpop.extraction.infrastructure.apify;

/** A provider response whose body was already bounded to the approved cap for its endpoint. */
public record BoundedResponse(int statusCode, byte[] body,
		com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver.Call observation) {

	public BoundedResponse(int statusCode, byte[] body) {
		this(statusCode, body, new com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver.Call() { });
	}

	void complete(String outcome) { this.observation.result(outcome); }

	public boolean isSuccess() {
		return this.statusCode >= 200 && this.statusCode < 300;
	}
}
