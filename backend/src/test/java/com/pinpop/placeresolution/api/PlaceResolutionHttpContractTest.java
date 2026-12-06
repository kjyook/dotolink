package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Access;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.AccessDecision;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.AcquisitionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CandidateRegionMatch;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Caption;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CaptionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ChannelOmittedReason;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CleanupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CollectionContext;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Coverage;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CoverageChannel;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CoverageChannels;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CoverageOverall;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Evidence;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.EvidenceChannel;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Input;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.InputRouteKind;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.NullableBooleanField;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.NullableCountField;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.NullableStringField;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceCandidate;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceContextResolution;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupResult;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceLookupStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Provenance;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.RegionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.RejectionReasonCounts;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionWarningCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolvedContentType;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.SourceDocument;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.StageOutcome;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

class PlaceResolutionHttpContractTest {

	@Test
	void productionFactoryKeepsOne110SecondBudgetAndFiveSecondGrace() {
		AtomicLong clock = new AtomicLong();
		var context = new PlaceResolutionHttpRequestContextFactory(Duration.ofSeconds(110), clock::get).start();
		assertThat(context.asyncTimeoutMillis()).isEqualTo(115_000);
		clock.addAndGet(TimeUnit.SECONDS.toNanos(6));
		assertThat(context.remainingBudget()).isEqualTo(Duration.ofSeconds(104));
		assertThat(context.asyncTimeoutMillis()).isEqualTo(109_000);
		clock.addAndGet(TimeUnit.SECONDS.toNanos(104));
		assertThat(context.remainingBudget()).isZero();
		assertThat(context.isCancelled()).isTrue();
		assertThat(context.asyncTimeoutMillis()).isEqualTo(5_000);
		assertThat(new PlaceResolutionHttpRequestContextFactory().start().asyncTimeoutMillis())
				.isBetween(124_000L, 125_000L);
		assertThat(PlaceResolutionContract.OVERALL_DEADLINE).isEqualTo(Duration.ofSeconds(120));
	}

