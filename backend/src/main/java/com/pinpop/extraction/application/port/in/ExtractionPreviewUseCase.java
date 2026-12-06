package com.pinpop.extraction.application.port.in;

/** Public synchronous boundary for producing one extraction preview. */
@FunctionalInterface
public interface ExtractionPreviewUseCase {

	ExtractionPreviewResponse preview(
			String requestId,
			NormalizedInstagramUrl target,
			ExtractionRequestContext requestContext);
}
