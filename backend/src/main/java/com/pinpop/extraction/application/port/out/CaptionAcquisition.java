package com.pinpop.extraction.application.port.out;

/** Application port for the already-approved PP-31 acquisition/cleanup boundary. */
@FunctionalInterface
public interface CaptionAcquisition {

	/** Opaque, adapter-owned immutable state captured by the combined preflight. */
	interface Context {
	}

	CaptionAcquisitionResult acquire(
			String requestId,
			NormalizedInstagramUrl target,
			Context context);

	default CaptionAcquisitionResult acquire(
			String requestId,
			NormalizedInstagramUrl target,
			Context context,
			CaptionAcquisitionProfile profile) {
		if (profile == null) {
			throw new IllegalArgumentException("caption acquisition profile must be present");
		}
		if (profile == CaptionAcquisitionProfile.CAPTION_ONLY_V1) {
			return acquire(requestId, target, context);
		}
		throw new IllegalStateException("caption acquisition profile is unsupported");
	}
}
