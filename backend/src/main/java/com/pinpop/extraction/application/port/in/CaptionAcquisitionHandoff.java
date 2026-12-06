package com.pinpop.extraction.application.port.in;

/** Exact acquisition/cleanup handoff preserved for downstream provider stages. */
public record CaptionAcquisitionHandoff(
		InputDescriptor input,
		AccessDescriptor access,
		SourceDocument document,
		AcquisitionOutcome acquisition,
		CleanupOutcome cleanup,
		SourcePreviewObservation sourcePreview) {

	public CaptionAcquisitionHandoff(
			InputDescriptor input,
			AccessDescriptor access,
			SourceDocument document,
			AcquisitionOutcome acquisition,
			CleanupOutcome cleanup) {
		this(input, access, document, acquisition, cleanup, null);
	}

	public CaptionAcquisitionHandoff {
		if (input == null || access == null || acquisition == null || cleanup == null) {
			throw new IllegalArgumentException("all caption acquisition handoff metadata must be present");
		}
		if (document != null) {
			NormalizedInstagramUrl target = ((InstagramUrlValidation.Valid)
					InstagramUrlValidation.validate(input.normalizedUrl())).url();
			if (!input.normalizedUrl().equals(document.sourceUrl())
					|| !target.shortcode().equals(document.shortcode())) {
				throw new IllegalArgumentException("document must remain bound to the normalized input");
			}
			if (access.decision() != AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW
					|| acquisition.status() != AcquisitionStatus.SUCCEEDED) {
				throw new IllegalArgumentException(
						"an acquired document requires public transient access and successful acquisition");
			}
		}
		else if (access.decision() != AccessDecision.NOT_EVALUATED) {
			throw new IllegalArgumentException("an absent document requires NOT_EVALUATED access");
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
	}

	@Override
	public String toString() {
		return "CaptionAcquisitionHandoff[input=<redacted>, access=" + this.access
				+ ", document=" + (this.document == null ? "<absent>" : "<redacted-present>")
				+ ", acquisition=" + this.acquisition + ", cleanup=" + this.cleanup
				+ ", sourcePreview=" + (this.sourcePreview == null ? "<absent>" : "<redacted-present>")
				+ "]";
	}
}
