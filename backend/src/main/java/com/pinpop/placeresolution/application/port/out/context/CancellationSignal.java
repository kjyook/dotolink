package com.pinpop.placeresolution.application.port.out.context;

/**
 * Application-level cancellation, kept free of any transport or executor type so the port stays
 * framework-independent. An adapter reads it to avoid starting work the caller no longer wants.
 */
@FunctionalInterface
public interface CancellationSignal {

	boolean isCancelled();
}
