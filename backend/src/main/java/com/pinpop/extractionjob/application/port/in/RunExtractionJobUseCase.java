package com.pinpop.extractionjob.application.port.in;

import java.util.UUID;

/** Worker message boundary. Every returned outcome is an explicit broker disposition. */
@FunctionalInterface
public interface RunExtractionJobUseCase {

	Outcome run(UUID jobId);

	enum Outcome {
		ACK,
		REJECT_NO_REQUEUE,
		NACK_REQUEUE
	}
}
