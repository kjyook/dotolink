package com.pinpop.placeresolution.livecalibration;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extraction.infrastructure.apify.BoundedResponse;
import com.pinpop.modelinference.infrastructure.gemini.GeminiBoundedResponse;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoBoundedResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class LiveCalibrationCompositionTest {

	private static final ObjectMapper JSON = JsonMapper.builder().build();

	@Test
	void exactFifteenRequestScheduleTraversesTheProductionCompositionWithOnlyFakeHttpSeams(
			@TempDir Path parent) throws Exception {
		Path root = parent.resolve("calibration-15-v1");
		Files.createDirectory(root);
		Files.setPosixFilePermissions(root, EnumSet.of(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.OWNER_EXECUTE));
		LiveCalibrationFileStore store = new LiveCalibrationFileStore(root);
		AtomicLong clock = new AtomicLong();
		LiveCalibrationRunState state = new LiveCalibrationRunState(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), store, clock::get);
		byte[] manifestBytes = LiveCalibrationTestFixtures.manifestJson()
				.getBytes(StandardCharsets.UTF_8);
		LiveCalibrationProtocol.Manifest manifest = LiveCalibrationProtocol.parseManifest(
				manifestBytes, "calibration-15-v1",
				LiveCalibrationProtocol.sha256(manifestBytes),
				new NormalizeInstagramUrlService());

		AtomicInteger apifyActorCreates = new AtomicInteger();
		AtomicInteger apifyExchanges = new AtomicInteger();
		AtomicInteger geminiExchanges = new AtomicInteger();
		AtomicInteger kakaoExchanges = new AtomicInteger();
		var transports = new LiveCalibrationComposition.Transports(
				(request, capBytes) -> {
					apifyExchanges.incrementAndGet();
					String path = request.uri().getRawPath();
					if ("POST".equals(request.method()) && path.contains("/acts/")
							&& path.endsWith("/runs")) {
						int ordinal = apifyActorCreates.incrementAndGet();
						clock.addAndGet(Duration.ofSeconds(ordinal == 15 ? 10 : 6).toNanos());
						return new BoundedResponse(200, runSucceeded());
					}
					if ("GET".equals(request.method()) && path.contains("/datasets/")
							&& path.endsWith("/items")) {
						clock.addAndGet(Duration.ofSeconds(
								apifyActorCreates.get() == 15 ? 10 : 6).toNanos());
						return new BoundedResponse(200, dataset(apifyActorCreates.get()));
					}
					clock.addAndGet(Duration.ofMillis(
							apifyActorCreates.get() == 15 ? 750 : 500).toNanos());
					return new BoundedResponse(204, new byte[0]);
				},
				(request, capBytes) -> {
					int ordinal = geminiExchanges.incrementAndGet();
					clock.addAndGet(Duration.ofSeconds(ordinal == 15 ? 6 : 4).toNanos());
					return new GeminiBoundedResponse(200, geminiResponse());
				},
				(request, capBytes) -> {
					int ordinal = kakaoExchanges.incrementAndGet();
					clock.addAndGet(Duration.ofMillis(ordinal > 140 ? 1_500 : 500).toNanos());
					return new KakaoBoundedResponse(200, kakaoEmptyResponse());
				});
		LiveCalibrationComposition composition = LiveCalibrationComposition.create(
				LiveCalibrationTestFixtures.providerConfig(),
				"synthetic-apify", "synthetic-gemini", "synthetic-kakao", state, transports);
		LiveCalibrationCoordinator coordinator = new LiveCalibrationCoordinator(duration ->
				clock.addAndGet(duration.toNanos()), () -> {
					throw new AssertionError("hard bound must not fire");
				});

		LiveCalibrationReport.Report report;
		try (LiveCalibrationCoordinator.ProcessWatchdog processWatchdog =
					coordinator.processWatchdog(state)) {
			state.commitInitial();
			coordinator.runAttempts(manifest, state, composition.resolver(), processWatchdog);
			assertThat(composition.closeForCalibration()).isTrue();
			processWatchdog.settleCooperative();
			report = state.finishRun();
		}

		assertThat(report.requests().getFirst().resolutionStatus()).isEqualTo("NO_CANDIDATE");
		assertThat(report.stopReason()).isNull();
		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.COMPLETE);
		assertThat(report.failedCalibrationRules()).isEmpty();
		assertThat(report.calibrationDisposition())
				.isEqualTo(LiveCalibrationReport.Disposition.KEEP_PP154_INPUT);
		assertThat(report.cumulativeProviderCalls())
				.isEqualTo(new LiveCalibrationReport.Calls(15, 15, 150));
		assertThat(apifyActorCreates).hasValue(15);
		assertThat(apifyExchanges).hasValue(90);
		assertThat(geminiExchanges).hasValue(15);
		assertThat(kakaoExchanges).hasValue(150);
		assertThat(report.requests()).allSatisfy(row -> {
			assertThat(row.outcome()).isEqualTo(LiveCalibrationReport.RowOutcome.ELIGIBLE);
			assertThat(row.providerCalls())
					.isEqualTo(new LiveCalibrationReport.Calls(1, 1, 10));
		});
	}

	private static byte[] runSucceeded() {
		return bytes("""
				{"data":{"id":"run123","status":"SUCCEEDED","buildNumber":"1.2.3",
				"options":{"maxTotalChargeUsd":0.05},
				"pricingInfo":{"pricingModel":"PAY_PER_EVENT"},
				"stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0},
				"defaultDatasetId":"dataset123","defaultKeyValueStoreId":"store123",
				"defaultRequestQueueId":"queue123"}}
				""");
	}

	private static byte[] dataset(int actorCreateOrdinal) {
		int caseOrdinal = (actorCreateOrdinal - 1) % 5 + 1;
		String url = "https://www.instagram.com/p/TestCase%02d/".formatted(caseOrdinal);
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("type", "Image");
		row.put("shortCode", "TestCase%02d".formatted(caseOrdinal));
		row.put("caption", caption());
		row.put("url", url);
		row.put("inputUrl", url);
		row.put("productType", "feed");
		row.put("displayUrl", "https://scontent.cdninstagram.com/v/t51.29350-15/live-calibration.jpg");
		return JSON.writeValueAsBytes(List.of(row));
	}

	private static byte[] geminiResponse() {
		List<Map<String, Object>> places = new ArrayList<>();
		for (int index = 1; index <= 10; index++) {
			String place = "카페-%02d".formatted(index);
			places.add(Map.of(
					"placeName", Map.of(
							"value", place,
							"evidenceQuote", place),
					"branchHint", nullableEvidence(),
					"regionHint", nullableEvidence(),
					"addressHint", nullableEvidence(),
					"contextHint", nullableEvidence()));
		}
		Map<String, Object> collectionContext = new LinkedHashMap<>();
		collectionContext.put("collectionRegionText", nullableEvidence());
		collectionContext.put("declaredPlaceCount", nullableEvidence());
		String modelJson = JSON.writeValueAsString(Map.of(
				"collectionContext", collectionContext,
				"places", places));
		Map<String, Object> candidate = Map.of(
				"content", Map.of(
						"parts", List.of(Map.of("text", modelJson)),
						"role", "model"),
				"finishReason", "STOP");
		return JSON.writeValueAsBytes(Map.of(
				"candidates", List.of(candidate),
				"usageMetadata", Map.of(
						"promptTokenCount", 41,
						"candidatesTokenCount", 280,
						"totalTokenCount", 321,
						"thoughtsTokenCount", 3)));
	}

	private static Map<String, Object> nullableEvidence() {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("value", null);
		result.put("evidenceQuote", null);
		return result;
	}

	private static String caption() {
		StringBuilder result = new StringBuilder();
		for (int index = 1; index <= 10; index++) {
			result.append("카페-%02d ".formatted(index));
		}
		return result.toString();
	}

	private static byte[] kakaoEmptyResponse() {
		return bytes("""
				{"meta":{"total_count":0,"pageable_count":0,"is_end":true},"documents":[]}
				""");
	}

	private static byte[] bytes(String value) {
		return value.getBytes(StandardCharsets.UTF_8);
	}
}
