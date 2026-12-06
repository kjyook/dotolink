package com.pinpop.extraction.application.port.in;

/** Typed result of local admission plus bounded caption acquisition. */
public sealed interface OpenCaptionAcquisitionResult
		permits OpenCaptionAcquisitionResult.Rejected, OpenCaptionAcquisitionResult.Open {

	record Rejected(
			InputDescriptor input,
			AccessDescriptor access,
			SourceDocument document,
			AcquisitionOutcome acquisition,
			CleanupOutcome cleanup) implements OpenCaptionAcquisitionResult {

		public Rejected {
			if (input == null || access == null || acquisition == null || cleanup == null) {
				throw new IllegalArgumentException("rejected acquisition metadata must be present");
			}
			if (document != null) {
				throw new IllegalArgumentException("rejected acquisition must not contain a document");
			}
			if (access.decision() != AccessDecision.NOT_EVALUATED) {
				throw new IllegalArgumentException("rejected acquisition requires NOT_EVALUATED access");
			}
			if (cleanup.status() != CleanupStatus.NOT_APPLICABLE) {
				throw new IllegalArgumentException("rejected acquisition requires non-applicable cleanup");
			}
			if (acquisition.status() == AcquisitionStatus.SUCCEEDED) {
				throw new IllegalArgumentException("rejected acquisition cannot be successful");
			}
		}

		@Override
		public String toString() {
			return "Rejected[input=<redacted>, access=" + this.access
					+ ", document=<absent>, acquisition=" + this.acquisition
					+ ", cleanup=" + this.cleanup + "]";
		}
	}

	record Open(CaptionAcquisitionSession session) implements OpenCaptionAcquisitionResult {
		public Open {
			if (session == null) {
				throw new IllegalArgumentException("session must be present");
			}
		}

		@Override
		public String toString() {
			return "Open[session=<redacted>]";
		}
	}
}
