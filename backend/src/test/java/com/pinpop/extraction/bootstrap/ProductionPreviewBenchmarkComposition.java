package com.pinpop.extraction.bootstrap;

import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionJson;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionObservationSink;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;

/** Test-only access to the package-owned production Preview composition boundary. */
public final class ProductionPreviewBenchmarkComposition {

	private ProductionPreviewBenchmarkComposition() {
	}

	public static PlaceExtraction bridge(RunStructuredPromptUseCase prompt) {
		return new ModelInferencePlaceExtractionBridge(
				prompt,
				PlaceExtractionJson.canonicalMapper(),
				PlaceExtractionObservationSink.noOp());
	}

	public static PlaceExtraction.Context context(ModelInferenceSession session) {
		return new ModelInferenceExecutionContext(session);
	}
}
