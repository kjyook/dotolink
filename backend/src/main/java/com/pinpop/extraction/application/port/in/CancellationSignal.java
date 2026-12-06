package com.pinpop.extraction.application.port.in;

/** Request-local cancellation state without framework or executor coupling. */
@FunctionalInterface
public interface CancellationSignal {

	boolean isCancelled();
}
