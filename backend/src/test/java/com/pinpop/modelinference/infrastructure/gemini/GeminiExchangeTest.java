package com.pinpop.modelinference.infrastructure.gemini;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.extraction.infrastructure.observability.CapturedPipelineLogs;
import org.slf4j.Logger;
import static org.mockito.Mockito.mock;
import java.util.Map;
import java.util.function.BooleanSupplier;

import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.port.out.ModelTransportFailureReason;
import com.pinpop.modelinference.application.port.out.ModelTransportRequest;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import org.junit.jupiter.api.Test;

class GeminiExchangeTest {

	private static final byte[] REQUEST_BODY = "{\"contents\":[]}".getBytes(StandardCharsets.UTF_8);
	private static final String MODEL_ID = "gemini-3.5-flash-lite";

	@Test
	void dispatchesExactlyOneRequestCarryingTheSessionCredentialAndEndpoint() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(200, "{\"candidates\":[]}");

			GeminiExchangeOutcome outcome = exchange(stub, request(stub, Duration.ofSeconds(5)));

			assertThat(outcome).isInstanceOfSatisfying(
					GeminiExchangeOutcome.Delivered.class,
					delivered -> {
						assertThat(delivered.response().statusCode()).isEqualTo(200);
						assertThat(new String(delivered.response().body(), StandardCharsets.UTF_8))
							.isEqualTo("{\"candidates\":[]}");
					});
			assertThat(stub.requests()).hasSize(1);
			GeminiStubServer.RecordedRequest recorded = stub.requests().getFirst();
			assertThat(recorded.method()).isEqualTo("POST");
			assertThat(recorded.uri().getPath())
				.isEqualTo("/v1beta/models/" + MODEL_ID + ":generateContent");
			assertThat(headerValue(recorded, "x-goog-api-key")).isEqualTo("test-credential");
			assertThat(recorded.body()).isEqualTo(REQUEST_BODY);
		}
	}

	@Test
	void theProtocolCeilingMatchesTheHighestProfileOutputCap() {
		assertThat(GeminiProtocol.RESPONSE_BODY_CAP_BYTES)
			.isEqualTo(StructuredPromptProfile.MAX_OUTPUT_BYTES_LIMIT);
	}

	@Test
	void neverRetriesAFailedStatus() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(500, "{}");

			exchange(stub, request(stub, Duration.ofSeconds(5)));

			assertThat(stub.requests()).hasSize(1);
		}
	}

    @Test
    void observesTheActualRateLimitOnceWithoutLeakingTheProviderBody() throws Exception {
        try (var stub = new GeminiStubServer(); var logs = new CapturedPipelineLogs(GeminiExchange.class)) {
            stub.enqueue(429, """
                    {"error":{"code":429,"status":"RESOURCE_EXHAUSTED","message":"R7_FORBIDDEN_PROVIDER_MESSAGE",
                    "details":[{"@type":"type.googleapis.com/google.rpc.QuotaFailure","violations":[
                    {"quotaMetric":"generativelanguage.googleapis.com/generate_content_free_tier_requests"}]},
                    {"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"12.5s"}]}}
                    """);
            var budget = Duration.ofSeconds(5);
            var request = new ModelTransportRequest(snapshot(stub.baseUri(), budget), MODEL_ID,
                    "instruction", "{}", "R7_FORBIDDEN_CAPTION", GeminiProtocol.RESPONSE_BODY_CAP_BYTES,
                    budget, () -> false, (json, verdict) -> { }, null,
                    ModelTransportRequest.RecoveryPolicy.NONE, null, () -> budget, "{}", () -> { },
                    com.pinpop.providerconcurrency.application.port.in.ProviderRoute.PLACE_RESOLUTION);

            assertThat(failureOf(exchange(stub, request)).reason()).isEqualTo(ModelTransportFailureReason.RATE_LIMITED);
            assertThat(stub.requests()).hasSize(1);
            assertThat(logs.messages()).anySatisfy(message -> assertThat(message).contains(
                    "route=PLACE_RESOLUTION", "stage=HTTP event=RATE_LIMITED", "http_status=429",
                    "provider_status=RESOURCE_EXHAUSTED", "quota=REQUESTS", "retry_after_seconds=13"));
            logs.assertSafe();
        }
    }

    @Test void preserves429ObservationWhenHeadersArriveButTheBodyFails()throws Exception{
        for(String variant:List.of("declared","streamed","malformed","truncated")){
            try(var stub=new GeminiStubServer();var logs=new CapturedPipelineLogs(GeminiExchange.class);
                var transport=new JdkGeminiHttpTransport(HttpClient.newHttpClient())){
                if(variant.equals("declared"))stub.enqueueDeclaredLength(429,"{}",GeminiProtocol.RESPONSE_BODY_CAP_BYTES+1L);
                else if(variant.equals("streamed"))stub.enqueueChunked(429,new byte[GeminiProtocol.RESPONSE_BODY_CAP_BYTES+1]);
                else if(variant.equals("truncated"))stub.enqueueDeclaredLength(429,"{",100);
                else stub.enqueue(429,"PRIVATE_PROVIDER_BODY_NOT_JSON");
                var budget=Duration.ofSeconds(2);
                var request=new ModelTransportRequest(snapshot(stub.baseUri(),budget),MODEL_ID,"instruction","{}","private caption",
                    GeminiProtocol.RESPONSE_BODY_CAP_BYTES,budget,()->false,(json,verdict)->{},null,
                    ModelTransportRequest.RecoveryPolicy.NONE,null,()->budget,"{}",()->{},
                    com.pinpop.providerconcurrency.application.port.in.ProviderRoute.PLACE_ENRICHMENT);
                assertThat(stub.baseUri().getHost()).isEqualTo("127.0.0.1");
                var failure=failureOf(new GeminiExchange(transport).send(request,REQUEST_BODY));
                assertThat(failure.reason()).isIn(ModelTransportFailureReason.RESPONSE_TOO_LARGE,
                    ModelTransportFailureReason.RATE_LIMITED,ModelTransportFailureReason.TRANSPORT_FAILED,ModelTransportFailureReason.TIMED_OUT);
                assertThat(stub.requests()).hasSize(1);
                assertThat(logs.messages()).filteredOn(message->message.contains("event=RATE_LIMITED")).as(variant).hasSize(1)
                    .allSatisfy(message->assertThat(message).contains("http_status=429").doesNotContain("PRIVATE_PROVIDER","private caption"));
                logs.assertSafe();
            }
        }
    }

	@Test
	void mapsEveryTransportStatusToItsApprovedDiagnosticCode() throws Exception {
		assertRejects(429, ModelTransportFailureReason.RATE_LIMITED, "GEMINI_RATE_LIMITED", true);
		assertRejects(408, ModelTransportFailureReason.TIMED_OUT, "GEMINI_TIMED_OUT", true);
		assertRejects(504, ModelTransportFailureReason.TIMED_OUT, "GEMINI_TIMED_OUT", true);
		assertRejects(500, ModelTransportFailureReason.TRANSPORT_FAILED, "UPSTREAM_UNAVAILABLE", true);
		assertRejects(503, ModelTransportFailureReason.TRANSPORT_FAILED, "UPSTREAM_UNAVAILABLE", true);
		assertRejects(
				400, ModelTransportFailureReason.TRANSPORT_FAILED, "GEMINI_UNEXPECTED_RESPONSE", false);
		assertRejects(
				403, ModelTransportFailureReason.TRANSPORT_FAILED, "GEMINI_UNEXPECTED_RESPONSE", false);
	}

	@Test
	void rejectsADeclaredBodyBeyondTheResponseCap() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueueDeclaredLength(
					200, "{}", GeminiProtocol.RESPONSE_BODY_CAP_BYTES + 1L);

			assertThat(failureOf(exchange(stub, request(stub, Duration.ofSeconds(5)))))
				.satisfies(failed -> {
					assertThat(failed.reason())
						.isEqualTo(ModelTransportFailureReason.RESPONSE_TOO_LARGE);
					assertThat(failed.providerReasonCode()).isEqualTo("PROVIDER_RESPONSE_TOO_LARGE");
					assertThat(failed.retryable()).isFalse();
				});
		}
	}

	@Test
	void rejectsAStreamedBodyBeyondTheResponseCap() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueueChunked(200, new byte[GeminiProtocol.RESPONSE_BODY_CAP_BYTES + 1]);

			assertThat(failureOf(exchange(stub, request(stub, Duration.ofSeconds(5)))).reason())
				.isEqualTo(ModelTransportFailureReason.RESPONSE_TOO_LARGE);
		}
	}

	@Test
	void appliesTheRemainingBudgetWhenItIsSmallerThanTheConfiguredTimeout() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueueStalledBody(200, 2_000);

			assertThat(failureOf(exchange(stub, request(stub, Duration.ofMillis(80)))))
				.satisfies(failed -> {
					assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.TIMED_OUT);
					assertThat(failed.providerReasonCode()).isEqualTo("GEMINI_TIMED_OUT");
					assertThat(failed.retryable()).isTrue();
				});
		}
	}

	@Test
	void honorsCancellationBeforeDispatchWithoutAnyRequestOrReasonCode() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			ModelTransportRequest request = new ModelTransportRequest(
					snapshot(stub.baseUri(), Duration.ofSeconds(5)),
					MODEL_ID,
					"instruction",
					"{\"type\":\"object\"}",
					"input",
					1024,
					Duration.ofSeconds(5),
					() -> true);

			ModelTransportResult.Failed failed = failureOf(exchange(stub, request));

			assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.CANCELLED);
			assertThat(failed.providerReasonCode()).isNull();
			assertThat(failed.retryable()).isFalse();
			assertThat(stub.requests()).isEmpty();
		}
	}

	@Test
	void honorsAnInterruptedThreadBeforeDispatchAndLeavesTheFlagForItsOwner() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			Thread.currentThread().interrupt();
			try {
				ModelTransportResult.Failed failed =
						failureOf(exchange(stub, request(stub, Duration.ofSeconds(5))));

				assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.CANCELLED);
				assertThat(failed.providerReasonCode()).isNull();
				assertThat(stub.requests()).isEmpty();
				assertThat(Thread.currentThread().isInterrupted()).isTrue();
			}
			finally {
				Thread.interrupted();
			}
		}
	}

	@Test
	void anAbortAfterDispatchKeepsTheLegacyTimeoutClassificationAndRestoresTheFlag() {
		GeminiExchange exchange = new GeminiExchange((request, capBytes) -> {
			throw new InterruptedException("aborted while in flight");
		});

		try {
			ModelTransportResult.Failed failed = failureOf(exchange.send(
					requestTo(URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(5)),
					REQUEST_BODY));

			assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.TIMED_OUT);
			assertThat(failed.providerReasonCode()).isEqualTo("GEMINI_TIMED_OUT");
			assertThat(failed.retryable()).isTrue();
			assertThat(Thread.currentThread().isInterrupted()).isTrue();
		}
		finally {
			Thread.interrupted();
		}
	}

	@Test
	void aConfigurationFaultIsReportedEvenWhenTheCallerAlsoCancelled() {
		GeminiExchange exchange = new GeminiExchange((request, capBytes) -> {
			throw new AssertionError("a rejected request must never reach the transport");
		});

		ModelTransportResult.Failed failed = failureOf(exchange.send(new ModelTransportRequest(
				snapshot(URI.create("https://example.invalid"), Duration.ofSeconds(5)),
				MODEL_ID,
				"instruction",
				"{\"type\":\"object\"}",
				"input",
				1024,
				Duration.ofSeconds(5),
				() -> true), REQUEST_BODY));

		assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.MISCONFIGURED);
	}

	@Test
	void boundsTheResponseByTheProfileOutputCapWhenItIsSmaller() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueueChunked(200, new byte[2_048]);
			ModelTransportRequest request = new ModelTransportRequest(
					snapshot(stub.baseUri(), Duration.ofSeconds(15)),
					MODEL_ID,
					"instruction",
					"{\"type\":\"object\"}",
					"input",
					1_024,
					Duration.ofSeconds(5),
					() -> false);

			ModelTransportResult.Failed failed = failureOf(exchange(stub, request));

			assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.RESPONSE_TOO_LARGE);
			assertThat(failed.providerReasonCode()).isEqualTo("PROVIDER_RESPONSE_TOO_LARGE");
		}
	}

	@Test
	void reportsAnUnreachableProviderAsARetryableTransportFailure() throws Exception {
		URI closedEndpoint;
		try (GeminiStubServer stub = new GeminiStubServer()) {
			closedEndpoint = stub.baseUri();
		}
		try (JdkGeminiHttpTransport transport =
				new JdkGeminiHttpTransport(HttpClient.newHttpClient())) {
			ModelTransportResult.Failed failed = failureOf(new GeminiExchange(transport).send(
					requestTo(closedEndpoint, Duration.ofSeconds(2)), REQUEST_BODY));

			assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.TRANSPORT_FAILED);
			assertThat(failed.providerReasonCode()).isEqualTo("UPSTREAM_UNAVAILABLE");
			assertThat(failed.retryable()).isTrue();
		}
	}

	@Test
	void refusesADestinationOrModelIdentifierThatWasNeverApprovedAsATypedFailure() {
		GeminiExchange exchange = new GeminiExchange((request, capBytes) -> {
			throw new AssertionError("a rejected request must never reach the transport");
		});

		for (ModelTransportRequest rejected : new ModelTransportRequest[] {
				requestTo(URI.create("https://example.invalid"), Duration.ofSeconds(1)),
				modelRequest("../../other"),
				modelRequest("model/child"),
				modelRequest("a".repeat(65))
		}) {
			ModelTransportResult.Failed failed = failureOf(exchange.send(rejected, REQUEST_BODY));

			assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.MISCONFIGURED);
			assertThat(failed.providerReasonCode()).isNull();
			assertThat(failed.retryable()).isFalse();
		}
	}

	@Test
	void mapsAnUninterpretableResponseFramingToTheUnexpectedResponseCode() {
		GeminiExchange exchange = new GeminiExchange((request, capBytes) -> {
			throw new GeminiProtocolException();
		});

		ModelTransportResult.Failed failed = failureOf(exchange.send(
				requestTo(URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(1)), REQUEST_BODY));

		assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.TRANSPORT_FAILED);
		assertThat(failed.providerReasonCode()).isEqualTo("GEMINI_UNEXPECTED_RESPONSE");
		assertThat(failed.retryable()).isFalse();
	}

	@Test
	void appliesTheConfiguredTimeoutWhenItIsSmallerThanTheRemainingBudget() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueueStalledBody(200, 2_000);
			ModelTransportRequest request = new ModelTransportRequest(
					snapshot(stub.baseUri(), Duration.ofMillis(80)),
					MODEL_ID,
					"instruction",
					"{\"type\":\"object\"}",
					"input",
					1024,
					Duration.ofSeconds(20),
					() -> false);

			ModelTransportResult.Failed failed = failureOf(exchange(stub, request));

			assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.TIMED_OUT);
			assertThat(failed.providerReasonCode()).isEqualTo("GEMINI_TIMED_OUT");
		}
	}

	@Test
	void deliversABodyExactlyAtTheResponseCapUnchanged() throws Exception {
		byte[] body = new byte[GeminiProtocol.RESPONSE_BODY_CAP_BYTES];
		java.util.Arrays.fill(body, (byte) 'x');
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueueChunked(200, body);

			GeminiExchangeOutcome outcome = exchange(stub, request(stub, Duration.ofSeconds(5)));

			assertThat(outcome).isInstanceOfSatisfying(
					GeminiExchangeOutcome.Delivered.class,
					delivered -> assertThat(delivered.response().body()).isEqualTo(body));
		}
	}

	@Test
	void preservesAMultibyteBodyByteForByte() throws Exception {
		String body = "{\"text\":\"성수동 카페 ☕ résumé\"}";
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(200, body);

			GeminiExchangeOutcome outcome = exchange(stub, request(stub, Duration.ofSeconds(5)));

			assertThat(outcome).isInstanceOfSatisfying(
					GeminiExchangeOutcome.Delivered.class,
					delivered -> assertThat(delivered.response().body())
						.isEqualTo(body.getBytes(StandardCharsets.UTF_8)));
		}
	}

	@Test
	void httpFailureLogsOnlyTypedMetadataAndPreservesStatusRetryabilityAndOneCall() {
		for (int status : new int[] { 200, 400, 403, 408, 429, 500, 504 }) {
			AtomicInteger calls = new AtomicInteger();
			try (var logs = new CapturedPipelineLogs(GeminiExchange.class)) {
				var exchange = new GeminiExchange((request, cap) -> {
					calls.incrementAndGet();
					return new GeminiBoundedResponse(status,
							String.join(" ", CapturedPipelineLogs.FORBIDDEN).getBytes(StandardCharsets.UTF_8));
				});
				var outcome = exchange.send(requestTo(URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(5)),
						"R7_FORBIDDEN_PROMPT".getBytes(StandardCharsets.UTF_8));
				assertThat(calls.get()).isEqualTo(1);
				assertThat(logs.events()).hasSize(2);
				assertThat(logs.messages().getFirst()).contains("stage=DISPATCH", "outcome=STARTED");
				assertThat(logs.messages().getLast()).contains("stage=HTTP", "http_status=" + status);
				if (status == 200) {
					assertThat(outcome).isInstanceOf(GeminiExchangeOutcome.Delivered.class);
				}
				else {
					assertThat(failureOf(outcome).retryable()).isEqualTo(status == 408 || status == 429 || status >= 500);
				}
				logs.assertSafe();
			}
		}
	}

	@Test
	void optInErrorBodyProducesOnlyClosedCategoriesAndBoundedShapeWithoutChangingFailure() {
		for (int status : new int[] { 400, 403, 429, 500 }) {
			AtomicInteger calls = new AtomicInteger();
			String providerStatus = switch (status) {
				case 400 -> "INVALID_ARGUMENT";
				case 403 -> "PERMISSION_DENIED";
				case 429 -> "RESOURCE_EXHAUSTED";
				default -> "INTERNAL";
			};
			String body = "{\"error\":{\"code\":" + status + ",\"status\":\""
					+ providerStatus + "\",\"message\":\"Invalid value at "
					+ "'generation_config.response_json_schema.properties.place': "
					+ "R7_FORBIDDEN_PROVIDER_MESSAGE\"}}";
			try (var logs = new CapturedPipelineLogs(GeminiExchange.class)) {
				var exchange = new GeminiExchange((wire, cap) -> {
					calls.incrementAndGet();
					return new GeminiBoundedResponse(status, body.getBytes(StandardCharsets.UTF_8));
				});
				var failure = failureOf(exchange.send(diagnosticRequest(), REQUEST_BODY));
				assertThat(calls.get()).isEqualTo(1);
				assertThat(failure.retryable()).isEqualTo(status == 429 || status == 500);
				assertThat(failure.providerReasonCode()).isEqualTo(switch (status) {
					case 429 -> "GEMINI_RATE_LIMITED";
					case 500 -> "UPSTREAM_UNAVAILABLE";
					default -> "GEMINI_UNEXPECTED_RESPONSE";
				});
				assertThat(logs.messages()).hasSize(2);
				assertThat(logs.messages().getLast()).contains(
						"diagnosticId=59ff8e1b-ab5f-4ba3-95a5-b0d240797e92",
						"provider_error_status=" + providerStatus,
						"provider_error_field=RESPONSE_JSON_SCHEMA",
						"provider_error_parse=CLASSIFIED",
						"inputTextUtf8Bytes=20", "schemaPropertyCount=0");
				for (var event : logs.events()) {
					assertThat(event.message()).doesNotContain(CapturedPipelineLogs.FORBIDDEN);
					assertThat(event.formattedMessage()).doesNotContain(CapturedPipelineLogs.FORBIDDEN);
					assertThat(event.throwable()).isNull();
					for (Object argument : event.arguments()) {
						assertThat(argument == null || argument instanceof Enum<?> || argument instanceof Number
								|| argument instanceof Boolean
								|| "59ff8e1b-ab5f-4ba3-95a5-b0d240797e92".equals(argument))
								.isTrue();
					}
				}
			}
		}
	}

	@Test
	void flagOffDoesNotInspectOrReportProviderErrorBody() {
		try (var logs = new CapturedPipelineLogs(GeminiExchange.class)) {
			var exchange = new GeminiExchange((wire, cap) -> new GeminiBoundedResponse(400,
					"{\"error\":{\"code\":400,\"status\":\"INVALID_ARGUMENT\",\"message\":\"Invalid value at 'contents'\"}}"
						.getBytes(StandardCharsets.UTF_8)));
			failureOf(exchange.send(requestTo(URI.create("http://127.0.0.1:8081"),
					Duration.ofSeconds(5)), REQUEST_BODY));
			assertThat(logs.messages().getLast()).contains("stage=HTTP", "http_status=400")
					.doesNotContain("diagnosticId=", "provider_error_", "schemaPropertyCount=");
		}
	}

	@Test
	void transportAndLoggerExceptionsDoNotLeakAndNeverCauseAnotherCall() {
		Logger broken = mock(Logger.class, invocation -> {
			if (invocation.getMethod().getName().equals("info")) {
				throw new IllegalStateException("R7_FORBIDDEN_PROVIDER_MESSAGE");
			}
			return null;
		});
		for (boolean brokenLogger : List.of(false, true)) {
			AtomicInteger calls = new AtomicInteger();
			GeminiHttpTransport http = (request, cap) -> {
				calls.incrementAndGet();
				throw new IOException(String.join(" ", CapturedPipelineLogs.FORBIDDEN));
			};
			try (var logs = new CapturedPipelineLogs(GeminiExchange.class)) {
				var exchange = brokenLogger ? new GeminiExchange(http, broken) : new GeminiExchange(http);
				var failure = failureOf(exchange.send(
						requestTo(URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(5)), REQUEST_BODY));
				assertThat(failure.reason()).isEqualTo(ModelTransportFailureReason.TRANSPORT_FAILED);
				assertThat(failure.providerReasonCode()).isEqualTo("UPSTREAM_UNAVAILABLE");
				assertThat(failure.retryable()).isTrue();
				assertThat(calls.get()).isEqualTo(1);
				if (!brokenLogger) {
					assertThat(logs.events()).hasSize(2);
					logs.assertSafe();
				}
			}
		}
	}

	@Test
	void cancellationBeforeDispatchDoesNotInventAnHttpObservation() {
		try (var logs = new CapturedPipelineLogs(GeminiExchange.class)) {
			var request = new ModelTransportRequest(
					snapshot(URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(5)), MODEL_ID,
					"R7_FORBIDDEN_PROMPT", "{\"type\":\"object\"}", "R7_FORBIDDEN_CAPTION", 1024,
					Duration.ofSeconds(5), () -> true);
			var exchange = new GeminiExchange((wire, cap) -> { throw new AssertionError("must not call"); });
			assertThat(failureOf(exchange.send(request, REQUEST_BODY)).reason()).isEqualTo(ModelTransportFailureReason.CANCELLED);
			assertThat(logs.messages()).singleElement().asString().contains("stage=DISPATCH", "outcome=REJECTED");
			logs.assertSafe();
		}
	}

	private static ModelTransportRequest modelRequest(String modelId) {
		return new ModelTransportRequest(
				snapshot(GeminiProtocol.PRODUCTION_BASE_URI, Duration.ofSeconds(1)),
				modelId,
				"instruction",
				"{\"type\":\"object\"}",
				"input",
				1024,
				Duration.ofSeconds(1),
				() -> false);
	}

	private static void assertRejects(
			int status,
			ModelTransportFailureReason reason,
			String providerReasonCode,
			boolean retryable) throws IOException {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(status, "{}");

			ModelTransportResult.Failed failed =
					failureOf(exchange(stub, request(stub, Duration.ofSeconds(5))));

			assertThat(failed.reason()).as("status %d", status).isEqualTo(reason);
			assertThat(failed.providerReasonCode()).as("status %d", status)
				.isEqualTo(providerReasonCode);
			assertThat(failed.retryable()).as("status %d", status).isEqualTo(retryable);
		}
	}


    @Test void timingCallbackIsAfterTheFenceAndBeforeTheRealLoopbackSend() throws Exception {
        try(var stub=new GeminiStubServer()) {
            stub.enqueue(200,"{}");var order=new java.util.ArrayList<String>();
            var request=timedRequest(stub,()->{order.add("beforeDispatch");return Duration.ofSeconds(5);},()->{
                assertThat(stub.requests()).isEmpty();order.add("physicalInvocation");
            });
            assertThat(exchange(stub,request)).isInstanceOf(GeminiExchangeOutcome.Delivered.class);
            assertThat(order).containsExactly("beforeDispatch","physicalInvocation");assertThat(stub.requests()).hasSize(1);
            assertThat(stub.requests().getFirst().headers().keySet()).noneMatch(k->k.contains("job")||k.contains("attempt"));
        }
    }
    @Test void fenceRejectionNeverEmitsATimingDispatchAndBrokenCallbackNeverReplays() throws Exception {
        try(var stub=new GeminiStubServer()) {
            var observed=new AtomicInteger();
            org.assertj.core.api.Assertions.assertThatThrownBy(()->exchange(stub,timedRequest(stub,()->{throw new java.util.concurrent.CancellationException();},observed::incrementAndGet)))
                    .isInstanceOf(java.util.concurrent.CancellationException.class);
            assertThat(observed).hasValue(0);assertThat(stub.requests()).isEmpty();
            stub.enqueue(200,"{}");
            assertThat(exchange(stub,timedRequest(stub,()->Duration.ofSeconds(5),()->{observed.incrementAndGet();throw new IllegalStateException("private-sentinel");}))).isInstanceOf(GeminiExchangeOutcome.Delivered.class);
            assertThat(observed).hasValue(1);assertThat(stub.requests()).hasSize(1);
        }
    }
    private static ModelTransportRequest timedRequest(GeminiStubServer stub,java.util.function.Supplier<Duration> before,Runnable timing) {
        var old=request(stub,Duration.ofSeconds(5));
        return new ModelTransportRequest(old.snapshot(),old.modelId(),old.systemInstruction(),old.responseSchemaJson(),old.inputText(),old.maxOutputBytes(),
                old.remainingBudget(),old.cancellation(),old.outputObserver(),old.diagnosticId(),old.recoveryPolicy(),old.outputArrayLimit(),before,old.acceptanceSchemaJson(),timing);
    }
	private static GeminiExchangeOutcome exchange(
			GeminiStubServer stub, ModelTransportRequest request) {
		try (JdkGeminiHttpTransport transport =
				new JdkGeminiHttpTransport(HttpClient.newHttpClient())) {
			return new GeminiExchange(new LoopbackOnlyGeminiHttpTransport(transport))
					.send(request, REQUEST_BODY);
		}
	}

	private static ModelTransportResult.Failed failureOf(GeminiExchangeOutcome outcome) {
		assertThat(outcome).isInstanceOf(GeminiExchangeOutcome.Rejected.class);
		return ((GeminiExchangeOutcome.Rejected) outcome).failure();
	}

	private static ModelTransportRequest request(GeminiStubServer stub, Duration budget) {
		return requestTo(stub.baseUri(), budget);
	}

	private static ModelTransportRequest requestTo(URI baseUri, Duration budget) {
		return new ModelTransportRequest(
				snapshot(baseUri, Duration.ofSeconds(15)),
				MODEL_ID,
				"instruction",
				"{\"type\":\"object\"}",
				"input",
				GeminiProtocol.RESPONSE_BODY_CAP_BYTES,
				budget,
				(BooleanSupplier) () -> false);
	}

	private static ModelTransportRequest diagnosticRequest() {
		return new ModelTransportRequest(
				snapshot(URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(15)),
				MODEL_ID, "instruction", "{\"type\":\"object\"}",
				"R7_FORBIDDEN_CAPTION", GeminiProtocol.RESPONSE_BODY_CAP_BYTES,
				Duration.ofSeconds(5), () -> false, (json, verdict) -> { },
				"59ff8e1b-ab5f-4ba3-95a5-b0d240797e92");
	}

	private static ModelProviderSnapshot snapshot(URI baseUri, Duration requestTimeout) {
		return new ModelProviderSnapshot("test-credential", baseUri, requestTimeout);
	}

	private static String headerValue(GeminiStubServer.RecordedRequest request, String name) {
		for (Map.Entry<String, List<String>> header : request.headers().entrySet()) {
			if (header.getKey().equalsIgnoreCase(name)) {
				return header.getValue().getFirst();
			}
		}
		return null;
	}
}
