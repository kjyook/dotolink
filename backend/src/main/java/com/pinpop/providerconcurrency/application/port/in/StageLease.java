package com.pinpop.providerconcurrency.application.port.in;

public interface StageLease extends AutoCloseable {

	ProviderStage stage();

	boolean isActive();

	void bindExecutionOwner();

	void recordDispatch(int callOrdinal);

	void complete(String outcome, String reason);

	@Override
	void close();
}
