package com.pinpop.extraction.application.port.out;

import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.ExtractionOutcome;

/**
 * Combined local provider preflight. A caller either receives one opaque immutable execution
 * snapshot or one complete, legal public stage tuple; concrete provider state is never exposed to
 * orchestration.
 */
public sealed interface ProviderPreflightResult
		permits ProviderPreflightResult.Ready, ProviderPreflightResult.Rejected {

	record Ready(
			CaptionAcquisition.Context captionContext,
			PlaceExtraction.Context placeContext) implements ProviderPreflightResult {
		public Ready {
			if (captionContext == null || placeContext == null) {
				throw new IllegalArgumentException("both provider execution contexts must be present");
			}
		}
	}

	record Rejected(
			AcquisitionOutcome acquisition,
			CleanupOutcome cleanup,
			ExtractionOutcome extraction) implements ProviderPreflightResult {
		public Rejected {
			if (acquisition == null || cleanup == null || extraction == null) {
				throw new IllegalArgumentException("rejected preflight requires all stage outcomes");
			}
		}
	}
}
