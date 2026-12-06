package com.pinpop.extractionjob.application.port.in;

/** Rekeys one bounded pass over retained private envelopes. */
@FunctionalInterface
public interface RekeyExtractionEnvelopesUseCase {
	int runOnce();
}
