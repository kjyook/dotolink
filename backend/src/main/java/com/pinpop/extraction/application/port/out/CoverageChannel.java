package com.pinpop.extraction.application.port.out;

public record CoverageChannel(CaptionStatus status, ChannelOmittedReason omittedReason) {

	public CoverageChannel {
		if (status == null) {
			throw new IllegalArgumentException("coverage channel status must be present");
		}
		if (status == CaptionStatus.OMITTED && omittedReason == null) {
			throw new IllegalArgumentException("omitted coverage channel requires an omittedReason");
		}
		if (status != CaptionStatus.OMITTED && omittedReason != null) {
			throw new IllegalArgumentException("non-omitted coverage channel requires null omittedReason");
		}
	}
}
