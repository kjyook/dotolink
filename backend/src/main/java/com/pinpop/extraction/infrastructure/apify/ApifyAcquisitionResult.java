package com.pinpop.extraction.infrastructure.apify;

import com.pinpop.extraction.application.port.out.AccessDecision;
import com.pinpop.extraction.application.port.out.AccessDescriptor;
import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.CaptionStatus;
import com.pinpop.extraction.application.port.out.SourceDocument;
import com.pinpop.extraction.application.port.out.SourcePreviewObservation;

/**
 * Apify client result consumed by the infrastructure port adapter. Caption-to-extraction status
 * mapping intentionally remains in application orchestration.
 */
public record ApifyAcquisitionResult(
		AcquisitionOutcome acquisition,
		CleanupOutcome cleanup,
		AccessDescriptor access,
		SourceDocument document,
		SourcePreviewObservation sourcePreview,
		ApifyCallSummary calls) {

	public ApifyAcquisitionResult(
			AcquisitionOutcome acquisition,
			CleanupOutcome cleanup,
			AccessDescriptor access,
			SourceDocument document,
			ApifyCallSummary calls) {
		this(acquisition, cleanup, access, document, null, calls);
	}

	public ApifyAcquisitionResult {
		if (acquisition == null || cleanup == null || access == null || calls == null) {
			throw new IllegalArgumentException("all Apify result metadata must be present");
		}
		if (document != null) {
			if (acquisition.status() != AcquisitionStatus.SUCCEEDED
					|| access.decision() != AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW) {
				throw new IllegalArgumentException(
						"an adopted document requires successful acquisition and public preview access");
			}
			if (!ApifyProtocol.ACQUISITION_PROFILE_VERSION.equals(document.provenance().profileVersion())
					&& !ApifyProtocol.SOURCE_PREVIEW_ACQUISITION_PROFILE_VERSION.equals(
							document.provenance().profileVersion())
					&& !ApifyProtocol.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION.equals(
							document.provenance().profileVersion())) {
				throw new IllegalArgumentException(
						"adopted document provenance must match a supported Apify profile");
			}
		}
		else if (access.decision() != AccessDecision.NOT_EVALUATED) {
			throw new IllegalArgumentException("no document requires NOT_EVALUATED access");
		}
		if (cleanup.status() == CleanupStatus.FAILED
				&& !"PROVIDER_CLEANUP_FAILED".equals(cleanup.reasonCode())
				&& !"PROVIDER_CLEANUP_UNCONFIRMED".equals(cleanup.reasonCode())) {
			throw new IllegalArgumentException("cleanup failure must use the PP-31 cleanup reason registry");
		}
		if (acquisition.reasonCode() != null
				&& ApifyProtocol.RESERVED_ACCESS_REASON_CODES.contains(acquisition.reasonCode())) {
			throw new IllegalArgumentException(
					"reserved access reason must not be emitted by the Apify compatibility profile");
		}
		if (sourcePreview != null) {
			if (document == null
					|| (!ApifyProtocol.SOURCE_PREVIEW_ACQUISITION_PROFILE_VERSION.equals(
							document.provenance().profileVersion())
						&& !ApifyProtocol.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION.equals(
								document.provenance().profileVersion()))
					|| !sourcePreview.collectedAt().equals(document.provenance().collectedAt())) {
				throw new IllegalArgumentException(
						"source preview must share supported preview-bearing document provenance");
			}
		}
	}

	public boolean readyForExtraction() {
		return this.acquisition.status() == AcquisitionStatus.SUCCEEDED
				&& this.cleanup.status() == CleanupStatus.SUCCEEDED
				&& this.document != null
				&& this.document.caption().status() != CaptionStatus.OMITTED;
	}

	@Override
	public String toString() {
		return "ApifyAcquisitionResult[acquisition=" + this.acquisition
				+ ", cleanup=" + this.cleanup
				+ ", access=" + this.access
				+ ", document=" + (this.document == null ? "<absent>" : "<redacted-present>")
				+ ", sourcePreview=" + (this.sourcePreview == null ? "<absent>" : "<redacted-present>")
				+ ", calls=" + this.calls + "]";
	}
}
