package com.pinpop.extraction.application.port.in;

/** Holds the process-global provider-phase lease until all downstream provider work is finished. */
public interface CaptionAcquisitionSession extends AutoCloseable {

	CaptionAcquisitionHandoff result();

	/** Idempotent and checked-exception-free; every call after the first is a no-op. */
	@Override
	void close();
}
