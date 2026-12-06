package com.pinpop.extraction.infrastructure.apify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import com.pinpop.extraction.application.port.out.AccessDecision;
import com.pinpop.extraction.application.port.out.AccessDescriptor;
import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.Caption;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.Coverage;
import com.pinpop.extraction.application.port.out.PreviewContract;
import com.pinpop.extraction.application.port.out.Provenance;
import com.pinpop.extraction.application.port.out.ResolvedContentType;
import com.pinpop.extraction.application.port.out.SourceDocument;
import com.pinpop.extraction.application.port.out.SourcePreviewObservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ApifyAcquisitionResultTest {

	private static final String COLLECTED_AT = "2026-09-08T12:34:56.789Z";
	private static final String PREVIEW_URL = "https://cdninstagram.com/image.jpg";

	@ParameterizedTest
	@ValueSource(strings = {
		"apify-instagram-caption-source-preview-v2",
		"apify-instagram-caption-public-derived-cache-v1"
	})
	void acceptsBothPreviewBearingProfilesAndKeepsPreviewOnCleanupFailure(String profile) {
		SourceDocument document = document(profile, COLLECTED_AT);
		SourcePreviewObservation preview = new SourcePreviewObservation(PREVIEW_URL, COLLECTED_AT);

		ApifyAcquisitionResult result = new ApifyAcquisitionResult(
				acquisition(), new CleanupOutcome(CleanupStatus.FAILED,
						"PROVIDER_CLEANUP_FAILED", false, List.of()), access(), document,
				preview, new ApifyCallSummary(1, 0, 1, 5));

		assertThat(result.document().provenance().profileVersion()).isEqualTo(profile);
		assertThat(result.sourcePreview()).isEqualTo(preview);
		assertThat(result.readyForExtraction()).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"apify-instagram-caption-v1",
		"apify-instagram-caption-unknown-v9"
	})
	void rejectsPreviewForCaptionOnlyOrUnknownProfiles(String profile) {
		assertThatThrownBy(() -> new ApifyAcquisitionResult(
				acquisition(), cleanup(), access(), document(profile, COLLECTED_AT),
				new SourcePreviewObservation(PREVIEW_URL, COLLECTED_AT),
				new ApifyCallSummary(1, 0, 1, 4)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"2026-09-08T12:34:56.788Z",
		"2026-09-08T12:34:57.789Z"
	})
	void rejectsPreviewWithoutTheSameDocumentTimestamp(String previewCollectedAt) {
		assertThatThrownBy(() -> new ApifyAcquisitionResult(
				acquisition(), cleanup(), access(),
				document(ApifyProtocol.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION,
						COLLECTED_AT),
				new SourcePreviewObservation(PREVIEW_URL, previewCollectedAt),
				new ApifyCallSummary(1, 0, 1, 4)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void rejectsPreviewWithoutADocument() {
		assertThatThrownBy(() -> new ApifyAcquisitionResult(
				acquisition(), cleanup(), notEvaluatedAccess(), null,
				new SourcePreviewObservation(PREVIEW_URL, COLLECTED_AT),
				new ApifyCallSummary(1, 0, 1, 4)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static SourceDocument document(String profile, String collectedAt) {
		Caption caption = Caption.fromRawText("현재 공개 Caption");
		return new SourceDocument(
				"https://www.instagram.com/p/ABCde/", "ABCde", ResolvedContentType.POST,
				caption, Coverage.forCaption(caption),
				new Provenance("APIFY_ACTOR", "apify/instagram-scraper", "3.1.24",
						"3.1.24", profile, collectedAt));
	}

	private static AcquisitionOutcome acquisition() {
		return new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false, List.of());
	}

	private static CleanupOutcome cleanup() {
		return new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of());
	}

	private static AccessDescriptor access() {
		return new AccessDescriptor(
				AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,
				PreviewContract.ACCESS_POLICY_VERSION);
	}

	private static AccessDescriptor notEvaluatedAccess() {
		return new AccessDescriptor(AccessDecision.NOT_EVALUATED, PreviewContract.ACCESS_POLICY_VERSION);
	}
}
