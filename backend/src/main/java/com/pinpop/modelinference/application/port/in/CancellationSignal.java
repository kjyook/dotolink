package com.pinpop.modelinference.application.port.in;

/**
 * Caller-owned cooperative cancellation, read immediately before the provider request is
 * dispatched. A signal that arrives after dispatch cannot stop the call in flight: that call
 * ends at its deadline or through thread interruption, and is reported as the failure it
 * produced rather than as a cancellation. Implementations must be cheap and thread-safe.
 */
@FunctionalInterface
public interface CancellationSignal {

	boolean isCancelled();
}
