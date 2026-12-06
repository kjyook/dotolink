package com.pinpop.placeresolution.application.port.out.context;

/**
 * Verbatim caption evidence. Offsets are 0-based Unicode code points over the bounded caption,
 * half-open {@code [startCodePoint, endCodePoint)}, and the span length must equal the quote's
 * code-point length. Binding the span against the actual caption happens where the caption is.
 */
public record Evidence(EvidenceChannel channel, String quote, int startCodePoint, int endCodePoint) {

	public Evidence {
		if (channel != EvidenceChannel.CAPTION) {
			throw new IllegalArgumentException("evidence channel must be CAPTION");
		}
		ContextContract.requireWellFormedUnicode(quote, "evidence quote");
		if (quote.isEmpty()) {
			throw new IllegalArgumentException("evidence quote must be non-empty");
		}
		if (startCodePoint < 0 || endCodePoint <= startCodePoint) {
			throw new IllegalArgumentException("evidence offsets must satisfy 0 <= start < end");
		}
		if (endCodePoint - startCodePoint != EvidenceOffsets.codePointLength(quote)) {
			throw new IllegalArgumentException(
					"evidence offset span must equal the quote code-point length");
		}
	}

	/** The quote is caption text, which R17 keeps out of logs; the span stays legible. */
	@Override
	public String toString() {
		return "Evidence[channel=" + this.channel + ", quote=<redacted>"
				+ ", startCodePoint=" + this.startCodePoint
				+ ", endCodePoint=" + this.endCodePoint + "]";
	}
}
