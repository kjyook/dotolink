package com.pinpop.extraction.application.port.in;

import com.pinpop.extraction.api.ProblemResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Constructor-level enforcement of the cross-field contract rules. */
class PreviewResponseInvariantTest {

	private static final String CAPTION_TEXT = "연남동 카페 스텔라 다녀왔어요. 카페 스텔라 최고!";
	private static final String NORMALIZED_URL = "https://www.instagram.com/p/Abcde12345/";

	private static InputDescriptor input() {
		return new InputDescriptor("INSTAGRAM", NORMALIZED_URL, InputRouteKind.POST);
	}

	private static AccessDescriptor granted() {
		return new AccessDescriptor(AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW, PreviewContract.ACCESS_POLICY_VERSION);
	}

	private static AccessDescriptor notEvaluated() {
		return new AccessDescriptor(AccessDecision.NOT_EVALUATED, PreviewContract.ACCESS_POLICY_VERSION);
	}

	private static SourceDocument document() {
		Caption caption = Caption.fromRawText(CAPTION_TEXT);
		return new SourceDocument(NORMALIZED_URL, "Abcde12345", ResolvedContentType.POST,
				caption, Coverage.forCaption(caption),
				new Provenance("APIFY_ACTOR", "apify/instagram-scraper", "3.1.24", "3.1.24",
						"apify-instagram-caption-v1", "2026-07-24T05:00:00.000Z"));
	}

