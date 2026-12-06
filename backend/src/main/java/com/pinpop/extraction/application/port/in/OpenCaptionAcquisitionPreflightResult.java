package com.pinpop.extraction.application.port.in;

/** Provider-neutral caption readiness checked before shared request admission. */
public sealed interface OpenCaptionAcquisitionPreflightResult
		permits OpenCaptionAcquisitionPreflightResult.Ready,
		OpenCaptionAcquisitionPreflightResult.Rejected {

	record Ready() implements OpenCaptionAcquisitionPreflightResult {
	}

	record Rejected(
			AcquisitionOutcome acquisition,
			CleanupOutcome cleanup) implements OpenCaptionAcquisitionPreflightResult {

		public Rejected {
			if (acquisition == null || cleanup == null) {
				throw new IllegalArgumentException(
						"caption readiness rejection outcomes must be present");
			}
		}
	}
}
