package com.pinpop.providerconcurrency.application.port.in;

public interface DispatcherWorkerLease extends AutoCloseable {

	@Override
	void close();
}
