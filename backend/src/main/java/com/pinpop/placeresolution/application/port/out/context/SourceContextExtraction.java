package com.pinpop.placeresolution.application.port.out.context;

/** Dormant outbound capability for the versioned Gemini source-context v2 profile. */
@FunctionalInterface
public interface SourceContextExtraction {

	SourceContextExtractionResult extractSourceContext(
			CollectionContextExtractionCommand command);
}
