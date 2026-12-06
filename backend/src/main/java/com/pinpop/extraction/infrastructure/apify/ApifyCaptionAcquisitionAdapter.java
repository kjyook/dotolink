package com.pinpop.extraction.infrastructure.apify;

import java.util.Objects;

import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionResult;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;

/** Plain infrastructure adapter binding the acquisition port to the Apify protocol client. */
public final class ApifyCaptionAcquisitionAdapter implements CaptionAcquisition {

	private final ApifyClient client;

	public ApifyCaptionAcquisitionAdapter(ApifyClient client) {
		this.client = Objects.requireNonNull(client, "client");
	}

	@Override
	public CaptionAcquisitionResult acquire(
			String requestId,
			NormalizedInstagramUrl target,
			CaptionAcquisition.Context context) {
		return acquire(requestId, target, context, CaptionAcquisitionProfile.CAPTION_ONLY_V1);
	}

	@Override
	public CaptionAcquisitionResult acquire(
			String requestId,
			NormalizedInstagramUrl target,
			CaptionAcquisition.Context context,
			CaptionAcquisitionProfile profile) {
		if (!(context instanceof ApifyExecutionContext apifyContext)) {
			throw new IllegalArgumentException("caption acquisition requires an Apify execution context");
		}
		ApifyAcquisitionResult result =
				this.client.acquire(
						requestId,
						target,
						apifyContext.configuration(),
						profile);
		return new CaptionAcquisitionResult(
				result.acquisition(),
				result.cleanup(),
				result.access(),
				result.document(),
				result.sourcePreview());
	}
}
