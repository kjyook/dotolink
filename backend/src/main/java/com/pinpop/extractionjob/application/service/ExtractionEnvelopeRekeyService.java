package com.pinpop.extractionjob.application.service;

import java.util.Objects;

import com.pinpop.extractionjob.application.port.in.RekeyExtractionEnvelopesUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionEnvelopeRekeyStore;

/** Application boundary for bounded persistence rekey maintenance. */
public final class ExtractionEnvelopeRekeyService implements RekeyExtractionEnvelopesUseCase {

	private final ExtractionEnvelopeRekeyStore store;

	public ExtractionEnvelopeRekeyService(ExtractionEnvelopeRekeyStore store) {
		this.store = Objects.requireNonNull(store, "store");
	}

	@Override public int runOnce() { return this.store.rekeyOnce(); }
}
