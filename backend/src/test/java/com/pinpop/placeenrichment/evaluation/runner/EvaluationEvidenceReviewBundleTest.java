package com.pinpop.placeenrichment.evaluation.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.pinpop.placeenrichment.evaluation.core.EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract;

class EvaluationEvidenceReviewBundleTest {

	@TempDir Path temporary;

	@Test
	void approvedPilotBundleIsCappedPseudonymousAndCleanupProducesReceipt() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("report"));
		Path review = Files.createDirectory(this.temporary.resolve("review"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(report, 1);
		EvaluationRunProtocol.Authority authority = withReview(base.record().authority());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(base.record().path(), base.record().relativePath(),
						base.record().executionId(), base.record().specRef(), authority),
				base.corpus(), report, review, base.artifactDigest(), base.implementationRef(),
				base.sourceDigest(), base.approvedAt(), base.tavilyCredential(),
				base.geminiCredential(), null, null);
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));

		assertThat(capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation()))
				.isEqualTo(EvaluationRunner.ReviewMaterial.READY);
		assertThat(capture(bundle, RunnerTestFixtures.caseInput("case-2"), acquisitions(), validation()))
				.isEqualTo(EvaluationRunner.ReviewMaterial.SAMPLE_CAP);
		EvaluationReport.EvidenceBundleReceipt result = bundle.finish();

		assertThat(result.sampleCount()).isEqualTo(1);
		assertThat(Files.list(review).map(path -> path.getFileName().toString()).toList())
				.containsExactlyInAnyOrder("case-case-1.json", "review-manifest.json");
		assertThat(Files.readString(review.resolve("review-manifest.json")))
				.contains("\"state\":\"SEALED\"",
						"\"createdAt\":\"2026-09-25T00:00:00Z\"",
						"\"expiresAt\":\"2026-09-25T01:00:00Z\"");
		String raw = Files.readString(review.resolve("case-case-1.json"));
		assertThat(raw).contains("case-1", "Menu A costs 5,000원")
				.contains("Example Cafe Central", "1 Example-ro", "99 Other-ro", "untrusted data", "mechanicalRejectionCount",
						"branch_match_first_road_building_corroboration",
						"\"selectionReason\":\"SELECTED\"", "\"selectionReason\":\"EXPLICIT_OTHER_TARGET\"")
				.doesNotContain("123456", "providerPlaceId", "tavily-secret", "gemini-secret");
		long sampleBytes = Files.size(review.resolve("case-case-1.json"));

		Path receipt = this.temporary.resolve("cleanup.json");
		EvaluationEvidenceReviewBundle.cleanup(review, receipt, true,
				Clock.fixed(RunnerTestFixtures.NOW.plusSeconds(10), ZoneOffset.UTC), "pilot-1",
				authority.evidenceReview());
		assertThat(Files.list(review).toList()).isEmpty();
		assertThat(Files.readString(receipt)).contains(
				EvaluationRunProtocol.CLEANUP_VERSION, result.bundleDigest(), "pilot-1",
				"\"reviewComplete\":true");

		Files.delete(receipt);
		Path pending = EvaluationEvidenceReviewBundle.pendingReceipt(receipt);
		EvaluationEvidenceReviewBundle.stageCleanupIntent(pending, "pilot-1",
				result.bundleDigest(), true, true, List.of("case-case-1.json"), sampleBytes,
				RunnerTestFixtures.NOW.plusSeconds(10));
		assertThatThrownBy(() -> EvaluationRunProtocol.readCleanup(pending,
				EvaluationRunProtocol.sha256(Files.readAllBytes(pending))))
				.isInstanceOf(EvaluationRunProtocol.ProtocolFailure.class)
				.hasMessage("Pilot cleanup receipt keys are not exact");
		Path finalizing = EvaluationEvidenceReviewBundle.finalizingReceipt(receipt);
		Files.writeString(finalizing, "interrupted-final-receipt");
		EvaluationEvidenceReviewBundle.cleanup(review, receipt, true,
				Clock.fixed(RunnerTestFixtures.NOW.plusSeconds(11), ZoneOffset.UTC), "pilot-1",
				authority.evidenceReview());
		assertThat(receipt).exists();
		assertThat(pending).doesNotExist();
		assertThat(finalizing).doesNotExist();
		assertThat(EvaluationRunProtocol.readCleanup(receipt,
				EvaluationRunProtocol.sha256(Files.readAllBytes(receipt))).reviewComplete()).isTrue();
	}

	@Test
	void byteCapReportsOmissionWithoutPersistingAPartialSample() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("byte-report"));
		Path review = Files.createDirectory(this.temporary.resolve("byte-review"));
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approvedWithReview(report, review, 1,
				new EvaluationRunProtocol.ReviewPolicy(true, 1, 1, Duration.ofHours(1)));
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		assertThat(capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation()))
				.isEqualTo(EvaluationRunner.ReviewMaterial.BYTE_CAP);
		assertThat(bundle.finish().sampleCount()).isZero();
		try (var entries = Files.list(review)) {
			assertThat(entries.map(path -> path.getFileName().toString()).toList()).containsExactly("review-manifest.json");
		}
	}

	@Test
	void searchSafeStopRetainsBoundedEphemeralSearch10EvidenceOnly() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("safe-stop-report"));
		Path review = Files.createDirectory(this.temporary.resolve("safe-stop-review"));
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approvedWithReview(
				report, review, 1, new EvaluationRunProtocol.ReviewPolicy(true, 1, 65_536,
						Duration.ofHours(1)));
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		EvaluationRunProtocol.CaseInput input = RunnerTestFixtures.caseInput("case-1");
		Search10EvaluationContract.TargetProfile target =
				new Search10EvaluationContract.TargetProfile(input.target(), input.branchName());
		Search10EvaluationContract.SearchSource source = new Search10EvaluationContract.SearchSource(
				new EvaluationContract.SourceDocument("unrelated", URI.create(
						"https://example.test/unrelated"), "Other Cafe",
						"Other Cafe menu 5,000원", "2026-09-24", 0),
				Search10EvaluationContract.PageKind.DETAIL,
				Search10EvaluationContract.SourceTier.OTHER,
				Search10EvaluationContract.SourceCoverage.PARTIAL,
				new Search10EvaluationContract.ExplicitIdentity("Other Cafe", null, null));
		Search10EvaluationContract.SearchAcquisition search =
				new Search10EvaluationContract.SearchAcquisition(
						Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
						List.of(source), null, 512);
		Search10EvaluationContract.PipelinePlan plan =
				new Search10EvaluationContract.Planner().plan(target, search);

		assertThat(bundle.captureSearch(input, search, plan))
				.isEqualTo(EvaluationRunner.ReviewMaterial.READY);
		bundle.finish();
		String raw = Files.readString(review.resolve("case-case-1.json"));
		assertThat(raw).contains("SEARCH10_SAFE_STOP", "Other Cafe menu 5,000원",
				"EXPLICIT_OTHER_TARGET", "NOT_APPLICABLE", "branch_match_first_road_building_corroboration")
				.doesNotContain("providerPlaceId", "123456");
		assertThat(Files.list(report).toList()).isEmpty();
	}

	@Test void traceByteCapRetainsSmallSampleButReportsMissingWireEvidence() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("trace-report"));
		Path review = Files.createDirectory(this.temporary.resolve("trace-review"));
		var approved = RunnerTestFixtures.approvedWithReview(report, review, 1,
				new EvaluationRunProtocol.ReviewPolicy(true, 1, 65_536, Duration.ofHours(1)));
		var bundle = EvaluationEvidenceReviewBundle.create(approved, Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		bundle.trace("case-1", "MAP_EXTRACT", java.util.Map.of("kind", "RESPONSE", "body", "x".repeat(65_536)));
		assertThat(capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation()))
				.isEqualTo(EvaluationRunner.ReviewMaterial.BYTE_CAP);
		assertThat(bundle.finish().sampleCount()).isEqualTo(1);
		String raw = Files.readString(review.resolve("case-case-1.json"));
		assertThat(raw).contains("traceOmittedEvents", "BYTE_OR_SAMPLE_CAP").doesNotContain("x".repeat(100));
		assertThat(Files.getPosixFilePermissions(review.resolve("case-case-1.json")))
				.containsExactlyInAnyOrder(java.nio.file.attribute.PosixFilePermission.OWNER_READ, java.nio.file.attribute.PosixFilePermission.OWNER_WRITE);
		assertThat(Files.list(report).toList()).isEmpty();
	}

	@Test void persistedCandidateAndRejectedTraceRedactBothKnownCredentials() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("redacted-report"));
		Path review = Files.createDirectory(this.temporary.resolve("redacted-review"));
		var approved = RunnerTestFixtures.mapFirst(report, review);
		var bundle = EvaluationEvidenceReviewBundle.create(approved, Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		var fact = new EvaluationContract.CandidateFact("echo", EvaluationContract.Field.FEATURE_REVIEW,
				approved.tavilyCredential(), List.of(new EvaluationContract.EvidenceLocator("s-1", approved.geminiCredential())));
		var before = new EvaluationContract.Candidate(EvaluationContract.Arm.C,
				EvaluationContract.CandidateOutcome.SUCCESS, List.of(fact), 1);
		var after = new EvaluationContract.MechanicalValidation(new EvaluationContract.Candidate(
				EvaluationContract.Arm.C, EvaluationContract.CandidateOutcome.MECHANICAL_REJECTION, List.of(), 1),
				List.of(new EvaluationContract.MechanicalRejection("echo", "QUOTE_NOT_EXACT")));
		bundle.trace("case-1", "MAP_VALIDATION", EvaluationMapFirstSupport.validationTrace(before, after, List.of()));
		assertThat(capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(),
				new EvaluationContract.MechanicalValidation(before, List.of()))).isEqualTo(EvaluationRunner.ReviewMaterial.READY);
		bundle.finish();
		String raw = Files.readString(review.resolve("case-case-1.json"));
		assertThat(raw).contains("<credential-redacted>", "QUOTE_NOT_EXACT", "Menu A costs 5,000원")
				.doesNotContain(approved.tavilyCredential(), approved.geminiCredential());
	}

	@Test void persistedNestedTraceRedactsEscapedCredentialStringsWithoutChangingJsonTypes() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("escaped-report"));
		Path review = Files.createDirectory(this.temporary.resolve("escaped-review"));
		var base = RunnerTestFixtures.mapFirst(report, review);
		var approved = new EvaluationExecutionGate.ApprovedRun(base.record(), base.corpus(), report, review,
				base.artifactDigest(), base.implementationRef(), base.sourceDigest(), base.approvedAt(),
				"tavily-\"\\-secret", "gemini-\n-secret", null, null);
		var bundle = EvaluationEvidenceReviewBundle.create(approved, Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		bundle.trace("case-1", "RESPONSE", java.util.Map.of("nested", List.of(java.util.Map.of(
				approved.tavilyCredential(), "prefix " + approved.geminiCredential() + " suffix", "count", 19_000, "complete", true))));
		capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation());
		bundle.finish();
		var saved = tools.jackson.databind.json.JsonMapper.builder().build()
				.readTree(Files.readString(review.resolve("case-case-1.json")));
		var item = saved.path("stageTrace").get(0).path("event").path("nested").get(0);
		assertThat(item.path("<credential-redacted>").stringValue()).isEqualTo("prefix <credential-redacted> suffix");
		assertThat(item.path("count").intValue()).isEqualTo(19_000);
		assertThat(item.path("complete").booleanValue()).isTrue();
	}

	@Test
	void branchContextAndMechanicalRejectionsRemainSeparateFromAcceptedCandidate() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("context-report"));
		Path review = Files.createDirectory(this.temporary.resolve("context-review"));
		EvaluationExecutionGate.ApprovedRun approved = RunnerTestFixtures.approvedWithReview(report, review, 1,
				new EvaluationRunProtocol.ReviewPolicy(true, 1, 65_536, Duration.ofHours(1)));
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		EvaluationRunProtocol.CaseInput base = RunnerTestFixtures.caseInput("case-1");
		EvaluationRunProtocol.CaseInput input = new EvaluationRunProtocol.CaseInput(base.reportCaseId(),
				base.providerPlaceId(), base.target(), "Central");
		EvaluationContract.MechanicalValidation validation = new EvaluationContract.MechanicalValidation(candidate(),
				List.of(new EvaluationContract.MechanicalRejection("rejected-fact-2", "missing_quote")));
		assertThat(capture(bundle, input, acquisitions(), validation)).isEqualTo(EvaluationRunner.ReviewMaterial.READY);
		bundle.finish();
		String sample = Files.readString(review.resolve("case-case-1.json"));
		assertThat(sample).contains("\"branchName\":\"Central\"", "\"mechanicalRejectionCount\":1", "\"factId\":\"fact-1\"")
				.contains("rejected-fact-2", "missing_quote");
	}

	@Test
	void cleanupResumesFromIntentAfterEvidenceDeletionWasInterrupted() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("resume-report"));
		Path review = Files.createDirectory(this.temporary.resolve("resume-review"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(report, 1);
		EvaluationRunProtocol.Authority authority = withReview(base.record().authority());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(base.record().path(), base.record().relativePath(),
						base.record().executionId(), base.record().specRef(), authority),
				base.corpus(), report, review, base.artifactDigest(), base.implementationRef(),
				base.sourceDigest(), base.approvedAt(), base.tavilyCredential(),
				base.geminiCredential(), null, null);
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation());
		EvaluationReport.EvidenceBundleReceipt result = bundle.finish();
		Path sample = review.resolve("case-case-1.json");
		long sampleBytes = Files.size(sample);
		Path receipt = this.temporary.resolve("resume-cleanup.json");
		Path pending = EvaluationEvidenceReviewBundle.pendingReceipt(receipt);
		EvaluationEvidenceReviewBundle.stageCleanupIntent(pending, "pilot-1",
				result.bundleDigest(), true, true, List.of(sample.getFileName().toString()),
				sampleBytes, RunnerTestFixtures.NOW.plusSeconds(10));
		Files.delete(sample);

		EvaluationEvidenceReviewBundle.cleanup(review, receipt, true,
				Clock.fixed(RunnerTestFixtures.NOW.plusSeconds(11), ZoneOffset.UTC), "pilot-1",
				authority.evidenceReview());

		assertThat(Files.list(review).toList()).isEmpty();
		assertThat(receipt).exists();
		assertThat(pending).doesNotExist();
	}

	@Test
	void expiryOnlyCleanupCannotAuthorizeFullWithoutCompletedHumanReview() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("expired-report"));
		Path review = Files.createDirectory(this.temporary.resolve("expired-review"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(report, 1);
		EvaluationRunProtocol.Authority authority = withReview(base.record().authority());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(base.record().path(), base.record().relativePath(),
						base.record().executionId(), base.record().specRef(), authority),
				base.corpus(), report, review, base.artifactDigest(), base.implementationRef(),
				base.sourceDigest(), base.approvedAt(), base.tavilyCredential(),
				base.geminiCredential(), null, null);
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation());
		bundle.finish();

		Path receipt = this.temporary.resolve("expired-cleanup.json");
		EvaluationEvidenceReviewBundle.cleanup(review, receipt, false,
				Clock.fixed(RunnerTestFixtures.NOW.plus(Duration.ofHours(2)), ZoneOffset.UTC),
				"pilot-1", authority.evidenceReview());
		EvaluationRunProtocol.CleanupReceipt parsed = EvaluationRunProtocol.readCleanup(receipt,
				EvaluationRunProtocol.sha256(Files.readAllBytes(receipt)));

		assertThat(parsed.sealed()).isTrue();
		assertThat(parsed.reviewComplete()).isFalse();
		assertThatThrownBy(() -> EvaluationExecutionGate.requireCompletedHumanReview(parsed))
				.isInstanceOf(EvaluationExecutionGate.GateFailure.class)
				.hasMessage("Full requires a completed Pilot human review");
	}

	@Test
	void cleanupStagesItsReceiptBeforeDeletingPaidPilotEvidence() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("staged-report"));
		Path review = Files.createDirectory(this.temporary.resolve("staged-review"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(report, 1);
		EvaluationRunProtocol.Authority authority = withReview(base.record().authority());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(base.record().path(), base.record().relativePath(),
						base.record().executionId(), base.record().specRef(), authority),
				base.corpus(), report, review, base.artifactDigest(), base.implementationRef(),
				base.sourceDigest(), base.approvedAt(), base.tavilyCredential(),
				base.geminiCredential(), null, null);
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation());
		bundle.finish();
		Path receipt = this.temporary.resolve("staged-cleanup.json");
		Path finalizing = EvaluationEvidenceReviewBundle.finalizingReceipt(receipt);
		Files.writeString(finalizing, "unowned-neighbor");

		assertThatThrownBy(() -> EvaluationEvidenceReviewBundle.cleanup(review, receipt, true,
				Clock.fixed(RunnerTestFixtures.NOW.plusSeconds(10), ZoneOffset.UTC), "pilot-1",
				authority.evidenceReview()))
				.isInstanceOf(EvaluationEvidenceReviewBundle.BundleFailure.class)
				.hasMessage("cleanup receipt staging artifact already exists");
		assertThat(review.resolve("review-manifest.json")).exists();
		assertThat(review.resolve("case-case-1.json")).exists();
		assertThat(Files.readString(finalizing)).isEqualTo("unowned-neighbor");
		Files.delete(finalizing);

		Files.createDirectory(EvaluationEvidenceReviewBundle.pendingReceipt(receipt));

		assertThatThrownBy(() -> EvaluationEvidenceReviewBundle.cleanup(review, receipt, true,
				Clock.fixed(RunnerTestFixtures.NOW.plusSeconds(10), ZoneOffset.UTC), "pilot-1",
				authority.evidenceReview()))
				.isInstanceOf(EvaluationEvidenceReviewBundle.BundleFailure.class)
				.hasMessage("review artifact cannot be written");
		assertThat(review.resolve("review-manifest.json")).exists();
		assertThat(review.resolve("case-case-1.json")).exists();
	}

	@Test
	void cleanupRefusesTamperedEvidenceWithoutDeletingTheBundle() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("tampered-report"));
		Path review = Files.createDirectory(this.temporary.resolve("tampered-review"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(report, 1);
		EvaluationRunProtocol.Authority authority = withReview(base.record().authority());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(base.record().path(), base.record().relativePath(),
						base.record().executionId(), base.record().specRef(), authority),
				base.corpus(), report, review, base.artifactDigest(), base.implementationRef(),
				base.sourceDigest(), base.approvedAt(), base.tavilyCredential(),
				base.geminiCredential(), null, null);
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation());
		bundle.finish();
		Files.writeString(review.resolve("case-case-1.json"), "tampered");

		assertThatThrownBy(() -> EvaluationEvidenceReviewBundle.cleanup(review,
				this.temporary.resolve("tampered-cleanup.json"), true,
				Clock.fixed(RunnerTestFixtures.NOW.plusSeconds(10), ZoneOffset.UTC), "pilot-1",
				authority.evidenceReview()))
				.isInstanceOf(EvaluationEvidenceReviewBundle.BundleFailure.class)
				.hasMessage("review bundle digest is invalid");
		assertThat(Files.exists(review.resolve("review-manifest.json"))).isTrue();
		assertThat(Files.exists(review.resolve("case-case-1.json"))).isTrue();
	}

	@Test
	void sealedManifestWriteFailureRemovesOnlyTheRawSamplesOwnedByThisBundle() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("failed-manifest-report"));
		Path review = Files.createDirectory(this.temporary.resolve("failed-manifest-review"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(report, 1);
		EvaluationRunProtocol.Authority authority = withReview(base.record().authority());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(base.record().path(), base.record().relativePath(),
						base.record().executionId(), base.record().specRef(), authority),
				base.corpus(), report, review, base.artifactDigest(), base.implementationRef(),
				base.sourceDigest(), base.approvedAt(), base.tavilyCredential(),
				base.geminiCredential(), null, null);
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation());
		Files.createDirectory(review.resolve("review-manifest.next.json"));

		assertThatThrownBy(bundle::finish)
				.isInstanceOf(EvaluationEvidenceReviewBundle.BundleFailure.class)
				.hasMessage("review manifest cannot be written; raw samples were removed");
		assertThat(Files.exists(review.resolve("case-case-1.json"))).isFalse();
		assertThat(Files.readString(review.resolve("review-manifest.json")))
				.contains("\"state\":\"OPEN\"");
	}

	@Test
	void expiredBundleCannotBeSealedAndItsRawSamplesAreRemoved() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("expired-finish-report"));
		Path review = Files.createDirectory(this.temporary.resolve("expired-finish-review"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(report, 1);
		EvaluationRunProtocol.Authority authority = withReview(base.record().authority());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(base.record().path(), base.record().relativePath(),
						base.record().executionId(), base.record().specRef(), authority),
				base.corpus(), report, review, base.artifactDigest(), base.implementationRef(),
				base.sourceDigest(), base.approvedAt(), base.tavilyCredential(),
				base.geminiCredential(), null, null);
		MutableClock clock = new MutableClock(RunnerTestFixtures.NOW);
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved, clock);
		capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation());
		clock.advance(Duration.ofHours(2));

		assertThatThrownBy(bundle::finish)
				.isInstanceOf(EvaluationEvidenceReviewBundle.BundleFailure.class)
				.hasMessage("review bundle lifetime expired; raw samples were removed");
		assertThat(review.resolve("case-case-1.json")).doesNotExist();
		assertThat(Files.readString(review.resolve("review-manifest.json")))
				.contains("\"state\":\"OPEN\"")
				.doesNotContain("\"state\":\"SEALED\"");
	}

	@Test
	void failedSampleWriteRemovesThePartialFile() {
		Path target = this.temporary.resolve("partial-sample.json");

		assertThatThrownBy(() -> EvaluationEvidenceReviewBundle.writeOwnerOnly(target,
				"sensitive".getBytes(java.nio.charset.StandardCharsets.UTF_8), path ->
						new java.io.FilterOutputStream(Files.newOutputStream(path,
								java.nio.file.StandardOpenOption.CREATE_NEW,
								java.nio.file.StandardOpenOption.WRITE)) {
							@Override
							public void write(byte[] bytes, int offset, int length)
									throws java.io.IOException {
								out.write(bytes, offset, 1);
								out.flush();
								throw new java.io.IOException("simulated partial write");
							}
						}))
				.isInstanceOf(EvaluationEvidenceReviewBundle.BundleFailure.class)
				.hasMessage("review artifact cannot be written");
		assertThat(target).doesNotExist();
	}

	@Test
	void openManifestMakesInterruptedRawSamplesCleanableButNotFullEligible() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("interrupted-report"));
		Path review = Files.createDirectory(this.temporary.resolve("interrupted-review"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(report, 1);
		EvaluationRunProtocol.Authority authority = withReview(base.record().authority());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(base.record().path(), base.record().relativePath(),
						base.record().executionId(), base.record().specRef(), authority),
				base.corpus(), report, review, base.artifactDigest(), base.implementationRef(),
				base.sourceDigest(), base.approvedAt(), base.tavilyCredential(),
				base.geminiCredential(), null, null);
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation());

		Path receipt = this.temporary.resolve("interrupted-cleanup.json");
		EvaluationEvidenceReviewBundle.cleanup(review, receipt, true,
				Clock.fixed(RunnerTestFixtures.NOW.plusSeconds(10), ZoneOffset.UTC), "pilot-1",
				authority.evidenceReview());

		assertThat(Files.list(review).toList()).isEmpty();
		assertThat(Files.readString(receipt)).contains("\"sealed\":false");
	}

	@Test
	void cleanupRefusesABundleFromAnotherPilotRecord() throws Exception {
		Path report = Files.createDirectory(this.temporary.resolve("wrong-record-report"));
		Path review = Files.createDirectory(this.temporary.resolve("wrong-record-review"));
		EvaluationExecutionGate.ApprovedRun base = RunnerTestFixtures.approved(report, 1);
		EvaluationRunProtocol.Authority authority = withReview(base.record().authority());
		EvaluationExecutionGate.ApprovedRun approved = new EvaluationExecutionGate.ApprovedRun(
				new EvaluationRunProtocol.ParsedRecord(base.record().path(), base.record().relativePath(),
						base.record().executionId(), base.record().specRef(), authority),
				base.corpus(), report, review, base.artifactDigest(), base.implementationRef(),
				base.sourceDigest(), base.approvedAt(), base.tavilyCredential(),
				base.geminiCredential(), null, null);
		EvaluationEvidenceReviewBundle bundle = EvaluationEvidenceReviewBundle.create(approved,
				Clock.fixed(RunnerTestFixtures.NOW, ZoneOffset.UTC));
		capture(bundle, RunnerTestFixtures.caseInput("case-1"), acquisitions(), validation());
		bundle.finish();

		assertThatThrownBy(() -> EvaluationEvidenceReviewBundle.cleanup(review,
				this.temporary.resolve("wrong-record-cleanup.json"), true,
				Clock.fixed(RunnerTestFixtures.NOW.plusSeconds(10), ZoneOffset.UTC), "pilot-2",
				authority.evidenceReview()))
				.isInstanceOf(EvaluationEvidenceReviewBundle.BundleFailure.class)
				.hasMessage("review bundle belongs to another Pilot execution");
		assertThat(Files.exists(review.resolve("case-case-1.json"))).isTrue();
	}

	private static EvaluationRunProtocol.Authority withReview(
			EvaluationRunProtocol.Authority value) {
		return new EvaluationRunProtocol.Authority(value.phase(), value.attemptKind(),
				value.reviewedImplementationRef(), value.runnerSourceDigest(), value.artifactDigest(),
				value.corpusDigest(), value.caseCount(), value.operations(),
				value.tavilyCredentialRef(), value.geminiCredentialRef(), value.terms(),
				value.pricing(), value.attemptBudgetUsd(), value.availableCreditsUsd(), value.callCap(),
				value.operationalTimeout(), null, null, null, null,
				new EvaluationRunProtocol.ReviewPolicy(true, 1, 65_536, Duration.ofHours(1)),
				null, null, null);
	}

	private static EvaluationRunner.ReviewMaterial capture(
			EvaluationEvidenceReviewBundle bundle, EvaluationRunProtocol.CaseInput input,
			Search10ExtractContract.AcquisitionBatch acquisitions,
			EvaluationContract.MechanicalValidation validation) {
		Search10EvaluationContract.SearchSource selected = new Search10EvaluationContract.SearchSource(
				new EvaluationContract.SourceDocument("s-1", URI.create("https://example.com/store"),
						"Example Cafe Central 99 Other-ro", "Example Cafe Central Menu A costs 5,000원.",
						"2026-09-24", 0),
				Search10EvaluationContract.PageKind.DETAIL,
				Search10EvaluationContract.SourceTier.OFFICIAL_STORE,
				Search10EvaluationContract.SourceCoverage.FULL,
				new Search10EvaluationContract.ExplicitIdentity("Example Cafe Central", "Central", null));
		Search10EvaluationContract.SearchSource excluded = new Search10EvaluationContract.SearchSource(
				new EvaluationContract.SourceDocument("other", URI.create("https://example.com/other"),
						"Other Cafe", "Other Cafe menu", "2026-09-24", 1),
				Search10EvaluationContract.PageKind.DETAIL,
				Search10EvaluationContract.SourceTier.OTHER,
				Search10EvaluationContract.SourceCoverage.PARTIAL,
				new Search10EvaluationContract.ExplicitIdentity("Other Cafe", null, null));
		Search10EvaluationContract.SearchAcquisition search =
				new Search10EvaluationContract.SearchAcquisition(
						Search10EvaluationContract.SearchAcquisitionOutcome.SEARCH_SUCCEEDED,
						List.of(selected, excluded), null, 512);
		Search10EvaluationContract.PipelinePlan plan = new Search10EvaluationContract.Planner().plan(
				new Search10EvaluationContract.TargetProfile(input.target(), input.branchName()), search);
		return bundle.capture(input, search, plan, acquisitions, validation,
				new com.pinpop.placeenrichment.evaluation.core.Search10CandidatePolicy.Assessment(
						validation, List.of(), List.of(), 0, 0));
	}

	private static Search10ExtractContract.AcquisitionBatch acquisitions() {
		URI url = URI.create("https://example.com/store");
		String text = "Menu A costs 5,000원.";
		EvaluationContract.SourceDocument document = new EvaluationContract.SourceDocument(
				"s-1", url, "Menu", text, "2026-09-24", 0);
		Search10EvaluationContract.SearchSource source = new Search10EvaluationContract.SearchSource(
				document, Search10EvaluationContract.PageKind.DETAIL,
				Search10EvaluationContract.SourceTier.OFFICIAL_STORE,
				Search10EvaluationContract.SourceCoverage.FULL,
				Search10EvaluationContract.ExplicitIdentity.none());
		Search10ExtractContract.LayeredEvidence evidence =
				new Search10ExtractContract.LayeredEvidence("s-1", url,
						List.of(new Search10ExtractContract.EvidenceLayer(
								Search10ExtractContract.EvidenceLayerKind.SEARCH, "Menu", text,
								"2026-09-24", Search10EvaluationContract.SourceCoverage.FULL)), false);
		Search10ExtractContract.SourceAcquisition acquisition =
				new Search10ExtractContract.SourceAcquisition(source,
						Search10EvaluationContract.SourceAcquisitionOutcome.SEARCH_ONLY_USABLE,
						Search10EvaluationContract.SourceCoverage.FULL, "search_fallback",
						List.of(new Search10ExtractContract.Attempt(
								Search10ExtractContract.ExtractDepth.BASIC,
								Search10ExtractContract.AttemptOutcome.SUCCESS, null, Duration.ZERO)),
						evidence);
		return new Search10ExtractContract.AcquisitionBatch(List.of(acquisition), 1, 0);
	}

	private static EvaluationContract.MechanicalValidation validation() {
		return new EvaluationContract.MechanicalValidation(candidate(), List.of());
	}

	private static EvaluationContract.Candidate candidate() {
		return new EvaluationContract.Candidate(EvaluationContract.Arm.C,
				EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(new EvaluationContract.CandidateFact("fact-1",
						EvaluationContract.Field.PRICE, "5,000원",
						List.of(new EvaluationContract.EvidenceLocator("s-1",
								"Menu A costs 5,000원.")))), 1);
	}

	private static final class MutableClock extends Clock {
		private Instant value;
		private MutableClock(Instant value) { this.value = value; }
		void advance(Duration duration) { this.value = this.value.plus(duration); }
		@Override public ZoneId getZone() { return ZoneOffset.UTC; }
		@Override public Clock withZone(ZoneId zone) { return this; }
		@Override public Instant instant() { return this.value; }
	}
}
