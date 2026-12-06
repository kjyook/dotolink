package com.pinpop.placeenrichment.evaluation.runner;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter;
import com.pinpop.placeenrichment.evaluation.core.EvaluationContract;
import com.pinpop.placeenrichment.evaluation.core.KakaoMapEvidence;
import com.pinpop.placeenrichment.evaluation.core.MapFirstEnrichmentContract;
import com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Mock HttpClient observes the actual serialized requests; no sockets, credentials or paid calls. */
class EvaluationMapFirstWireTest {
	@TempDir Path temporary;

	@Test void malformedWireBodyIsTracedBeforeParsingWithoutHeadersOrKnownCredentials() throws Exception {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var trace = mock(EvaluationRunner.EvidenceReviewBundle.class);
		var gateway = new EvaluationLiveGateway(approved, fakeHttp("{broken tavily-secret gemini-secret", new AtomicReference<>()), trace);
		var control = control(approved);
		gateway.mapExtract("123456", control);
		var events = org.mockito.ArgumentCaptor.forClass(Map.class);
		verify(trace, times(2)).trace(eq("case-1"), eq("MAP_EXTRACT"), events.capture());
		String serialized = JsonMapper.builder().build().writeValueAsString(events.getAllValues());
		assertThat(serialized).contains("REQUEST", "RESPONSE", "httpStatus", "{broken", "credential-redacted", "timeoutMillis", "60000")
				.doesNotContain("tavily-secret", "gemini-secret", "Authorization", "x-goog-api-key");
		assertThat(control.callCount()).isEqualTo(1);
	}

	@ParameterizedTest @ValueSource(booleans = {false, true})
	void overlappingSyntheticCredentialsAreFullyRedactedBeforeTraceCapture(boolean tavilyIsLonger) throws Exception {
		var base = RunnerTestFixtures.mapFirst(temporary, null);
		String shortValue = "synthetic-prefix", longValue = "synthetic-prefix-distinct-suffix";
		var approved = new EvaluationExecutionGate.ApprovedRun(base.record(), base.corpus(), base.reportDirectory(),
				base.reviewDirectory(), base.artifactDigest(), base.implementationRef(), base.sourceDigest(), base.approvedAt(),
				tavilyIsLonger ? longValue : shortValue, tavilyIsLonger ? shortValue : longValue,
				base.researchBaseline(), base.pilot(), base.retryPredecessor());
		var trace = mock(EvaluationRunner.EvidenceReviewBundle.class);
		var gateway = new EvaluationLiveGateway(approved, fakeHttp("{broken " + shortValue + " " + longValue,
				new AtomicReference<>()), trace);
		gateway.mapExtract("123456", control(approved));
		var events = org.mockito.ArgumentCaptor.forClass(Map.class);
		verify(trace, times(2)).trace(eq("case-1"), eq("MAP_EXTRACT"), events.capture());
		String serialized = JsonMapper.builder().build().writeValueAsString(events.getAllValues());
		assertThat(serialized).contains("credential-redacted").doesNotContain(shortValue, longValue, "distinct-suffix");
	}