	private static AcquisitionOutcome acquisitionSucceeded() {
		return new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false, List.of());
	}

	private static CleanupOutcome cleanupSucceeded() {
		return new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of());
	}

	private static PlaceCandidate candidate(String id) {
		Evidence evidence = new Evidence(EvidenceChannel.CAPTION, "카페 스텔라",
				EvidenceOffsets.lowestOccurrenceStart(CAPTION_TEXT, "카페 스텔라").orElseThrow(),
				EvidenceOffsets.lowestOccurrenceStart(CAPTION_TEXT, "카페 스텔라").orElseThrow()
						+ EvidenceOffsets.codePointLength("카페 스텔라"));
		CandidateField name = new CandidateField("카페 스텔라", evidence, List.of());
		CandidateField absent = new CandidateField(null, null, List.of());
		return new PlaceCandidate(id, name, absent, absent, absent);
	}

	private static ExtractionPreviewResponse readyResponse() {
		return new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-invariant-0001", PreviewContract.PROCESSING_POLICY,
				input(), granted(), document(), acquisitionSucceeded(), cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.SUCCEEDED, null, false, List.of()),
				List.of(candidate("p-1")), List.of(), false);
	}

	@Test
	void aLegalReadyResponseConstructs() {
		assertThat(readyResponse().places()).hasSize(1);
	}

	@Test
	void publicExtractionPreviewRejectsTheInternalSourcePreviewProfile() {
		Caption caption = Caption.fromRawText(CAPTION_TEXT);
		SourceDocument v2Document = new SourceDocument(
				NORMALIZED_URL,
				"Abcde12345",
				ResolvedContentType.POST,
				caption,
				Coverage.forCaption(caption),
				new Provenance(
						"APIFY_ACTOR",
						"apify/instagram-scraper",
						"3.1.24",
						"3.1.24",
						PreviewContract.SOURCE_PREVIEW_ACQUISITION_PROFILE_VERSION,
						"2026-07-24T05:00:00.000Z"));

		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION,
				"req-v2-document",
				PreviewContract.PROCESSING_POLICY,
				input(),
				granted(),
				v2Document,
				acquisitionSucceeded(),
				cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.SUCCEEDED, null, false, List.of()),
				List.of(candidate("p-1")),
				List.of(),
				false))
			.withMessageContaining("caption-only v1 acquisition profile");
	}

	@Test
	void documentPresenceMustMatchAcquisitionAndAccess() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), granted(), null, acquisitionSucceeded(), cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.SKIPPED, "CAPTION_NOT_FOUND", false, List.of()),
				List.of(), List.of(), false));
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), notEvaluated(), document(), acquisitionSucceeded(), cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.NO_CANDIDATE, "NO_CANDIDATE_FOUND", false, List.of()),
				List.of(), List.of(), false));
	}

	@Test
	void extractionAfterGeminiRequiresSuccessfulAcquisitionCleanupAndCaption() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), notEvaluated(), null,
				new AcquisitionOutcome(AcquisitionStatus.FAILED, "APIFY_RUN_FAILED", false, List.of()),
				cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.SUCCEEDED, null, false, List.of()),
				List.of(), List.of(), false));
	}

	@Test
	void preflightDisabledTupleIsExact() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), notEvaluated(), null,
				new AcquisitionOutcome(AcquisitionStatus.FAILED, "APIFY_RUN_FAILED", false, List.of()),
				new CleanupOutcome(CleanupStatus.NOT_APPLICABLE, null, false, List.of()),
				new ExtractionOutcome(ExtractionStatus.DISABLED, "PROVIDER_DISABLED", false, List.of()),
				List.of(), List.of(), false));
	}

	@Test
	void extractionNotStartedNeverFollowsASuccessfulAcquisition() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), granted(), document(), acquisitionSucceeded(), cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.NOT_STARTED, null, false, List.of()),
				List.of(), List.of(), false));
	}

	@Test
	void skippedRequiresCleanupFailureOrMissingCaption() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), granted(), document(), acquisitionSucceeded(), cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.SKIPPED, "CAPTION_NOT_FOUND", false, List.of()),
				List.of(), List.of(), false));
	}

	@Test
	void cleanupIsNotApplicableBeforeAnyRunExists() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), notEvaluated(), null,
				new AcquisitionOutcome(AcquisitionStatus.BUSY, "CONCURRENCY_LIMITED", true, List.of()),
				cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.NOT_STARTED, null, false, List.of()),
				List.of(), List.of(), true));
	}

	@Test
	void placesMustFollowExtractionOutcomeAndSequentialIds() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), granted(), document(), acquisitionSucceeded(), cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.SUCCEEDED, null, false, List.of()),
				List.of(), List.of(), false));
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), granted(), document(), acquisitionSucceeded(), cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.SUCCEEDED, null, false, List.of()),
				List.of(candidate("p-2")), List.of(), false));
	}

	@Test
	void placesListItselfMustBePresent() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), granted(), document(), acquisitionSucceeded(), cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.SUCCEEDED, null, false, List.of()),
				null, List.of(), false))
				.withMessageContaining("places must be present");
	}

	@Test
	void topLevelRetryableFollowsTheFixedFormula() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), granted(), document(), acquisitionSucceeded(),
				new CleanupOutcome(CleanupStatus.FAILED, "PROVIDER_CLEANUP_FAILED", false, List.of()),
				new ExtractionOutcome(ExtractionStatus.SKIPPED, "PROVIDER_CLEANUP_FAILED", false, List.of()),
				List.of(), List.of(), true));
	}

	@Test
	void stageOutcomeInvariantsPinRetryabilityAndReasonPresence() {
		assertThatIllegalArgumentException().isThrownBy(() ->
				new AcquisitionOutcome(AcquisitionStatus.BUSY, "CONCURRENCY_LIMITED", false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, "FEATURE_DISABLED", false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new AcquisitionOutcome(AcquisitionStatus.DISABLED, null, false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new CleanupOutcome(CleanupStatus.FAILED, "PROVIDER_CLEANUP_FAILED", true, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new CleanupOutcome(CleanupStatus.SUCCEEDED, "PROVIDER_CLEANUP_FAILED", false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new ExtractionOutcome(ExtractionStatus.TIMED_OUT, "GEMINI_TIMED_OUT", false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new ExtractionOutcome(ExtractionStatus.SKIPPED, null, false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new ExtractionOutcome(ExtractionStatus.SAFETY_BLOCKED, "GEMINI_SAFETY_BLOCKED", true, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new AcquisitionOutcome(AcquisitionStatus.FAILED, "INTERNAL_ERROR", true, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new ExtractionOutcome(ExtractionStatus.FAILED, "INTERNAL_ERROR", true, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new AcquisitionOutcome(AcquisitionStatus.FAILED, "UPSTREAM_UNAVAILABLE", false, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new ExtractionOutcome(ExtractionStatus.FAILED, "UPSTREAM_UNAVAILABLE", false, List.of()));
		assertThat(new AcquisitionOutcome(
				AcquisitionStatus.FAILED, "UPSTREAM_UNAVAILABLE", true, List.of()).retryable()).isTrue();
		assertThat(new ExtractionOutcome(
				ExtractionStatus.FAILED, "UPSTREAM_UNAVAILABLE", true, List.of()).retryable()).isTrue();
	}

	@Test
	void warningRegistryLevelsAreEnforced() {
		assertThatIllegalArgumentException().isThrownBy(() ->
				new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false,
						List.of(PreviewContract.WARNING_CANDIDATE_LIMIT_REACHED)));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new ExtractionOutcome(ExtractionStatus.SUCCEEDED, null, false,
						List.of(PreviewContract.WARNING_EVIDENCE_MISMATCH)));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new CandidateField(null, null, List.of(PreviewContract.WARNING_CANDIDATE_LIMIT_REACHED)));
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), granted(), document(), acquisitionSucceeded(), cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.SUCCEEDED, null, false, List.of()),
				List.of(candidate("p-1")), List.of(PreviewContract.WARNING_EVIDENCE_MISMATCH), false));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false, List.of("bad-code")));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false,
						List.of("SOME_WARNING", "SOME_WARNING")));
	}

	@Test
	void evidenceMustBindTheLowestOccurrenceAndExactSlice() {
		int secondStart = CAPTION_TEXT.lastIndexOf("카페 스텔라");
		int secondCodePoint = CAPTION_TEXT.codePointCount(0, secondStart);
		Evidence second = new Evidence(EvidenceChannel.CAPTION, "카페 스텔라",
				secondCodePoint, secondCodePoint + EvidenceOffsets.codePointLength("카페 스텔라"));
		CandidateField name = new CandidateField("카페 스텔라", second, List.of());
		CandidateField absent = new CandidateField(null, null, List.of());
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), granted(), document(), acquisitionSucceeded(), cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.SUCCEEDED, null, false, List.of()),
				List.of(new PlaceCandidate("p-1", name, absent, absent, absent)), List.of(), false));
	}

	@Test
	void candidateFieldPinsValueEvidencePairing() {
		assertThatIllegalArgumentException().isThrownBy(() -> new CandidateField("값", null, List.of()));
		Evidence evidence = new Evidence(EvidenceChannel.CAPTION, "카페 스텔라", 4, 10);
		assertThatIllegalArgumentException().isThrownBy(() -> new CandidateField(null, evidence, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() -> new CandidateField("없는값", evidence, List.of()));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new CandidateField("카페 스텔라", evidence, List.of(PreviewContract.WARNING_EVIDENCE_MISMATCH)));
		Evidence unicodeWhitespaceEvidence =
				new Evidence(EvidenceChannel.CAPTION, "\u00a0x\u00a0", 0, 3);
		assertThatIllegalArgumentException().isThrownBy(() ->
				new CandidateField("\u00a0", unicodeWhitespaceEvidence, List.of()));
	}

	@Test
	void provenanceRejectsNonNumericBuildsAndNonMillisecondInstants() {
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Provenance("APIFY_ACTOR", "apify/instagram-scraper", "latest", "3.1.24",
						"apify-instagram-caption-v1", "2026-07-24T05:00:00.000Z"));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Provenance("APIFY_ACTOR", "apify/instagram-scraper", "3.1.24", "3.1.24",
						"apify-instagram-caption-v1", "2026-07-24T05:00:00Z"));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Provenance("APIFY_ACTOR", "apify/instagram-scraper", "3.1.24", "3.1.24",
						"apify-instagram-caption-v1", "2026-02-30T05:00:00.000Z"));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Provenance("APIFY_ACTOR", "apify/instagram-scraper", "3.1.24", "3.1.24",
						"apify-instagram-caption-v1", "2026-07-24T24:00:00.000Z"));
		assertThatIllegalArgumentException().isThrownBy(() ->
				new Provenance("APIFY_ACTOR", "apify/instagram-scraper", "3.1.24", "3.1.24",
						"apify-instagram-caption-v1", "2016-12-31T23:59:60.000Z"));
	}

	@Test
	void problemTitleUsesTheSameUnicodeTrimContractAsTypeScript() {
		assertThatIllegalArgumentException().isThrownBy(() ->
				new ProblemResponse("about:blank", "\u00a0", 400, "INVALID_REQUEST", "req-x"));
	}

	@Test
	void currentProfileRejectsReservedAccessOutcomes() {
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(),
				new AccessDescriptor(AccessDecision.BLOCKED, PreviewContract.ACCESS_POLICY_VERSION),
				null,
				new AcquisitionOutcome(AcquisitionStatus.FAILED, "APIFY_RUN_FAILED", false, List.of()),
				cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.NOT_STARTED, null, false, List.of()),
				List.of(), List.of(), false))
				.withMessageContaining("access decision must be NOT_EVALUATED");
		assertThatIllegalArgumentException().isThrownBy(() -> new ExtractionPreviewResponse(
				PreviewContract.SCHEMA_VERSION, "req-x", PreviewContract.PROCESSING_POLICY,
				input(), notEvaluated(), null,
				new AcquisitionOutcome(AcquisitionStatus.UNSUPPORTED, "PRIVATE_CONTENT", false, List.of()),
				cleanupSucceeded(),
				new ExtractionOutcome(ExtractionStatus.NOT_STARTED, null, false, List.of()),
				List.of(), List.of(), false))
				.withMessageContaining("UNSUPPORTED is reserved");
		assertThat(PreviewContract.RESERVED_ACCESS_REASON_CODES).contains("PRIVATE_CONTENT");
	}
}
