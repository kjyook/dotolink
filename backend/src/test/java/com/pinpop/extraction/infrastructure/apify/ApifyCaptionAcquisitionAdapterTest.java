package com.pinpop.extraction.infrastructure.apify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import com.pinpop.extraction.application.port.out.AccessDecision;
import com.pinpop.extraction.application.port.out.AccessDescriptor;
import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.Caption;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionResult;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.Coverage;
import com.pinpop.extraction.application.port.out.InstagramUrlValidation;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.PreviewContract;
import com.pinpop.extraction.application.port.out.Provenance;
import com.pinpop.extraction.application.port.out.ResolvedContentType;
import com.pinpop.extraction.application.port.out.SourceDocument;
import com.pinpop.extraction.application.port.out.SourcePreviewObservation;
import org.junit.jupiter.api.Test;

class ApifyCaptionAcquisitionAdapterTest {

	@Test
	void preservesThePublicDerivedProfileAndPreviewFromTheClientResult() {
		ApifyClient client = mock(ApifyClient.class);
		ApifyConfiguration configuration = new ApifyConfiguration("fixture-secret", "3.1.24",
				new java.math.BigDecimal("0.05"));
		ApifyExecutionContext context = new ApifyExecutionContext(configuration);
		NormalizedInstagramUrl target = ((InstagramUrlValidation.Valid)
				InstagramUrlValidation.validate("https://www.instagram.com/p/ABCde/")).url();
		String collectedAt = "2026-09-08T12:34:56.789Z";
		Caption caption = Caption.fromRawText("현재 공개 Caption");
		SourceDocument document = new SourceDocument(
				target.normalizedUrl(), target.shortcode(), ResolvedContentType.POST,
				caption, Coverage.forCaption(caption),
				new Provenance("APIFY_ACTOR", "apify/instagram-scraper", "3.1.24", "3.1.24",
						PreviewContract.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION,
						collectedAt));
		SourcePreviewObservation preview = new SourcePreviewObservation(
				"https://cdninstagram.com/image.jpg", collectedAt);
		ApifyAcquisitionResult clientResult = new ApifyAcquisitionResult(
				new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false, List.of()),
				new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of()),
				new AccessDescriptor(AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,
						PreviewContract.ACCESS_POLICY_VERSION),
				document, preview, new ApifyCallSummary(1, 0, 1, 4));
		when(client.acquire("req-adapter", target, configuration,
				CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1))
				.thenReturn(clientResult);

		CaptionAcquisitionResult result = new ApifyCaptionAcquisitionAdapter(client).acquire(
				"req-adapter", target, context,
				CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1);

		assertThat(result.document().provenance().profileVersion())
				.isEqualTo(PreviewContract.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION);
		assertThat(result.sourcePreview()).isEqualTo(preview);
		verify(client).acquire("req-adapter", target, configuration,
				CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1);
	}
}
