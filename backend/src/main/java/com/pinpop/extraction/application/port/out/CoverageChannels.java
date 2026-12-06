package com.pinpop.extraction.application.port.out;

/**
 * CBT channels of this preview. Body and visible text are always omitted with
 * {@code NOT_REQUESTED_BY_SCOPE}; only the caption channel varies and must mirror the caption.
 */
public record CoverageChannels(CoverageChannel caption, CoverageChannel body, CoverageChannel visibleText) {

	private static final CoverageChannel NOT_REQUESTED =
			new CoverageChannel(CaptionStatus.OMITTED, ChannelOmittedReason.NOT_REQUESTED_BY_SCOPE);

	public CoverageChannels {
		if (caption == null) {
			throw new IllegalArgumentException("caption coverage channel must be present");
		}
		if (caption.status() == CaptionStatus.OMITTED
				&& caption.omittedReason() != ChannelOmittedReason.CAPTION_NOT_FOUND) {
			throw new IllegalArgumentException("omitted caption channel requires omittedReason CAPTION_NOT_FOUND");
		}
		if (!NOT_REQUESTED.equals(body)) {
			throw new IllegalArgumentException("body channel must be OMITTED with NOT_REQUESTED_BY_SCOPE");
		}
		if (!NOT_REQUESTED.equals(visibleText)) {
			throw new IllegalArgumentException("visibleText channel must be OMITTED with NOT_REQUESTED_BY_SCOPE");
		}
	}

	public static CoverageChannels forCaption(Caption caption) {
		return new CoverageChannels(
				new CoverageChannel(caption.status(), caption.omittedReason()), NOT_REQUESTED, NOT_REQUESTED);
	}
}
