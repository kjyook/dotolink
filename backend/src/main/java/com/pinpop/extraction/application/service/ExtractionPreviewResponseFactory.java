package com.pinpop.extraction.application.service;

import java.util.List;

import com.pinpop.extraction.application.port.in.AccessDecision;
import com.pinpop.extraction.application.port.in.AccessDescriptor;
import com.pinpop.extraction.application.port.in.AcquisitionOutcome;
import com.pinpop.extraction.application.port.in.CleanupOutcome;
import com.pinpop.extraction.application.port.in.CleanupStatus;
import com.pinpop.extraction.application.port.in.ExtractionOutcome;
import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import com.pinpop.extraction.application.port.in.ExtractionStatus;
import com.pinpop.extraction.application.port.in.InputDescriptor;
import com.pinpop.extraction.application.port.in.PlaceCandidate;
import com.pinpop.extraction.application.port.in.PreviewContract;
import com.pinpop.extraction.application.port.in.SourceDocument;

/** Builds legal aggregate response tuples without provider or transport concerns. */
final class ExtractionPreviewResponseFactory {

	private ExtractionPreviewResponseFactory() {
	}

	static ExtractionPreviewResponse response(
			String requestId,
			InputDescriptor input,
			AccessDescriptor access,
			SourceDocument document,
			AcquisitionOutcome acquisition,
			CleanupOutcome cleanup,
			ExtractionOutcome extraction,
			List<PlaceCandidate> places) {
		boolean retryable = cleanup.status() != CleanupStatus.FAILED
				&& (acquisition.retryable() || cleanup.retryable() || extraction.retryable());
		return new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION,
				requestId,
				PreviewContract.PROCESSING_POLICY,
				input,
				access,
				document,
				acquisition,
				cleanup,
				extraction,
				places,
				List.of(),
				retryable);
	}

	static AccessDescriptor notEvaluatedAccess() {
		return new AccessDescriptor(
				AccessDecision.NOT_EVALUATED, PreviewContract.ACCESS_POLICY_VERSION);
	}

	static ExtractionOutcome notStarted() {
		return new ExtractionOutcome(
				ExtractionStatus.NOT_STARTED, null, false, List.of());
	}

	static ExtractionOutcome skipped(String reasonCode) {
		return new ExtractionOutcome(
				ExtractionStatus.SKIPPED, reasonCode, false, List.of());
	}
}
