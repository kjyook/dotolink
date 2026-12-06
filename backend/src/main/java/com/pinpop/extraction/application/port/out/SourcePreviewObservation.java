package com.pinpop.extraction.application.port.out;

/** Nullable, request-local source preview observation kept separate from the caption document. */
public record SourcePreviewObservation(String url, String collectedAt) {

	public SourcePreviewObservation {
		PreviewContract.requireSourcePreviewUrl(url, "source preview url");
		Provenance.requireCollectedAt(collectedAt);
	}

	@Override
	public String toString() {
		return "SourcePreviewObservation[url=<redacted>, collectedAt=" + this.collectedAt + "]";
	}
}
