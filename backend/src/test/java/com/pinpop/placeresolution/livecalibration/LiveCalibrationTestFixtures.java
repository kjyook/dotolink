package com.pinpop.placeresolution.livecalibration;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult;

final class LiveCalibrationTestFixtures {

	private static final String SHA_A = "sha256:" + "a".repeat(64);

	private LiveCalibrationTestFixtures() {
	}

	static LiveCalibrationProtocol.ProviderConfig providerConfig() {
		Map<String, String> values = Map.of(
				"EXTRACTION_PROVIDERS_ENABLED", "true",
				"APIFY_ENABLED", "true",
				"APIFY_ACTOR_BUILD", "1.2.3",
				"APIFY_MAX_TOTAL_CHARGE_USD", "0.05",
				"MODEL_INFERENCE_ENABLED", "true",
				"PLACE_RESOLUTION_ENABLED", "true",
				"KAKAO_LOCAL_ENABLED", "true");
		return LiveCalibrationProtocol.providerConfigFrom(values::get);
	}

	static LiveCalibrationProtocol.ExecutionBinding binding() {
		LiveCalibrationProtocol.ProviderConfig config = providerConfig();
		return new LiveCalibrationProtocol.ExecutionBinding(
				"calibration-15-v1",
				"1".repeat(40),
				"2".repeat(40),
				SHA_A,
				SHA_A,
				SHA_A,
				"v22.13.1",
				SHA_A,
				LiveCalibrationProtocol.currentRuntimeId(),
				SHA_A,
				config,
				LiveCalibrationProtocol.sha256(config.canonicalBytes()),
				SHA_A,
				"test-binding\n");
	}

	static LiveCalibrationReport.RequestRow eligibleRow(int ordinal) {
		int round = (ordinal - 1) / 5 + 1;
		String caseId = "case%02d".formatted((ordinal - 1) % 5 + 1);
		return ordinal == 15
				? row(caseId, round, ordinal, 20_000, 3_000, 6_000, 2_000)
				: row(caseId, round, ordinal, 12_000, 2_000, 4_000, 1_000);
	}

	static LiveCalibrationReport.RequestRow row(
			String caseId,
			int round,
			int ordinal,
			long apify,
			long cleanup,
			long gemini,
			long kakao) {
		return new LiveCalibrationReport.RequestRow(
				caseId,
				round,
				ordinal,
				LiveCalibrationReport.RowState.TERMINAL,
				LiveCalibrationReport.RowOutcome.ELIGIBLE,
				"READY",
				null,
				null,
				apify,
				cleanup,
				gemini,
				java.util.stream.LongStream.range(0, 10).map(ignored -> kakao).boxed().toList(),
				kakao * 5,
				apify + cleanup + gemini + kakao * 5,
				new LiveCalibrationReport.Calls(1, 1, 10),
				new LiveCalibrationReport.TokenUsage(10L, 20L, 30L, null));
	}

	static String manifestJson() {
		StringBuilder result = new StringBuilder(
				"{\"schemaVersion\":\"pinpop.place-resolution-live-calibration-manifest/v1\"," +
				"\"executionId\":\"calibration-15-v1\",\"cases\":[");
		for (int index = 1; index <= 5; index++) {
			if (index > 1) {
				result.append(',');
			}
			result.append("{\"caseId\":\"case%02d\",\"url\":\"https://www.instagram.com/p/TestCase%02d/\"}"
					.formatted(index, index));
		}
		return result.append("]}").toString();
	}

	static String bindingRecord() {
		LiveCalibrationProtocol.ExecutionBinding binding = binding();
		String config = new String(
				binding.providerConfig().canonicalBytes(), StandardCharsets.UTF_8).stripTrailing();
		return "# Execution: test\n\n## Preconditions\n\n```text\n"
				+ "bindingVersion: " + LiveCalibrationProtocol.BINDING_VERSION + "\n"
				+ "executionId: " + binding.executionId() + "\n"
				+ "specRef: " + binding.specRef() + "\n"
				+ "implementationRef: " + binding.implementationRef() + "\n"
				+ "protocolVersion: " + LiveCalibrationProtocol.PROTOCOL_VERSION + "\n"
				+ "bundleTreeSha256: " + binding.bundleTreeSha256() + "\n"
				+ "manifestSha256: " + binding.manifestSha256() + "\n"
				+ "launcherSha256: " + binding.launcherSha256() + "\n"
				+ "validatorNodeVersion: " + binding.validatorNodeVersion() + "\n"
				+ "validatorNodeBinarySha256: " + binding.validatorNodeBinarySha256() + "\n"
				+ "javaRuntimeId: " + binding.javaRuntimeId().canonicalLine() + "\n"
				+ "javaBinarySha256: " + binding.javaBinarySha256() + "\n"
				+ "providerConfigCanonicalTuple: " + config + "\n"
				+ "providerConfigSha256: " + binding.providerConfigSha256() + "\n"
				+ "```\n\n## Rollback Plan\n";
	}

