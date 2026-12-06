package com.pinpop.placeenrichment.infrastructure.tavily;

import java.net.URI;
import java.util.Objects;

/** Exact production origin or explicit test-only loopback origin. Never renders its credential. */
public final class TavilyEndpoint {

	private static final URI PRODUCTION = URI.create("https://api.tavily.com");

	private final URI origin;
	private final String credential;
	private final boolean production;

	public TavilyEndpoint(URI origin, String credential) {
		Objects.requireNonNull(origin, "origin");
		boolean productionOrigin = PRODUCTION.equals(origin);
		boolean loopback = "http".equals(origin.getScheme())
				&& "127.0.0.1".equals(origin.getHost())
				&& origin.getPort() >= 1 && origin.getPort() <= 65_535
				&& (origin.getRawPath() == null || origin.getRawPath().isEmpty())
				&& origin.getRawUserInfo() == null && origin.getRawQuery() == null
				&& origin.getRawFragment() == null;
		if (!productionOrigin && !loopback) {
			throw new IllegalArgumentException(
					"Tavily endpoint must be the production origin or explicit IPv4 loopback");
		}
		if (productionOrigin && (credential == null || credential.isBlank()
				|| credential.indexOf('\n') >= 0 || credential.indexOf('\r') >= 0)) {
			throw new IllegalArgumentException("production Tavily credential must be present");
		}
		if (loopback && credential != null) {
			throw new IllegalArgumentException("loopback Tavily endpoint must not receive a credential");
		}
		this.origin = origin;
		this.credential = credential;
		this.production = productionOrigin;
	}

	URI searchUri() {
		return URI.create(this.origin + "/search");
	}

	URI extractUri() {
		return URI.create(this.origin + "/extract");
	}

	URI researchUri() { return URI.create(this.origin + "/research"); }

	URI researchStatusUri(String requestId) {
		if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{1,128}"))
			throw new IllegalArgumentException("invalid research identifier");
		return URI.create(this.origin + "/research/" + requestId + "?include_usage=true");
	}

	boolean production() {
		return this.production;
	}

	String credential() {
		return this.credential;
	}

	@Override
	public String toString() {
		return "TavilyEndpoint[origin=" + this.origin + ", production=" + this.production + "]";
	}
}
