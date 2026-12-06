package com.pinpop.extraction.application.port.out;

/**
 * CBT coverage of the acquired document. {@code overall} is {@code PARTIAL} when the caption is
 * collected or truncated and {@code UNKNOWN} when it is omitted; {@code FULL} is unrepresentable.
 */
public record Coverage(CoverageOverall overall, CoverageChannels channels) {

	public Coverage {
		if (overall == null || channels == null) {
			throw new IllegalArgumentException("coverage overall and channels must be present");
		}
		CoverageOverall expected = channels.caption().status() == CaptionStatus.OMITTED
				? CoverageOverall.UNKNOWN
				: CoverageOverall.PARTIAL;
		if (overall != expected) {
			throw new IllegalArgumentException("coverage overall must be " + expected + " for the caption channel state");
		}
	}

	public static Coverage forCaption(Caption caption) {
		CoverageChannels channels = CoverageChannels.forCaption(caption);
		CoverageOverall overall = caption.status() == CaptionStatus.OMITTED
				? CoverageOverall.UNKNOWN
				: CoverageOverall.PARTIAL;
		return new Coverage(overall, channels);
	}
}