	static ResolvePlaceCandidatesResult eligibleResult(String requestId) {
		String url = "https://www.instagram.com/p/TestCase01/";
		String captionText = "synthetic calibration caption";
		var caption = new PlaceCandidateResolutionResponse.Caption(
				captionText,
				PlaceCandidateResolutionResponse.CaptionStatus.COLLECTED,
				null,
				captionText.getBytes(StandardCharsets.UTF_8).length);
		var collected = new PlaceCandidateResolutionResponse.CoverageChannel(
				PlaceCandidateResolutionResponse.CaptionStatus.COLLECTED, null);
		var omitted = new PlaceCandidateResolutionResponse.CoverageChannel(
				PlaceCandidateResolutionResponse.CaptionStatus.OMITTED,
				PlaceCandidateResolutionResponse.ChannelOmittedReason.NOT_REQUESTED_BY_SCOPE);
		var document = new PlaceCandidateResolutionResponse.SourceDocument(
				url,
				"TestCase01",
				PlaceCandidateResolutionResponse.ResolvedContentType.POST,
				caption,
				new PlaceCandidateResolutionResponse.Coverage(
						PlaceCandidateResolutionResponse.CoverageOverall.PARTIAL,
						new PlaceCandidateResolutionResponse.CoverageChannels(
								collected, omitted, omitted)),
				new PlaceCandidateResolutionResponse.Provenance(
						"APIFY_ACTOR", "apify/instagram-scraper", "1.2.3", "1.2.3",
						"apify-instagram-caption-source-preview-v2", "2026-08-21T00:00:00.000Z"),
				null);
		var absentString = new PlaceCandidateResolutionResponse.NullableStringField(
				null, null, List.of());
		var collection = new PlaceCandidateResolutionResponse.CollectionContext(
				absentString,
				new PlaceCandidateResolutionResponse.NullableCountField(null, null, List.of()),
				new PlaceCandidateResolutionResponse.NullableBooleanField(null, null, List.of()));
		return new ResolvePlaceCandidatesResult.Resolved(new PlaceCandidateResolutionResponse(
				PlaceResolutionContract.SCHEMA_VERSION,
				requestId,
				PlaceResolutionContract.PROCESSING_POLICY,
				new PlaceCandidateResolutionResponse.Input(
						"INSTAGRAM", url, PlaceCandidateResolutionResponse.InputRouteKind.POST),
				new PlaceCandidateResolutionResponse.Access(
						PlaceCandidateResolutionResponse.AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,
						PlaceResolutionContract.ACCESS_POLICY_VERSION),
				document,
				new PlaceCandidateResolutionResponse.StageOutcome<>(
						PlaceCandidateResolutionResponse.AcquisitionStatus.SUCCEEDED,
						null, false, List.of()),
				new PlaceCandidateResolutionResponse.StageOutcome<>(
						PlaceCandidateResolutionResponse.CleanupStatus.SUCCEEDED,
						null, false, List.of()),
				new PlaceCandidateResolutionResponse.StageOutcome<>(
						PlaceCandidateResolutionResponse.ContextExtractionStatus.NO_CANDIDATE,
						"NO_SUPPORTED_PLACE", false, List.of()),
				collection,
				List.of(),
				null,
				PlaceCandidateResolutionResponse.ResolutionStatus.NO_CANDIDATE,
				PlaceCandidateResolutionResponse.ResolutionReasonCode.NO_PLACE_EVIDENCE,
				List.of(),
				false));
	}

	static ResolvePlaceCandidatesResult cleanupUnconfirmedResult(String requestId) {
		PlaceCandidateResolutionResponse original =
				((ResolvePlaceCandidatesResult.Resolved) eligibleResult(requestId)).response();
		String reason = "PROVIDER_CLEANUP_UNCONFIRMED";
		return new ResolvePlaceCandidatesResult.Resolved(new PlaceCandidateResolutionResponse(
				original.schemaVersion(),
				original.requestId(),
				original.processingPolicy(),
				original.input(),
				original.access(),
				original.document(),
				original.acquisition(),
				new PlaceCandidateResolutionResponse.StageOutcome<>(
						PlaceCandidateResolutionResponse.CleanupStatus.FAILED,
						reason, false, List.of()),
				new PlaceCandidateResolutionResponse.StageOutcome<>(
						PlaceCandidateResolutionResponse.ContextExtractionStatus.SKIPPED,
						reason, false, List.of()),
				null,
				List.of(),
				null,
				PlaceCandidateResolutionResponse.ResolutionStatus.FAILED,
				PlaceCandidateResolutionResponse.ResolutionReasonCode
						.PROVIDER_CLEANUP_UNCONFIRMED,
				List.of(),
				false));
	}
}
