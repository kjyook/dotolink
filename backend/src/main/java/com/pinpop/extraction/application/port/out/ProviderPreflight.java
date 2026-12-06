package com.pinpop.extraction.application.port.out;

/** Provider-neutral local readiness check that runs before any provider call. */
@FunctionalInterface
public interface ProviderPreflight {

	ProviderPreflightResult evaluate();
}
