package com.pinpop.extraction.application.port.in;

/** Public acquisition-only boundary shared by the existing preview and later extraction consumers. */
@FunctionalInterface
public interface OpenCaptionAcquisitionUseCase {

	default OpenCaptionAcquisitionPreflightResult preflight(
			NormalizedInstagramUrl target) {
		if (target == null) {
			throw new IllegalArgumentException("caption readiness target must be present");
		}
		return new OpenCaptionAcquisitionPreflightResult.Ready();
	}

	OpenCaptionAcquisitionResult open(OpenCaptionAcquisitionCommand command);
}
