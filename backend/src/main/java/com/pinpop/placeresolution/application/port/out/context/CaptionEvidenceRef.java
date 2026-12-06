package com.pinpop.placeresolution.application.port.out.context;

/**
 * Quote-free reference to one exact Caption range.
 *
 * <p>The half-open indexes count Unicode code points rather than UTF-16 code units. The caption
 * itself stays request-local; consumers must re-slice the digest-bound caption before trusting a
 * referenced value.
 */
public record CaptionEvidenceRef(
		EvidenceChannel channel,
		int startCodePoint,
		int endCodePoint) {

	public CaptionEvidenceRef {
		if (channel != EvidenceChannel.CAPTION) {
			throw new IllegalArgumentException("source context evidence must use CAPTION");
		}
		if (startCodePoint < 0 || endCodePoint <= startCodePoint) {
			throw new IllegalArgumentException("evidence range must satisfy 0 <= start < end");
		}
	}

	public static CaptionEvidenceRef from(Evidence evidence) {
		if (evidence == null) {
			throw new IllegalArgumentException("evidence must be present");
		}
		return new CaptionEvidenceRef(
				evidence.channel(), evidence.startCodePoint(), evidence.endCodePoint());
	}
}
