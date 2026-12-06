package com.pinpop.extraction.application.port.out;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CaptionAcquisitionResultTest {

	private static final String COLLECTED_AT = "2026-09-08T12:34:56.789Z";
	private static final String PREVIEW_URL = "https://cdninstagram.com/image.jpg";

	@ParameterizedTest
	@ValueSource(strings = {
		"apify-instagram-caption-source-preview-v2",
		"apify-instagram-caption-public-derived-cache-v1"
	})
	void acceptsBothPreviewBearingProfilesAndKeepsPreviewOnCleanupFailure(String profile) {
		SourcePreviewObservation preview = new SourcePreviewObservation(PREVIEW_URL, COLLECTED_AT);
		CaptionAcquisitionResult result = new CaptionAcquisitionResult(
				acquisition(), new CleanupOutcome(CleanupStatus.FAILED,
						"PROVIDER_CLEANUP_FAILED", false, List.of()), access(),
				document(profile, COLLECTED_AT), preview);

		assertThat(result.sourcePreview()).isEqualTo(preview);
		assertThat(result.readyForExtraction()).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"apify-instagram-caption-v1",
		"apify-instagram-caption-unknown-v9"
	})
	void rejectsPreviewForCaptionOnlyOrUnknownProfiles(String profile) {
		assertThatThrownBy(() -> new CaptionAcquisitionResult(
				acquisition(), cleanup(), access(), document(profile, COLLECTED_AT),
				new SourcePreviewObservation(PREVIEW_URL, COLLECTED_AT)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"2026-09-08T12:34:56.788Z",
		"2026-09-08T12:34:57.789Z"
	})
	void rejectsPreviewWithoutTheSameDocumentTimestamp(String previewCollectedAt) {
		assertThatThrownBy(() -> new CaptionAcquisitionResult(
				acquisition(), cleanup(), access(),
				document(PreviewContract.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION,
						COLLECTED_AT),
				new SourcePreviewObservation(PREVIEW_URL, previewCollectedAt)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void rejectsPreviewWithoutADocument() {
		assertThatThrownBy(() -> new CaptionAcquisitionResult(
				acquisition(), cleanup(), notEvaluatedAccess(), null,
				new SourcePreviewObservation(PREVIEW_URL, COLLECTED_AT)))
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
