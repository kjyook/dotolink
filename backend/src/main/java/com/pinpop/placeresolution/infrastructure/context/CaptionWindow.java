package com.pinpop.placeresolution.infrastructure.context;

import com.pinpop.placeresolution.application.port.out.context.EvidenceOffsets;

/**
 * A half-open code-point range of the caption a hint is allowed to be read from.
 *
 * <p>Ranges are clamped rather than rejected because the model chooses the quotes: two place-name
 * quotes can overlap, which would otherwise produce a window that runs backwards. A clamped
 * window is empty, and an empty window supports no hint, which is the answer the contract wants.
 */
record CaptionWindow(int start, int end) {

	static CaptionWindow of(int start, int end) {
		return new CaptionWindow(Math.min(start, end), end);
	}

	boolean isEmpty() {
		return this.start >= this.end;
	}

	String textOf(String caption) {
		return EvidenceOffsets.codePointSlice(caption, this.start, this.end);
	}
}
