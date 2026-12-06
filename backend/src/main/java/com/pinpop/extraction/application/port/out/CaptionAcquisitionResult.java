package com.pinpop.extraction.application.port.out;

import com.pinpop.extraction.application.port.out.AccessDecision;
import com.pinpop.extraction.application.port.out.AccessDescriptor;
import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CaptionStatus;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.SourceDocument;

/** Provider-neutral acquisition and cleanup result consumed by the preview use case. */
public record CaptionAcquisitionResult(
		AcquisitionOutcome acquisition,
		CleanupOutcome cleanup,
		AccessDescriptor access,
		SourceDocument document,
		SourcePreviewObservation sourcePreview) {

	public CaptionAcquisitionResult(
			AcquisitionOutcome acquisition,
			CleanupOutcome cleanup,
			AccessDescriptor access,
			SourceDocument document) {
		this(acquisition, cleanup, access, document, null);
	}

	public CaptionAcquisitionResult {
		if (acquisition == null || cleanup == null || access == null) {
			throw new IllegalArgumentException("all acquisition result metadata must be present");
		}
		if (document != null) {
			if (acquisition.status() != AcquisitionStatus.SUCCEEDED
					|| access.decision() != AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW) {
				throw new IllegalArgumentException(
						"an adopted document requires successful acquisition and public preview access");
			}
		}
		else if (access.decision() != AccessDecision.NOT_EVALUATED) {
			throw new IllegalArgumentException("no document requires NOT_EVALUATED access");
		}
		if (sourcePreview != null && (document == null
				|| (!PreviewContract.SOURCE_PREVIEW_ACQUISITION_PROFILE_VERSION.equals(
						document.provenance().profileVersion())
						&& !PreviewContract.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION.equals(
								document.provenance().profileVersion()))
				|| !sourcePreview.collectedAt().equals(document.provenance().collectedAt()))) {
			throw new IllegalArgumentException(
					"a source preview requires matching preview-bearing document provenance");
		}
		if (cleanup.status() == CleanupStatus.FAILED
				&& !"PROVIDER_CLEANUP_FAILED".equals(cleanup.reasonCode())
				&& !"PROVIDER_CLEANUP_UNCONFIRMED".equals(cleanup.reasonCode())) {
			throw new IllegalArgumentException("cleanup failure must use the approved reason registry");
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
		return "CaptionAcquisitionResult[acquisition=" + this.acquisition
				+ ", cleanup=" + this.cleanup
				+ ", access=" + this.access
				+ ", document=" + (this.document == null ? "<absent>" : "<redacted-present>")
				+ ", sourcePreview=" + (this.sourcePreview == null ? "<absent>" : "<redacted-present>")
				+ "]";
	}
}
