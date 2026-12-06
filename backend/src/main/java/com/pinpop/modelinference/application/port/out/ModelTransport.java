package com.pinpop.modelinference.application.port.out;

/**
 * Outbound capability that performs at most one bounded provider invocation per request. The
 * adapter owns the provider wire envelope and error mapping; provider failures come back as a
 * typed {@link ModelTransportResult.Failed}, never as raw provider payloads or exceptions.
 */
@FunctionalInterface
public interface ModelTransport {

	ModelTransportResult send(ModelTransportRequest request);
}
