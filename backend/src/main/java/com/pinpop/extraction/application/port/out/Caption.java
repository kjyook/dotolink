package com.pinpop.extraction.application.port.out;

/**
 * Caption channel value with its three-state contract. {@code COLLECTED} returns the verbatim
 * original; {@code TRUNCATED} returns the original cut at a code-point boundary to at most
 * 16 KiB; {@code OMITTED} is reserved for an absent or trim-empty original.
 */
public record Caption(String text, CaptionStatus status, ChannelOmittedReason omittedReason, int byteLength) {

	public Caption {
		if (status == null) {
			throw new IllegalArgumentException("caption status must be present");
		}
		switch (status) {
			case OMITTED -> {
				if (text != null) {
					throw new IllegalArgumentException("OMITTED caption must have null text");
				}
				if (omittedReason != ChannelOmittedReason.CAPTION_NOT_FOUND) {
					throw new IllegalArgumentException("OMITTED caption requires omittedReason CAPTION_NOT_FOUND");
				}
				if (byteLength != 0) {
					throw new IllegalArgumentException("OMITTED caption requires byteLength 0");
				}
			}
			case COLLECTED, TRUNCATED -> {
				PreviewContract.requireWellFormedUnicode(text, "caption text");
				if (omittedReason != null) {
					throw new IllegalArgumentException(status + " caption requires null omittedReason");
				}
				int actualBytes = EvidenceOffsets.utf8ByteLength(text);
				if (byteLength != actualBytes) {
					throw new IllegalArgumentException("caption byteLength must equal the UTF-8 byte count of text");
				}
				if (byteLength > PreviewContract.CAPTION_MAX_BYTES) {
					throw new IllegalArgumentException("caption byteLength must not exceed " + PreviewContract.CAPTION_MAX_BYTES);
				}
				if (status == CaptionStatus.COLLECTED
						&& PreviewContract.trimContractWhitespace(text).isEmpty()) {
					throw new IllegalArgumentException("COLLECTED caption must be non-empty after trim");
				}
				if (status == CaptionStatus.TRUNCATED && byteLength < 1) {
					throw new IllegalArgumentException("TRUNCATED caption requires byteLength >= 1");
				}
			}
		}
	}

	/**
	 * Builds the bounded caption from the provider-returned original: absent or trim-empty text is
	 * {@code OMITTED}; up to 16 KiB is returned verbatim as {@code COLLECTED}; anything longer is
	 * cut at the last code-point boundary within 16 KiB and returned as {@code TRUNCATED}.
	 */
	public static Caption fromRawText(String rawText) {
		if (rawText == null || PreviewContract.trimContractWhitespace(rawText).isEmpty()) {
			return new Caption(null, CaptionStatus.OMITTED, ChannelOmittedReason.CAPTION_NOT_FOUND, 0);
		}
		PreviewContract.requireWellFormedUnicode(rawText, "caption text");
		int totalBytes = EvidenceOffsets.utf8ByteLength(rawText);
		if (totalBytes <= PreviewContract.CAPTION_MAX_BYTES) {
			return new Caption(rawText, CaptionStatus.COLLECTED, null, totalBytes);
		}
		StringBuilder bounded = new StringBuilder(rawText.length());
		int usedBytes = 0;
		int index = 0;
		while (index < rawText.length()) {
			int codePoint = rawText.codePointAt(index);
			int codePointBytes = utf8ByteLengthOfCodePoint(codePoint);
			if (usedBytes + codePointBytes > PreviewContract.CAPTION_MAX_BYTES) {
				break;
			}
			bounded.appendCodePoint(codePoint);
			usedBytes += codePointBytes;
			index += Character.charCount(codePoint);
		}
		return new Caption(bounded.toString(), CaptionStatus.TRUNCATED, null, usedBytes);
	}

	private static int utf8ByteLengthOfCodePoint(int codePoint) {
		if (codePoint < 0x80) {
			return 1;
		}
		if (codePoint < 0x800) {
			return 2;
		}
		if (codePoint < 0x10000) {
			return 3;
		}
		return 4;
	}
}
