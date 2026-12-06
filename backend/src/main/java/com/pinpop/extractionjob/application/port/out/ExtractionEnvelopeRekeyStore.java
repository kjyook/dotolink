package com.pinpop.extractionjob.application.port.out;

/** Bounded persistence-owned envelope rekey pass. */
@FunctionalInterface
public interface ExtractionEnvelopeRekeyStore {
	int rekeyOnce();
}