	@Test
	void v1ReceivesOnlyProductionBudgetRemainingAfterBodyDecode() throws Exception {
		AtomicLong clock = new AtomicLong();
		var decoder = org.mockito.Mockito.mock(PlaceResolutionRequestDecoder.class);
		org.mockito.Mockito.when(decoder.decode(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
				.thenAnswer(invocation -> {
					assertThat((Duration) invocation.getArgument(1)).isEqualTo(Duration.ofSeconds(110));
					clock.addAndGet(TimeUnit.SECONDS.toNanos(6));
					return new PlaceResolutionRequestDecoder.Accepted("https://www.instagram.com/p/abcde/");
				});
		var controller = new PlaceCandidateResolutionController(command -> {
			assertThat(command.requestBudget()).isEqualTo(Duration.ofSeconds(104));
			return new com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult.Rejected(
					com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult.InputFailure.INVALID_URL);
		}, decoder, new PlaceResolutionHttpRequestContextFactory(Duration.ofSeconds(110), clock::get));
		var task = controller.resolve(new MockHttpServletRequest());
		assertThat(task.getTimeout()).isEqualTo(115_000);
		assertThat(((ResponseEntity<?>) task.getCallable().call()).getStatusCode().value()).isEqualTo(400);
	}

	@Test
	void containerFailSafeCannotRaceTheTypedApplicationDeadline() {
		assertThat(PlaceResolutionHttpContract.ASYNC_REQUEST_TIMEOUT)
			.isEqualTo(PlaceResolutionContract.OVERALL_DEADLINE.plus(
					PlaceResolutionHttpContract.ASYNC_COMPLETION_GRACE))
			.isGreaterThan(PlaceResolutionContract.OVERALL_DEADLINE);
		assertThat(PlaceResolutionHttpContract.RESPONSE_BODY_CURRENT_CAP_BYTES)
				.isEqualTo(524_288)
				.isEqualTo(PlaceResolutionHttpContract.RESPONSE_BODY_ABSOLUTE_CEILING_BYTES);
	}

	@Test
	void requestDeadlineStartsBeforeBodyReadAndCarriesOnlyTheRemainingBudget() {
		AtomicLong clock = new AtomicLong(TimeUnit.SECONDS.toNanos(10));
		PlaceResolutionHttpRequestContext context = PlaceResolutionHttpRequestContext.start(
				PlaceResolutionContract.OVERALL_DEADLINE,
				PlaceResolutionHttpContract.ASYNC_COMPLETION_GRACE,
				clock::get);

		assertThat(context.asyncTimeoutMillis()).isEqualTo(125_000);
		clock.addAndGet(TimeUnit.SECONDS.toNanos(6));
		assertThat(context.remainingBudget()).isEqualTo(Duration.ofSeconds(114));
		assertThat(context.isCancelled()).isFalse();

		clock.addAndGet(TimeUnit.SECONDS.toNanos(114));
		assertThat(context.remainingBudget()).isZero();
		assertThat(context.isCancelled()).isTrue();
	}

	@Test
	void slowChunkedBodyStopsAtTheSharedRequestDeadline() throws Exception {
		CountDownLatch readStarted = new CountDownLatch(1);
		CountDownLatch neverReleased = new CountDownLatch(1);
		InputStream slowInput = new InputStream() {
			@Override
			public int read() throws IOException {
				readStarted.countDown();
				try {
					neverReleased.await();
				}
				catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					throw new IOException("cancelled slow request body", exception);
				}
				return -1;
			}
		};

		PlaceResolutionRequestBodyReader.Result result =
				new PlaceResolutionRequestBodyReader().read(
						slowInput,
						-1,
						PlaceResolutionHttpContract.REQUEST_BODY_CURRENT_CAP_BYTES,
						Duration.ofMillis(100));

		assertThat(readStarted.await(1, TimeUnit.SECONDS)).isTrue();
		assertThat(result).isEqualTo(new PlaceResolutionRequestBodyReader.TimedOut());
	}

	@Test
	void serializesTheCanonicalAddressHintFixtureWithExactKeyOrder() throws Exception {
		byte[] bytes = ((PlaceResolutionJson.Serialized) PlaceResolutionJson.serialize(
				readyResponse("카카오 장소"))).bytes();

		assertThat(new String(bytes, StandardCharsets.UTF_8))
			.isEqualTo(resource("place-resolution-ready-address-hint.json").stripTrailing());
		String placeJson = PlaceResolutionJson.mapper().readTree(bytes)
			.get("places").get(0).toString();
		assertThat(placeJson.indexOf("\"regionHint\""))
			.isLessThan(placeJson.indexOf("\"addressHint\""));
		assertThat(placeJson.indexOf("\"addressHint\""))
			.isLessThan(placeJson.indexOf("\"contextHint\""));
	}

	@Test
	void serializesPartialFailureAndBusyOutcomesToExactCanonicalBytes() throws Exception {
		String ready = resource("place-resolution-ready-address-hint.json").stripTrailing();
		String expectedPartial = ready
			.replace(
					"\"contextExtraction\":{\"status\":\"SUCCEEDED\",\"reasonCode\":null",
					"\"contextExtraction\":{\"status\":\"PARTIAL\","
							+ "\"reasonCode\":\"EVIDENCE_MISMATCH\"")
			.replace(
					"\"status\":\"READY\",\"reasonCode\":null,",
					"\"status\":\"PARTIAL\",\"reasonCode\":\"MIXED_PLACE_RESULTS\",");
		String actualPartial = new String(
				((PlaceResolutionJson.Serialized) PlaceResolutionJson.serialize(
						partialResponse())).bytes(),
				StandardCharsets.UTF_8);

		assertThat(actualPartial).isEqualTo(expectedPartial);
		assertThat(serialized(failedAcquisitionResponse())).isEqualTo(
				"{\"schemaVersion\":\"instagram-place-candidate-resolution.v2\","
				+ "\"requestId\":\"req-http-contract\","
				+ "\"processingPolicy\":\"PUBLIC_URL_TRANSIENT_KAKAO_RESOLUTION_WITH_SAVE_PROOF_V1\","
				+ "\"input\":{\"platform\":\"INSTAGRAM\","
				+ "\"normalizedUrl\":\"https://www.instagram.com/p/Abcde12345/\","
				+ "\"inputRouteKind\":\"POST\"},"
				+ "\"access\":{\"decision\":\"NOT_EVALUATED\","
				+ "\"policyVersion\":\"PUBLIC_URL_TRANSIENT_PREVIEW_V1\"},"
				+ "\"document\":null,"
				+ "\"acquisition\":{\"status\":\"FAILED\","
				+ "\"reasonCode\":\"UPSTREAM_UNAVAILABLE\",\"retryable\":true,"
				+ "\"warningCodes\":[]},"
				+ "\"cleanup\":{\"status\":\"NOT_APPLICABLE\",\"reasonCode\":null,"
				+ "\"retryable\":false,\"warningCodes\":[]},"
				+ "\"contextExtraction\":{\"status\":\"NOT_STARTED\","
				+ "\"reasonCode\":null,\"retryable\":false,\"warningCodes\":[]},"
				+ "\"collectionContext\":null,\"places\":[],\"saveProof\":null,"
				+ "\"status\":\"FAILED\","
				+ "\"reasonCode\":\"ACQUISITION_FAILED\",\"warningCodes\":[],"
				+ "\"retryable\":true}");
		assertThat(serialized(busyResponse())).isEqualTo(
				"{\"schemaVersion\":\"instagram-place-candidate-resolution.v2\","
				+ "\"requestId\":\"req-http-contract\","
				+ "\"processingPolicy\":\"PUBLIC_URL_TRANSIENT_KAKAO_RESOLUTION_WITH_SAVE_PROOF_V1\","
				+ "\"input\":{\"platform\":\"INSTAGRAM\","
				+ "\"normalizedUrl\":\"https://www.instagram.com/p/Abcde12345/\","
				+ "\"inputRouteKind\":\"POST\"},"
				+ "\"access\":{\"decision\":\"NOT_EVALUATED\","
				+ "\"policyVersion\":\"PUBLIC_URL_TRANSIENT_PREVIEW_V1\"},"
				+ "\"document\":null,"
				+ "\"acquisition\":{\"status\":\"BUSY\","
				+ "\"reasonCode\":\"CONCURRENCY_LIMITED\",\"retryable\":true,"
				+ "\"warningCodes\":[]},"
				+ "\"cleanup\":{\"status\":\"NOT_APPLICABLE\",\"reasonCode\":null,"
				+ "\"retryable\":false,\"warningCodes\":[]},"
				+ "\"contextExtraction\":{\"status\":\"NOT_STARTED\","
				+ "\"reasonCode\":null,\"retryable\":false,\"warningCodes\":[]},"
				+ "\"collectionContext\":null,\"places\":[],\"saveProof\":null,"
				+ "\"status\":\"BUSY\","
				+ "\"reasonCode\":\"CONCURRENCY_LIMITED\",\"warningCodes\":[],"
				+ "\"retryable\":true}");
	}

	@Test
	void typedKakaoTimeoutRemainsHttp200NoStoreWithoutCandidateOrProof() throws Exception {
		ResponseEntity<byte[]> response = PlaceResolutionHttpResponses.success(
				timedOutResponse(), "req-http-contract");
		String json = new String(response.getBody(), StandardCharsets.UTF_8);

		assertThat(response.getStatusCode().value()).isEqualTo(200);
		assertThat(response.getHeaders().getCacheControl())
				.isEqualTo("private, no-store, max-age=0");
		assertThat(json)
				.contains("\"status\":\"TIMED_OUT\"",
						"\"reasonCode\":\"KAKAO_TIMED_OUT\"",
						"\"candidates\":[]", "\"saveProof\":null")
				.doesNotContain("application/problem+json");
	}

	@Test
	void responseCapAcceptsTheExactBoundaryAndOverflowReturnsOnlyTheSanitizedProblem() {
		int oneByteNameLength = ((PlaceResolutionJson.Serialized) PlaceResolutionJson.serialize(
				readyResponse("x"))).bytes().length;
		int exactNameLength = PlaceResolutionHttpContract.RESPONSE_BODY_CURRENT_CAP_BYTES
				- oneByteNameLength + 1;
		ResponseEntity<byte[]> exact = PlaceResolutionHttpResponses.success(
				readyResponse("x".repeat(exactNameLength)), "req-http-contract");

		assertThat(exact.getStatusCode().value()).isEqualTo(200);
		assertThat(exact.getBody())
				.hasSize(PlaceResolutionHttpContract.RESPONSE_BODY_CURRENT_CAP_BYTES);

		ResponseEntity<byte[]> response = PlaceResolutionHttpResponses.success(
				readyResponse("x".repeat(exactNameLength + 1)), "req-http-contract");

		assertThat(response.getStatusCode().value()).isEqualTo(500);
		assertThat(response.getHeaders().getContentType().toString())
			.isEqualTo("application/problem+json");
		PlaceResolutionProblemResponse problem = PlaceResolutionJson.mapper().readValue(
				response.getBody(), PlaceResolutionProblemResponse.class);
		assertThat(problem).isEqualTo(new PlaceResolutionProblemResponse(
				"about:blank",
				"Internal Server Error",
				500,
				"PLACE_RESOLUTION_RESPONSE_TOO_LARGE",
				"req-http-contract"));
		assertThat(new String(response.getBody(), StandardCharsets.UTF_8))
			.doesNotContain("xxxx", "카페 핀팝", "instagram.com");
	}

	@Test
	void decoderRejectsDuplicateUnknownNullAndTrailingDocuments() {
		PlaceResolutionRequestDecoder decoder = PlaceResolutionRequestDecoderFixture.decoder();

		for (String body : List.of(
				"{\"url\":\"a\",\"url\":\"b\"}",
				"{\"url\":null}",
				"{\"url\":\"a\",\"extra\":1}",
				"{} {}")) {
			assertThat(decoder.decode(jsonRequest(body)))
				.isEqualTo(new PlaceResolutionRequestDecoder.Rejected(
						PlaceResolutionProblemCode.INVALID_REQUEST));
		}
		assertThat(decoder.decode(jsonRequest("{}")))
				.isEqualTo(new PlaceResolutionRequestDecoder.Rejected(
						PlaceResolutionProblemCode.URL_REQUIRED));
		assertThat(decoder.decode(jsonRequest("{\"url\":\"https://evil.example/p/Abcde12345/\"}")))
				.isEqualTo(new PlaceResolutionRequestDecoder.Rejected(
						PlaceResolutionProblemCode.UNSUPPORTED_HOST));
		assertThat(decoder.decode(
				jsonRequest("{\"url\":\"https://www.instagram.com/p/Abcde12345/\"}"),
				Duration.ZERO))
				.isEqualTo(new PlaceResolutionRequestDecoder.TimedOut());
	}

	private static PlaceCandidateResolutionResponse readyResponse(String candidateName) {
		String captionText = "카페 핀팝 서울 마포구 백범로 12";
		Evidence nameEvidence = new Evidence(EvidenceChannel.CAPTION, "카페 핀팝", 0, 5);
		Evidence addressEvidence = new Evidence(
				EvidenceChannel.CAPTION, "서울 마포구 백범로 12", 6, 19);
		NullableStringField absentString = new NullableStringField(null, null, List.of());
		PlaceCandidate candidate = new PlaceCandidate(
				"kc-1-1",
				"KAKAO",
				"123",
				candidateName,
				null,
				null,
				null,
				null,
				"서울특별시 마포구 신수동 1",
				null,
				new BigDecimal("126.941"),
				new BigDecimal("37.551"),
				"https://place.map.kakao.com/123",
				1,
				CandidateRegionMatch.NOT_CONSTRAINED);
		PlaceLookupResult lookup = new PlaceLookupResult(
				PlaceLookupStatus.SINGLE_CANDIDATE,
				null,
				List.of(),
				false,
				1,
				1,
				0,
				PlaceResolutionContract.REGION_POLICY_VERSION,
				new RejectionReasonCounts(0, 0, 0, 0, 0, 0),
				true,
				List.of(candidate));
		PlaceContextResolution place = new PlaceContextResolution(
				"pc-1",
				new NullableStringField("카페 핀팝", nameEvidence, List.of()),
				absentString,
				absentString,
				new NullableStringField(
						"서울 마포구 백범로 12", addressEvidence, List.of()),
				absentString,
				null,
				RegionStatus.MISSING,
				lookup);
		Caption caption = new Caption(
				captionText,
				CaptionStatus.COLLECTED,
				null,
				captionText.getBytes(StandardCharsets.UTF_8).length);
		CoverageChannel captionCoverage = new CoverageChannel(CaptionStatus.COLLECTED, null);
		CoverageChannel omitted = new CoverageChannel(
				CaptionStatus.OMITTED, ChannelOmittedReason.NOT_REQUESTED_BY_SCOPE);
		SourceDocument document = new SourceDocument(
				"https://www.instagram.com/p/Abcde12345/",
				"Abcde12345",
				ResolvedContentType.POST,
				caption,
				new Coverage(
						CoverageOverall.PARTIAL,
						new CoverageChannels(captionCoverage, omitted, omitted)),
				new Provenance(
						"APIFY_ACTOR",
						"apify/instagram-scraper",
						"3.1.24",
						"3.1.24",
						"apify-instagram-caption-source-preview-v2",
						"2026-08-09T00:00:00.000Z"),
				"https://scontent.cdninstagram.com/v/t51.29350-15/synthetic.jpg?fixture=1");
		return new PlaceCandidateResolutionResponse(
				PlaceResolutionContract.SCHEMA_VERSION,
				"req-http-contract",
				PlaceResolutionContract.PROCESSING_POLICY,
				new Input(
						"INSTAGRAM",
						"https://www.instagram.com/p/Abcde12345/",
						InputRouteKind.POST),
				new Access(
						AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,
						PlaceResolutionContract.ACCESS_POLICY_VERSION),
				document,
				new StageOutcome<>(AcquisitionStatus.SUCCEEDED, null, false, List.of()),
				new StageOutcome<>(CleanupStatus.SUCCEEDED, null, false, List.of()),
				new StageOutcome<>(ContextExtractionStatus.SUCCEEDED, null, false, List.of()),
				new CollectionContext(
						absentString,
						new NullableCountField(null, null, List.of()),
						new NullableBooleanField(null, null, List.of())),
				List.of(place),
				"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",
				ResolutionStatus.READY,
				null,
				List.of(ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED),
				false);
	}

	private static PlaceCandidateResolutionResponse partialResponse() {
		PlaceCandidateResolutionResponse ready = readyResponse("카카오 장소");
		return new PlaceCandidateResolutionResponse(
				ready.schemaVersion(),
				ready.requestId(),
				ready.processingPolicy(),
				ready.input(),
				ready.access(),
				ready.document(),
				ready.acquisition(),
				ready.cleanup(),
				new StageOutcome<>(
						ContextExtractionStatus.PARTIAL,
						"EVIDENCE_MISMATCH",
						false,
						List.of()),
				ready.collectionContext(),
				ready.places(),
				ready.saveProof(),
				ResolutionStatus.PARTIAL,
				ResolutionReasonCode.MIXED_PLACE_RESULTS,
				ready.warningCodes(),
				false);
	}

	private static PlaceCandidateResolutionResponse timedOutResponse() {
		PlaceCandidateResolutionResponse ready = readyResponse("카카오 장소");
		PlaceContextResolution source = ready.places().getFirst();
		PlaceLookupResult timedOut = new PlaceLookupResult(
				PlaceLookupStatus.TIMED_OUT,
				PlaceLookupReasonCode.KAKAO_TIMED_OUT,
				List.of(),
				true,
				0,
				0,
				0,
				PlaceResolutionContract.REGION_POLICY_VERSION,
				new RejectionReasonCounts(0, 0, 0, 0, 0, 0),
				false,
				List.of());
		PlaceContextResolution place = new PlaceContextResolution(
				source.placeContextId(), source.placeName(), source.branchHint(),
				source.regionHint(), source.addressHint(), source.contextHint(),
				source.effectiveRegion(), source.regionStatus(), timedOut);
		return new PlaceCandidateResolutionResponse(
				ready.schemaVersion(), ready.requestId(), ready.processingPolicy(), ready.input(),
				ready.access(), ready.document(), ready.acquisition(), ready.cleanup(),
				ready.contextExtraction(), ready.collectionContext(), List.of(place), null,
				ResolutionStatus.TIMED_OUT, ResolutionReasonCode.KAKAO_TIMED_OUT,
				List.of(ResolutionWarningCode.SOME_LOOKUPS_FAILED), true);
	}

	private static PlaceCandidateResolutionResponse failedAcquisitionResponse() {
		return preAcquisitionResponse(
				new StageOutcome<>(
						AcquisitionStatus.FAILED,
						"UPSTREAM_UNAVAILABLE",
						true,
						List.of()),
				ResolutionStatus.FAILED,
				ResolutionReasonCode.ACQUISITION_FAILED,
				true);
	}

	private static PlaceCandidateResolutionResponse busyResponse() {
		return preAcquisitionResponse(
				new StageOutcome<>(
						AcquisitionStatus.BUSY,
						"CONCURRENCY_LIMITED",
						true,
						List.of()),
				ResolutionStatus.BUSY,
				ResolutionReasonCode.CONCURRENCY_LIMITED,
				true);
	}

	private static PlaceCandidateResolutionResponse preAcquisitionResponse(
			StageOutcome<AcquisitionStatus> acquisition,
			ResolutionStatus status,
			ResolutionReasonCode reason,
			boolean retryable) {
		return new PlaceCandidateResolutionResponse(
				PlaceResolutionContract.SCHEMA_VERSION,
				"req-http-contract",
				PlaceResolutionContract.PROCESSING_POLICY,
				new Input(
						"INSTAGRAM",
						"https://www.instagram.com/p/Abcde12345/",
						InputRouteKind.POST),
				new Access(
						AccessDecision.NOT_EVALUATED,
						PlaceResolutionContract.ACCESS_POLICY_VERSION),
				null,
				acquisition,
				new StageOutcome<>(CleanupStatus.NOT_APPLICABLE, null, false, List.of()),
				new StageOutcome<>(ContextExtractionStatus.NOT_STARTED, null, false, List.of()),
				null,
				List.of(),
				null,
				status,
				reason,
				List.of(),
				retryable);
	}

	private static String serialized(PlaceCandidateResolutionResponse response) {
		return new String(
				((PlaceResolutionJson.Serialized) PlaceResolutionJson.serialize(response)).bytes(),
				StandardCharsets.UTF_8);
	}

	private static MockHttpServletRequest jsonRequest(String body) {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContentType("application/json");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		return request;
	}

	private static String resource(String name) throws Exception {
		return new String(
				PlaceResolutionHttpContractTest.class.getClassLoader()
					.getResourceAsStream("place-resolution/contract/" + name)
					.readAllBytes(),
				StandardCharsets.UTF_8);
	}
}
