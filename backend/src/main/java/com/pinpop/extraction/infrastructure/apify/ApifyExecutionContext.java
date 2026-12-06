package com.pinpop.extraction.infrastructure.apify;

import java.util.Objects;

import com.pinpop.extraction.application.port.out.CaptionAcquisition;

/** Immutable request-local Apify state captured by the combined provider preflight. */
public final class ApifyExecutionContext implements CaptionAcquisition.Context {

	private final ApifyConfiguration configuration;

	public ApifyExecutionContext(ApifyConfiguration configuration) {
		this.configuration = Objects.requireNonNull(configuration, "configuration");
	}

	public ApifyConfiguration configuration() {
		return this.configuration;
	}

	@Override
	public String toString() {
		return "ApifyExecutionContext[configuration=<redacted>]";
	}
}
