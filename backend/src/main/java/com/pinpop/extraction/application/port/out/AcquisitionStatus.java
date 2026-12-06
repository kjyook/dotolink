package com.pinpop.extraction.application.port.out;

/**
 * Acquisition stage outcome. {@link #UNSUPPORTED} is reserved for a future profile with an
 * official closed access discriminator; the current profile fails closed to {@link #FAILED}
 * with {@code access.decision=NOT_EVALUATED} instead.
 */
public enum AcquisitionStatus {
	NOT_STARTED,
	SUCCEEDED,
	UNSUPPORTED,
	DISABLED,
	BUSY,
	TIMED_OUT,
	RATE_LIMITED,
	FAILED
}
