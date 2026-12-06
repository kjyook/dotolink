package com.pinpop.providerconcurrency.application.port.in;

@FunctionalInterface
public interface CancellationSignal {

	boolean isCancelled();
}
