package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.extraction.infrastructure.observability.CapturedPipelineLogs;
import com.pinpop.extraction.infrastructure.observability.LoggingProviderObservationSink;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.port.out.ModelTransportRequest;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import com.pinpop.modelinference.infrastructure.gemini.GeminiBoundedResponse;
import com.pinpop.modelinference.infrastructure.gemini.GeminiExchange;
import com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.*;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionV3Contract;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesV2Result;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesV2UseCase;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.async.CallableProcessingInterceptor;
import org.springframework.web.context.request.async.WebAsyncTask;
import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("unchecked")
class PlaceCandidateResolutionV2ControllerTest {

	@Test
	void productionDeadlineIsNotRestartedAfterBodyDecode() throws Exception {
		var clock = new java.util.concurrent.atomic.AtomicLong();
		var decoder = mock(PlaceResolutionRequestDecoder.class);
		when(decoder.decode(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
				.thenAnswer(invocation -> {
					assertThat((java.time.Duration) invocation.getArgument(1)).isEqualTo(java.time.Duration.ofSeconds(110));
					clock.addAndGet(TimeUnit.SECONDS.toNanos(6));
					return new PlaceResolutionRequestDecoder.Accepted("https://www.instagram.com/p/abcde/");
				});
		var controller = new PlaceCandidateResolutionV2Controller(command -> {
			assertThat(command.requestBudget()).isEqualTo(java.time.Duration.ofSeconds(104));
			assertThat(command.cancellation().isCancelled()).isFalse();
			clock.addAndGet(TimeUnit.SECONDS.toNanos(104));
			assertThat(command.cancellation().isCancelled()).isTrue();
			return new ResolvePlaceCandidatesV2Result.Rejected(
					com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult.InputFailure.INVALID_URL);
		}, decoder, new PlaceResolutionHttpRequestContextFactory(java.time.Duration.ofSeconds(110), clock::get));
		var task = controller.resolve(request());
		assertThat(task.getTimeout()).isEqualTo(115_000);
		assertProblem((ResponseEntity<byte[]>) task.getCallable().call(), 400, "INVALID_URL");
	}
	@Test
	void successAndTypedAcquisitionModelCacheOutcomesEachHaveExactlyOneTerminalAndUnchangedBytes()
			throws Exception {
		for (PlaceCandidateResolutionResponseV3 response : List.of(ready(), acquisitionFailure(),
				modelFailure(), cacheFailure(false), cacheFailure(true))) {
			AtomicInteger calls = new AtomicInteger();
			try (var logs = new CapturedPipelineLogs(PlaceCandidateResolutionV2Controller.class)) {
				var task = controller(command -> {
					calls.incrementAndGet();
					return new ResolvePlaceCandidatesV2Result.Resolved(response);
				}).resolve(request());
				ResponseEntity<byte[]> http = (ResponseEntity<byte[]>) task.getCallable().call();
				assertThat(http.getStatusCode().value()).isEqualTo(200);
				assertThat(((com.pinpop.placeresolution.application.port.in.HttpOutcome) http).httpOutcome())
						.isEqualTo(response.status() == PlaceCandidateResolutionResponseV3.ResolutionStatus.READY
								? com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.GOOD
								: com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.BAD);
				assertThat(http.getBody()).isEqualTo(
						((PlaceResolutionJson.Serialized) PlaceResolutionJson.serialize(response)).bytes());
				assertThat(calls.get()).isEqualTo(1);
				// Also exercise late container callbacks after the worker already returned.
				interceptor(task).handleTimeout(webRequest(), task.getCallable());
				interceptor(task).handleError(webRequest(), task.getCallable(), new HostileRuntime());
				interceptor(task).afterCompletion(webRequest(), task.getCallable());
				assertThat(logs.messages()).singleElement().asString().contains(
						"stage=V2_HTTP event=TERMINAL",
						"outcome=" + (response.status() == PlaceCandidateResolutionResponseV3.ResolutionStatus.READY
								? "SUCCESS" : "TYPED"), "status=" + response.status(),
						"reason=" + response.reasonCode());
				if (response.status() == PlaceCandidateResolutionResponseV3.ResolutionStatus.READY) {
					assertThat(logs.messages().getFirst()).contains("places=1", "kakao_candidates=1");
				}
				logs.assertSafe();
			}
		}
	}

	@Test
	void malformedGeminiEnvelopeKeepsOneModelCallAndOneTypedHttpTerminal() throws Exception {
		AtomicInteger calls = new AtomicInteger();
		GeminiModelTransport model = new GeminiModelTransport(new GeminiExchange((request, cap) -> {
			calls.incrementAndGet();
			return new GeminiBoundedResponse(200,
					"{R7_FORBIDDEN_PROVIDER_BODY".getBytes(StandardCharsets.UTF_8));
		}), new NetworkntModelOutputSchemaValidator(), JsonMapper.builder().build());
		try (var logs = new CapturedPipelineLogs(PlaceCandidateResolutionV2Controller.class,
				GeminiExchange.class, GeminiModelTransport.class)) {
			var http = (ResponseEntity<byte[]>) controller(command -> {
				var result = model.send(new ModelTransportRequest(
						new ModelProviderSnapshot("R7_FORBIDDEN_CREDENTIAL",
								java.net.URI.create("http://127.0.0.1:8081"), java.time.Duration.ofSeconds(5)),
						"gemini-3.5-flash-lite", "R7_FORBIDDEN_PROMPT", "{\"type\":\"object\"}",
						"R7_FORBIDDEN_CAPTION", 1024, java.time.Duration.ofSeconds(5), () -> false));
				assertThat(result).isInstanceOfSatisfying(ModelTransportResult.Failed.class, failed -> {
					assertThat(failed.providerReasonCode()).isEqualTo("GEMINI_INVALID_JSON");
					assertThat(failed.retryable()).isFalse();
				});
				return new ResolvePlaceCandidatesV2Result.Resolved(modelFailure());
			}).resolve(request()).getCallable().call();
			assertThat(http.getStatusCode().value()).isEqualTo(200);
			http.getBody();
			assertThat(calls.get()).isEqualTo(1);
			assertThat(logs.messages().stream().filter(m -> m.contains("stage=V2_HTTP")))
					.singleElement().asString().contains("outcome=TYPED", "reason=GEMINI_INVALID_JSON");
			assertThat(logs.messages().stream().filter(m -> m.contains("stage=TERMINAL"))).hasSize(1);
			assertThat(logs.messages()).anySatisfy(m -> assertThat(m)
					.contains("stage=ENVELOPE", "diagnostic=ENVELOPE_INVALID_JSON"));
			logs.assertSafe();
		}
	}

	@Test
	void unexpectedRuntimeBeforeObservationHasOnlyAClosedHttpTerminal() throws Exception {
		try (var logs = new CapturedPipelineLogs(PlaceCandidateResolutionV2Controller.class,
				GeminiModelTransport.class, LoggingProviderObservationSink.class)) {
			var http = (ResponseEntity<byte[]>) controller(command -> { throw new HostileRuntime(); })
					.resolve(request()).getCallable().call();
			assertProblem(http, 500, "INTERNAL_ERROR");
			assertThat(logs.messages()).singleElement().asString().contains(
					"stage=V2_HTTP", "outcome=UNEXPECTED", "diagnostic=UNEXPECTED_RUNTIME");
			logs.assertSafe();
		}
	}

	@Test
	void decoderAndContextInitializationRuntimeFailuresCannotBypassTheTerminal() throws Exception {
		var decoder = mock(PlaceResolutionRequestDecoder.class);
		org.mockito.Mockito.doThrow(new HostileRuntime()).when(decoder)
				.decode(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
		var factory = mock(PlaceResolutionHttpRequestContextFactory.class);
		when(factory.start()).thenThrow(new HostileRuntime());
		for (var controller : List.of(
				new PlaceCandidateResolutionV2Controller(command -> { throw new AssertionError(); }, decoder,
						new PlaceResolutionHttpRequestContextFactory()),
				new PlaceCandidateResolutionV2Controller(command -> { throw new AssertionError(); }, decoder, factory))) {
			try (var logs = new CapturedPipelineLogs(PlaceCandidateResolutionV2Controller.class)) {
				assertProblem((ResponseEntity<byte[]>) controller.resolve(request()).getCallable().call(), 500, "INTERNAL_ERROR");
				assertThat(logs.messages()).singleElement().asString()
						.contains("outcome=UNEXPECTED", "diagnostic=UNEXPECTED_RUNTIME");
				logs.assertSafe();
			}
		}
	}

	@Test
	void rejectedInputAndDecodeFailuresDoNotSpendProviderCallsOrLoseTheirTerminal() throws Exception {
		AtomicInteger calls = new AtomicInteger();
		var controller = controller(command -> {
			calls.incrementAndGet();
			return new ResolvePlaceCandidatesV2Result.Rejected(
					com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult.InputFailure.INVALID_URL);
		});
		for (String content : List.of("{\"R7_FORBIDDEN_FIELD\":1}", "{\"url\":\"R7_FORBIDDEN_QUERY\"}")) {
			try (var logs = new CapturedPipelineLogs(PlaceCandidateResolutionV2Controller.class)) {
				MockHttpServletRequest request = request();
				request.setContent(content.getBytes(StandardCharsets.UTF_8));
				var http = (ResponseEntity<byte[]>) controller.resolve(request).getCallable().call();
				assertThat(http.getStatusCode().value()).isEqualTo(400);
				http.getBody();
				assertThat(logs.messages()).singleElement().asString().contains("outcome=TYPED");
				logs.assertSafe();
			}
		}
		assertThat(calls.get()).isZero();
	}

	@Test
	void invalidUrlIsRejectedBeforeAdmissionReservation() throws Exception {
		SyncExtractionAdmission admission = mock(SyncExtractionAdmission.class);
		ResolvePlaceCandidatesV2UseCase useCase = mock(ResolvePlaceCandidatesV2UseCase.class);
		var controller = new PlaceCandidateResolutionV2Controller(useCase,
				PlaceResolutionRequestDecoderFixture.decoder(),
				new PlaceResolutionHttpRequestContextFactory(), admission);
		var principal = RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID());
		SecurityContextHolder.getContext().setAuthentication(
				new UsernamePasswordAuthenticationToken(principal, null, List.of()));
		try {
			MockHttpServletRequest request = request();
			request.setContent("{}".getBytes(StandardCharsets.UTF_8));
			var http = (ResponseEntity<byte[]>) controller.resolve(request).getCallable().call();
			assertProblem(http, 400, "URL_REQUIRED");
			verify(admission).earlyCheck();
			verify(admission, never()).admit(
					org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
					org.mockito.ArgumentMatchers.any());
			org.mockito.Mockito.verifyNoInteractions(useCase);
		}
		finally {
			SecurityContextHolder.clearContext();
		}
	}

	@Test
	void admissionRejectionEmitsOneTypedTerminalWithItsActualStatus() throws Exception {
		SyncExtractionAdmission admission = mock(SyncExtractionAdmission.class);
		org.mockito.Mockito.doThrow(new SyncExtractionAdmissionException(
				SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60))
				.when(admission).earlyCheck();
		var controller = new PlaceCandidateResolutionV2Controller(
				command -> { throw new AssertionError(); },
				PlaceResolutionRequestDecoderFixture.decoder(),
				new PlaceResolutionHttpRequestContextFactory(), admission);

		try (var logs = new CapturedPipelineLogs(PlaceCandidateResolutionV2Controller.class)) {
			var http = (ResponseEntity<byte[]>) controller.resolve(request()).getCallable().call();
			assertThat(http.getStatusCode().value()).isEqualTo(503);
			http.getBody();
			assertThat(logs.messages()).singleElement().asString().contains(
					"outcome=TYPED",
					"status=SYNC_EXTRACTION_CAPACITY_UNAVAILABLE",
					"reason=SYNC_EXTRACTION_CAPACITY_UNAVAILABLE",
					"http_status=503");
			logs.assertSafe();
		}
	}

	@Test
	void timeoutOrErrorWinsBeforeLateWorkerCompletionWithoutDuplicateTerminal() throws Exception {
		for (boolean timeout : List.of(true, false)) {
			try (var logs = new CapturedPipelineLogs(PlaceCandidateResolutionV2Controller.class)) {
				var task = controller(command -> new ResolvePlaceCandidatesV2Result.Resolved(ready())).resolve(request());
				Object response = timeout
						? interceptor(task).handleTimeout(webRequest(), task.getCallable())
						: interceptor(task).handleError(webRequest(), task.getCallable(), new HostileRuntime());
				assertThat(((ResponseEntity<?>) response).getStatusCode().value()).isEqualTo(500);
				((ResponseEntity<?>) response).getBody();
				task.getCallable().call();
				interceptor(task).afterCompletion(webRequest(), task.getCallable());
				assertThat(logs.messages()).singleElement().asString().contains("outcome=UNEXPECTED",
						"diagnostic=" + (timeout ? "ASYNC_TIMEOUT" : "ASYNC_ERROR"));
				logs.assertSafe();
			}
		}
	}

	@Test
	void springSelectedResponseOwnsTheTerminalEvenWhenTimeoutRacesAPreparedWorkerResult() throws Exception {
		for (boolean timeoutWins : List.of(false, true)) {
			CountDownLatch prepared = new CountDownLatch(1);
			CountDownLatch release = new CountDownLatch(1);
			CountDownLatch dispatched = new CountDownLatch(1);
			CountDownLatch workerFinished = new CountDownLatch(1);
			var timeoutHandlers = new java.util.ArrayList<Runnable>();
			var completionHandlers = new java.util.ArrayList<Runnable>();
			try (var logs = new CapturedPipelineLogs(PlaceCandidateResolutionV2Controller.class);
					var executor = new org.springframework.core.task.SimpleAsyncTaskExecutor()) {
				executor.setVirtualThreads(true);
				var request = request();
				var task = controller(command -> new ResolvePlaceCandidatesV2Result.Resolved(ready())).resolve(request);
				var original = task.getCallable();
				java.util.concurrent.Callable<Object> delayed = () -> {
					Object candidate = original.call();
					prepared.countDown();
					if (timeoutWins) {
						// The Spring timeout cancels the future; model a late worker that still returns.
						while (release.getCount() != 0) {
							try { release.await(); }
							catch (InterruptedException ignored) { }
						}
					}
					workerFinished.countDown();
					return candidate;
				};
				ReflectionTestUtils.setField(task, "callable", delayed);
				var async = mock(org.springframework.web.context.request.async.AsyncWebRequest.class);
				org.mockito.Mockito.doAnswer(invocation -> {
					timeoutHandlers.add(invocation.getArgument(0)); return null;
				}).when(async).addTimeoutHandler(org.mockito.ArgumentMatchers.any());
				org.mockito.Mockito.doAnswer(invocation -> {
					completionHandlers.add(invocation.getArgument(0)); return null;
				}).when(async).addCompletionHandler(org.mockito.ArgumentMatchers.any());
				org.mockito.Mockito.doAnswer(invocation -> { dispatched.countDown(); return null; }).when(async).dispatch();
				var manager = org.springframework.web.context.request.async.WebAsyncUtils.getAsyncManager(request);
				manager.setAsyncWebRequest(async);
				manager.setTaskExecutor(executor);
				try {
					manager.startCallableProcessing(task);
					assertThat(prepared.await(5, TimeUnit.SECONDS)).isTrue();
					assertThat(logs.events()).isEmpty();
					if (timeoutWins) { timeoutHandlers.forEach(Runnable::run); }
					assertThat(dispatched.await(5, TimeUnit.SECONDS)).isTrue();
					var selected = (ResponseEntity<byte[]>) manager.getConcurrentResult();
					assertThat(selected.getStatusCode().value()).isEqualTo(timeoutWins ? 500 : 200);
                    assertThat(((com.pinpop.placeresolution.application.port.in.HttpOutcome) selected).httpOutcome())
                        .isEqualTo(timeoutWins ? com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.BAD
                            : com.pinpop.placeresolution.application.port.in.HttpOutcome.Result.GOOD);
					assertThat(logs.events()).isEmpty();
					// MVC consumes only the actual async winner. Repeated body access is inert.
					byte[] bytes = selected.getBody();
					assertThat(selected.getBody()).isSameAs(bytes);
					if (timeoutWins) { assertProblem(selected, 500, "INTERNAL_ERROR"); }
					else { assertThat(bytes).isEqualTo(((PlaceResolutionJson.Serialized) PlaceResolutionJson.serialize(ready())).bytes()); }
					release.countDown();
					assertThat(workerFinished.await(5, TimeUnit.SECONDS)).isTrue();
					timeoutHandlers.forEach(Runnable::run);
					completionHandlers.forEach(Runnable::run);
					assertThat(manager.getConcurrentResult()).isSameAs(selected);
					assertThat(logs.messages()).singleElement().asString().contains(
							"outcome=" + (timeoutWins ? "UNEXPECTED" : "SUCCESS"),
							"http_status=" + (timeoutWins ? "500" : "200"));
					logs.assertSafe();
				}
				finally { release.countDown(); }
			}
		}
	}

	@Test
	void mvcConsumesTheSelectedByteResponseWithUnchangedHeadersAndOneTerminal() throws Exception {
		try (var logs = new CapturedPipelineLogs(PlaceCandidateResolutionV2Controller.class)) {
			var response = ready();
			var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(
					controller(command -> new ResolvePlaceCandidatesV2Result.Resolved(response))).build();
			var pending = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
					.post("/api/v2/place-candidate-resolutions").contentType("application/json")
					.content("{\"url\":\"" + CapturedPipelineLogs.URL + "\"}"))
					.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.request().asyncStarted())
					.andReturn();
			var delivered = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(pending))
					.andReturn().getResponse();
			var expected = PlaceResolutionHttpResponses.success(response, response.requestId());
			assertThat(delivered.getStatus()).isEqualTo(200);
			assertThat(delivered.getContentAsByteArray()).isEqualTo(expected.getBody());
			expected.getHeaders().forEach((name, values) -> assertThat(delivered.getHeaders(name)).containsExactlyElementsOf(values));
			assertThat(logs.messages()).singleElement().asString().contains("outcome=SUCCESS", "http_status=200");
			logs.assertSafe();
		}
	}

	@Test
	void loggerFailurePreservesPublicBodyAndPreventsRetryingTheTerminal() throws Exception {
		for (var response : List.of(ready(), acquisitionFailure(), modelFailure(), cacheFailure(false), cacheFailure(true))) {
			AtomicInteger attempts = new AtomicInteger();
			var logger = java.util.logging.Logger.getLogger(PlaceCandidateResolutionV2Controller.class.getName());
			var broken = new java.util.logging.Handler() {
				@Override public void publish(java.util.logging.LogRecord record) { attempts.incrementAndGet(); throw new HostileRuntime(); }
				@Override public void flush() { }
				@Override public void close() { }
			};
			try (var logs = new CapturedPipelineLogs(PlaceCandidateResolutionV2Controller.class)) {
				logger.addHandler(broken);
				try {
					var task = controller(command -> new ResolvePlaceCandidatesV2Result.Resolved(response)).resolve(request());
					var http = (ResponseEntity<byte[]>) task.getCallable().call();
					assertThat(http.getStatusCode().value()).isEqualTo(200);
					assertThat(attempts.get()).isZero();
					assertThat(http.getBody()).isEqualTo(((PlaceResolutionJson.Serialized) PlaceResolutionJson.serialize(response)).bytes());
					interceptor(task).handleTimeout(webRequest(), task.getCallable());
					interceptor(task).afterCompletion(webRequest(), task.getCallable());
					assertThat(attempts.get()).isEqualTo(1);
					logs.assertSafe();
				}
				finally { logger.removeHandler(broken); }
			}
		}
	}

	private static PlaceCandidateResolutionV2Controller controller(ResolvePlaceCandidatesV2UseCase useCase) {
		return new PlaceCandidateResolutionV2Controller(useCase,
				PlaceResolutionRequestDecoderFixture.decoder(),
				new PlaceResolutionHttpRequestContextFactory());
	}

	private static CallableProcessingInterceptor interceptor(WebAsyncTask<?> task) {
		return ReflectionTestUtils.invokeMethod(task, "getInterceptor");
	}

	private static NativeWebRequest webRequest() { return mock(NativeWebRequest.class); }

	private static MockHttpServletRequest request() {
		var request = new MockHttpServletRequest("POST", "/api/v2/place-candidate-resolutions");
		request.setContentType("application/json");
		request.setContent(("{\"url\":\"" + CapturedPipelineLogs.URL + "\"}").getBytes(StandardCharsets.UTF_8));
		request.setUserPrincipal(() -> "R7_FORBIDDEN_PRINCIPAL");
		return request;
	}

	private static void assertProblem(ResponseEntity<byte[]> response, int status, String reason) {
		assertThat(response.getStatusCode().value()).isEqualTo(status);
		assertThat(new String(response.getBody(), StandardCharsets.UTF_8)).contains("\"code\":\"" + reason + "\"")
				.doesNotContain(CapturedPipelineLogs.FORBIDDEN);
	}

	private static final class HostileRuntime extends RuntimeException {
		private HostileRuntime() {
			super(String.join(" ", CapturedPipelineLogs.FORBIDDEN));
			setStackTrace(new StackTraceElement[] {
					new StackTraceElement("R7_FORBIDDEN_STACK", "R7_FORBIDDEN_PROVIDER_ID", "provider", 7) });
		}
	}

	private static PlaceCandidateResolutionResponseV3 acquisitionFailure() {
		var base = ready();
		return new PlaceCandidateResolutionResponseV3(base.schemaVersion(), base.requestId(), base.processingPolicy(),
				base.input(), new Access(AccessDecision.NOT_EVALUATED, PlaceResolutionContract.ACCESS_POLICY_VERSION), null,
				new PlaceCandidateResolutionResponseV3.Acquisition(AcquisitionStatus.FAILED, "APIFY_RUN_FAILED", false, List.of()),
				base.cleanup(), new PlaceCandidateResolutionResponseV3.ContextExtraction(
						PlaceCandidateResolutionResponseV3.ContextExtractionStatus.NOT_STARTED, null, false, List.of(),
						PlaceCandidateResolutionResponseV3.ContextOrigin.NONE),
				null, null, List.of(), null, PlaceCandidateResolutionResponseV3.ResolutionStatus.FAILED,
				PlaceCandidateResolutionResponseV3.ResolutionReasonCode.ACQUISITION_FAILED, List.of(), false);
	}

	private static PlaceCandidateResolutionResponseV3 modelFailure() {
		return terminal(PlaceCandidateResolutionResponseV3.ContextExtractionStatus.INVALID_OUTPUT,
				PlaceCandidateResolutionResponseV3.ResolutionStatus.INVALID_OUTPUT,
				PlaceCandidateResolutionResponseV3.ResolutionReasonCode.GEMINI_INVALID_JSON,
				PlaceCandidateResolutionResponseV3.ContextOrigin.GEMINI_CURRENT_REQUEST, false);
	}

	/** Existing typed inbound outcomes only; this fixture never instantiates cache/JDBC code. */
	private static PlaceCandidateResolutionResponseV3 cacheFailure(boolean integrity) {
		return terminal(integrity ? PlaceCandidateResolutionResponseV3.ContextExtractionStatus.CACHE_INTEGRITY_FAILED
				: PlaceCandidateResolutionResponseV3.ContextExtractionStatus.CACHE_UNAVAILABLE,
				PlaceCandidateResolutionResponseV3.ResolutionStatus.FAILED,
				integrity ? PlaceCandidateResolutionResponseV3.ResolutionReasonCode.SOURCE_CONTEXT_CACHE_INTEGRITY_FAILURE
						: PlaceCandidateResolutionResponseV3.ResolutionReasonCode.SOURCE_CONTEXT_CACHE_UNAVAILABLE,
				PlaceCandidateResolutionResponseV3.ContextOrigin.NONE, !integrity);
	}

	private static PlaceCandidateResolutionResponseV3 terminal(
			PlaceCandidateResolutionResponseV3.ContextExtractionStatus contextStatus,
			PlaceCandidateResolutionResponseV3.ResolutionStatus status,
			PlaceCandidateResolutionResponseV3.ResolutionReasonCode reason,
			PlaceCandidateResolutionResponseV3.ContextOrigin origin, boolean retryable) {
		var base = ready();
		return new PlaceCandidateResolutionResponseV3(base.schemaVersion(), base.requestId(), base.processingPolicy(),
				base.input(), base.access(), base.document(), base.acquisition(), base.cleanup(),
				new PlaceCandidateResolutionResponseV3.ContextExtraction(contextStatus, reason.name(), retryable, List.of(), origin),
				null, null, List.of(), null, status, reason, List.of(), retryable);
	}

	private static PlaceCandidateResolutionResponseV3 ready() {
		String name = "R7_FORBIDDEN_EVIDENCE";
		String caption = name + " R7_FORBIDDEN_CAPTION R7_FORBIDDEN_QUERY";
		var absent = new NullableStringField(null, null, List.of());
		var omitted = new CoverageChannel(CaptionStatus.OMITTED, ChannelOmittedReason.NOT_REQUESTED_BY_SCOPE);
		var candidate = new PlaceCandidate("kc-1-1", "KAKAO", "123", "R7_FORBIDDEN_PLACE",
				null, null, null, null, "서울특별시 마포구 신수동 1", null,
				new BigDecimal("126.941"), new BigDecimal("37.551"), "https://place.map.kakao.com/123", 1,
				CandidateRegionMatch.NOT_CONSTRAINED);
		var lookup = new PlaceLookupResult(PlaceLookupStatus.SINGLE_CANDIDATE, null, List.of(), false,
				1, 1, 0, PlaceResolutionContract.REGION_POLICY_VERSION,
				new RejectionReasonCounts(0, 0, 0, 0, 0, 0), true, List.of(candidate));
		var place = new PlaceContextResolution("pc-1", new NullableStringField(name,
				new Evidence(EvidenceChannel.CAPTION, name, 0, name.length()), List.of()),
				absent, absent, absent, absent, null, RegionStatus.MISSING, lookup);
		return new PlaceCandidateResolutionResponseV3(PlaceResolutionV3Contract.SCHEMA_VERSION,
				"R7_FORBIDDEN_PROVIDER_ID", PlaceResolutionV3Contract.PROCESSING_POLICY,
				new Input("INSTAGRAM", CapturedPipelineLogs.URL, InputRouteKind.POST),
				new Access(AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW, PlaceResolutionContract.ACCESS_POLICY_VERSION),
				new PlaceCandidateResolutionResponseV3.SourceDocument(CapturedPipelineLogs.URL, CapturedPipelineLogs.SHORTCODE,
						ResolvedContentType.POST, new Caption(caption, CaptionStatus.COLLECTED, null, caption.length()),
						new Coverage(CoverageOverall.PARTIAL, new CoverageChannels(
								new CoverageChannel(CaptionStatus.COLLECTED, null), omitted, omitted)),
						new PlaceCandidateResolutionResponseV3.Provenance("APIFY_ACTOR", "apify/instagram-scraper", "3.1.24", "3.1.24",
								PlaceResolutionV3Contract.SOURCE_PROFILE_VERSION, "2026-09-08T00:00:00.000Z"), null),
				new PlaceCandidateResolutionResponseV3.Acquisition(AcquisitionStatus.SUCCEEDED, null, false, List.of()),
				new PlaceCandidateResolutionResponseV3.Cleanup(CleanupStatus.SUCCEEDED, null, false, List.of()),
				new PlaceCandidateResolutionResponseV3.ContextExtraction(PlaceCandidateResolutionResponseV3.ContextExtractionStatus.SUCCEEDED,
						null, false, List.of(), PlaceCandidateResolutionResponseV3.ContextOrigin.GEMINI_CURRENT_REQUEST),
				new CollectionContext(absent, new NullableCountField(null, null, List.of()), new NullableBooleanField(null, null, List.of())),
				new PlaceCandidateResolutionResponseV3.SourcePresentation(
						PlaceCandidateResolutionResponseV3.SourcePresentationStatus.NOT_STATED, null, List.of()),
				List.of(place), "ppsp1.R7_FORBIDDEN_PROOF.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA", PlaceCandidateResolutionResponseV3.ResolutionStatus.READY,
				null, List.of(ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED), false);
	}
}