	@ParameterizedTest @ValueSource(booleans = {false, true})
	void actualSearchBodyUsesOneBasicSearch10WithTheExactSupplementMask(boolean keywordOnly) throws Exception {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var target = new Search10EvaluationContract.TargetProfile(approved.corpus().cases().getFirst().target(), "성수점");
		var missing = keywordOnly ? Set.<EvaluationContract.Field>of() : MapFirstEnrichmentContract.OBJECTIVE_FIELDS;
		var request = MapFirstEnrichmentContract.searchRequest(target.target(), missing);
		String response = JsonMapper.builder().build().writeValueAsString(Map.of("query", request.get("query"),
				"request_id", "synthetic-request-1", "results", List.of(), "usage", Map.of("credits", 1)));
		var captured = new AtomicReference<HttpRequest>();
		var http = fakeHttp(response, captured);
		var gateway = new EvaluationLiveGateway(approved, http);
		var control = control(approved);
		var exchange = gateway.search(target, missing, control);
		var body = JsonMapper.builder().build().readTree(requestBody(captured.get()));
		assertThat(body).isEqualTo(JsonMapper.builder().build().valueToTree(request));
		assertThat(body.path("search_depth").stringValue()).isEqualTo("basic");
		assertThat(body.path("max_results").intValue()).isEqualTo(10);
		assertThat(body.path("include_usage").booleanValue()).isTrue();
		assertThat(body.path("include_answer").booleanValue()).isFalse();
		if (keywordOnly) {
			assertThat(body.path("include_raw_content").booleanValue()).isFalse();
			assertThat(body.path("query").stringValue()).doesNotContain("메뉴", "주차", "영업시간");
		}
		else assertThat(body.path("include_raw_content").stringValue()).isEqualTo("markdown");
		assertThat(exchange.diagnostic().requested()).isEqualTo(request);
		assertThat(exchange.diagnostic().status()).isEqualTo(MapFirstEnrichmentContract.DiagnosticStatus.MATCHED);
		assertThat(exchange.diagnostic().requestId()).isEqualTo("synthetic-request-1");
		assertThat(gateway.lastSearchDiagnostic()).isEqualTo(exchange.diagnostic());
		assertThat(control.callCount()).isEqualTo(1);
		verify(http, times(1)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
	}

	@ParameterizedTest @ValueSource(strings = {"different", "missing"})
	void responseQueryDifferenceOrAbsenceIsNotRewrittenToMatchTheRequest(String state) throws Exception {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		String response = state.equals("different") ? "{\"query\":\"다른 검색어\",\"request_id\":\"synthetic-2\",\"results\":[],\"usage\":{\"credits\":1}}"
				: "{\"results\":[],\"usage\":{\"credits\":1}}";
		var gateway = new EvaluationLiveGateway(approved, fakeHttp(response, new AtomicReference<>()));
		var target = new Search10EvaluationContract.TargetProfile(approved.corpus().cases().getFirst().target(), "성수점");
		var diagnostic = gateway.search(target, Set.of(), control(approved)).diagnostic();
		assertThat(diagnostic.status()).isEqualTo(state.equals("different")
				? MapFirstEnrichmentContract.DiagnosticStatus.DIFFERENT
				: MapFirstEnrichmentContract.DiagnosticStatus.RESPONSE_QUERY_MISSING);
		assertThat(diagnostic.toString()).doesNotContain("다른 검색어", "예시식당", "synthetic-2");
	}

	@Test void mapExtractWireUsesExactKakaoUrlAdvancedAndNoQueryFocusedChunking() throws Exception {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var captured = new AtomicReference<HttpRequest>();
		var gateway = new EvaluationLiveGateway(approved, fakeHttp(
				"{\"results\":[],\"failed_results\":[],\"usage\":{\"credits\":1}}", captured));
		var control = control(approved);
		gateway.mapExtract("123456", control);
		var body = JsonMapper.builder().build().readTree(requestBody(captured.get()));
		var expected = new java.util.LinkedHashMap<>(KakaoMapEvidence.request("123456")); expected.put("timeout", 60);
		assertThat(body).isEqualTo(JsonMapper.builder().build().valueToTree(expected));
		assertThat(captured.get().timeout()).contains(java.time.Duration.ofSeconds(60));
		assertThat(body.path("urls").get(0).stringValue()).isEqualTo("https://place.map.kakao.com/123456");
		assertThat(body.path("extract_depth").stringValue()).isEqualTo("advanced");
		assertThat(body.path("format").stringValue()).isEqualTo("markdown");
		assertThat(body.has("query")).isFalse();
		assertThat(body.has("chunks_per_source")).isFalse();
		assertThat(control.callRecords()).singleElement().satisfies(call ->
				assertThat(call.stage()).isEqualTo(EvaluationRunner.Stage.MAP_EXTRACT));
	}

	@Test void mapGeminiUsesTheExistingStrictEnvelopeAndActualInvocationBody() throws Exception {
		var approved = RunnerTestFixtures.mapFirst(temporary, null);
		var captured = new AtomicReference<HttpRequest>();
		String response = JsonMapper.builder().build().writeValueAsString(Map.of(
				"candidates", List.of(Map.of("finishReason", "STOP", "content", Map.of("parts", List.of(Map.of("text", "{\"facts\":[]}"))))),
				"usageMetadata", Map.of("promptTokenCount", 10, "candidatesTokenCount", 5, "totalTokenCount", 15)));
		var trace = mock(EvaluationRunner.EvidenceReviewBundle.class);
		var gateway = new EvaluationLiveGateway(approved, fakeHttp(response, captured), trace);
		var capture = KakaoMapEvidence.capture("123456", new com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.BasicBatch(
				List.of(new com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.ProviderResult(KakaoMapEvidence.placeUrl("123456"),
						KakaoMapEvidence.placeUrl("123456"), null, null, "예시식당 성수점", "## 장소 기본정보\n예시식당 성수점 메뉴 우동 9,000원",
						Search10EvaluationContract.SourceCoverage.FULL)), List.of()));
		var control = control(approved);
		var output = EvaluationCandidateAdapter.mapFirst(MapFirstEnrichmentContract.mapContext(capture))
				.runSearch10(EvaluationContract.Arm.C, approved.corpus().cases().getFirst().target(), capture.flashInput(), invocation -> {
					var value = gateway.mapFlash(invocation, control);
					try { assertThat(requestBody(captured.get())).isEqualTo(invocation.wireRequestBody()); }
					catch (Exception error) { throw new AssertionError(error); }
					return value;
				});
		assertThat(output.candidate().outcome()).isEqualTo(EvaluationContract.CandidateOutcome.NO_FACTS);
		assertThat(control.callRecords()).singleElement().satisfies(call -> assertThat(call.stage()).isEqualTo(EvaluationRunner.Stage.MAP_FLASH));
		var events = org.mockito.ArgumentCaptor.forClass(Map.class);
		verify(trace, times(2)).trace(eq("case-1"), eq("MAP_FLASH"), events.capture());
		assertThat(events.getAllValues().getFirst().get("body")).isEqualTo(requestBody(captured.get()));
		assertThat(events.getAllValues().getLast().get("body")).isEqualTo(response);
	}

	private static EvaluationRunner.DispatchControl control(EvaluationExecutionGate.ApprovedRun approved) {
		var time = new EvaluationMapFirstRunnerTest.Time();
		var value = new EvaluationRunner.DispatchControl(approved.record().authority(), time.now(), time);
		value.beginCase("case-1"); return value;
	}
	@SuppressWarnings({"unchecked", "rawtypes"})
	private static HttpClient fakeHttp(String body, AtomicReference<HttpRequest> captured) throws Exception {
		HttpClient http = mock(HttpClient.class);
		doAnswer(invocation -> {
			captured.set(invocation.getArgument(0));
			HttpResponse<InputStream> response = mock(HttpResponse.class);
			when(response.statusCode()).thenReturn(200);
			when(response.headers()).thenReturn(HttpHeaders.of(Map.of("Content-Type", List.of("application/json")), (a, b) -> true));
			when(response.body()).thenReturn(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
			return response;
		}).when(http).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
		return http;
	}
	private static String requestBody(HttpRequest request) throws Exception {
		var bytes = new ByteArrayOutputStream();
		var complete = new CompletableFuture<Void>();
		request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
			@Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
			@Override public void onNext(ByteBuffer buffer) { byte[] value = new byte[buffer.remaining()]; buffer.get(value); bytes.writeBytes(value); }
			@Override public void onError(Throwable error) { complete.completeExceptionally(error); }
			@Override public void onComplete() { complete.complete(null); }
		});
		complete.get(1, TimeUnit.SECONDS);
		return bytes.toString(StandardCharsets.UTF_8);
	}
}
