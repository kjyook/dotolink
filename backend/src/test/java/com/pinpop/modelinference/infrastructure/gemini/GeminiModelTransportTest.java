package com.pinpop.modelinference.infrastructure.gemini;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.extraction.infrastructure.observability.CapturedPipelineLogs;
import org.slf4j.Logger;
import static org.mockito.Mockito.mock;

import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.port.out.ModelTokenUsage;
import com.pinpop.modelinference.application.port.out.ModelTransport;
import com.pinpop.modelinference.application.port.out.ModelTransportFailureReason;
import com.pinpop.modelinference.application.port.out.ModelTransportRequest;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exercises the composed adapter against a loopback stub. No test here contacts a real provider
 * or supplies a real credential.
 */
class GeminiModelTransportTest {

	private static final String SCHEMA = """
			{"type":"object","additionalProperties":false,"required":["sku"],\
			"properties":{"sku":{"type":"string"}}}""";

	private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @Test void explicitAcceptancePreservesOptionalShapeButWireKeepsGenerationSchema() throws Exception {
        try (GeminiStubServer stub = new GeminiStubServer(); GeminiHttpTransport http = new LoopbackOnlyGeminiHttpTransport(new JdkGeminiHttpTransport(HttpClient.newHttpClient()))) {
            stub.enqueue(200,envelope("{\\\"sku\\\":7}"));
            var transport=new GeminiModelTransport(new GeminiExchange(http),new NetworkntModelOutputSchemaValidator(),objectMapper);
            var request=new ModelTransportRequest(new ModelProviderSnapshot("test-credential",stub.baseUri(),Duration.ofSeconds(5)),
                "gemini-3.5-flash-lite","system",SCHEMA,"input",4096,Duration.ofSeconds(5),()->false,(json,verdict)->{},null,
                ModelTransportRequest.RecoveryPolicy.NONE,null,()->Duration.ofSeconds(5),"{\"type\":\"object\"}");
            assertThat(transport.send(request)).isInstanceOf(ModelTransportResult.Succeeded.class);
            assertThat(stub.requests()).hasSize(1);
            assertThat(objectMapper.readTree(stub.requests().getFirst().body()).at("/generationConfig/responseJsonSchema")).isEqualTo(objectMapper.readTree(SCHEMA));
        }
    }
    @Test void invalidAcceptanceNeverDispatchesAndNonobjectOrMalformedRootStillFails() {
        var dispatches=new AtomicInteger();
        var transport=new GeminiModelTransport(new GeminiExchange((wire,cap)->{dispatches.incrementAndGet();return new GeminiBoundedResponse(200,envelope("[]").getBytes(StandardCharsets.UTF_8));}),new NetworkntModelOutputSchemaValidator(),objectMapper);
        for(String acceptance:java.util.List.of("{\"type\":123}","{\"$ref\":\"https://example.test/schema\"}")) {
            var base=sentinelRequest(SCHEMA);
            var request=new ModelTransportRequest(base.snapshot(),base.modelId(),base.systemInstruction(),SCHEMA,base.inputText(),4096,base.remainingBudget(),base.cancellation(),base.outputObserver(),null,base.recoveryPolicy(),base.outputArrayLimit(),base.beforeDispatch(),acceptance);
            assertThat(failureOf(transport.send(request)).reason()).isEqualTo(ModelTransportFailureReason.MISCONFIGURED);
        }
        assertThat(dispatches).hasValue(0);
        var base=sentinelRequest(SCHEMA);
        var request=new ModelTransportRequest(base.snapshot(),base.modelId(),base.systemInstruction(),SCHEMA,base.inputText(),4096,base.remainingBudget(),base.cancellation(),base.outputObserver(),null,base.recoveryPolicy(),base.outputArrayLimit(),base.beforeDispatch(),"{\"type\":\"object\"}");
        assertThat(failureOf(transport.send(request)).providerReasonCode()).isEqualTo("GEMINI_SCHEMA_MISMATCH");
        assertThat(dispatches).hasValue(1);
    }

	@Test
	void refusesAnUnenforceableSchemaBeforeSpendingAProviderCall() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			ModelTransportResult.Failed failed = failureOf(send(stub, "{\"type\":123}"));

			assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.MISCONFIGURED);
			assertThat(failed.providerReasonCode()).isNull();
			assertThat(failed.retryable()).isFalse();
			assertThat(failed.tokenUsage()).isEqualTo(ModelTokenUsage.absent());
			assertThat(stub.requests()).isEmpty();
		}
	}

	@Test
	void deliversModelTextThatAlreadySatisfiesTheRequestedSchema() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(200, envelope("{\\\"sku\\\":\\\"a-1\\\"}"));

			ModelTransportResult result = send(stub, SCHEMA);

			assertThat(result).isInstanceOfSatisfying(
					ModelTransportResult.Succeeded.class,
					succeeded -> {
						assertThat(succeeded.modelJson()).isEqualTo("{\"sku\":\"a-1\"}");
						assertThat(succeeded.tokenUsage()).isEqualTo(new ModelTokenUsage(4L, 2L, 6L, null));
					});
			assertThat(stub.requests()).hasSize(1);
		}
	}

	@Test
	void separatesOutputThatIsNotJsonFromOutputThatViolatesTheSchema() throws Exception {
		assertRejectsDeliveredText("not json", "GEMINI_INVALID_JSON");
		assertRejectsDeliveredText("{\\\"sku\\\":", "GEMINI_INVALID_JSON");
		assertRejectsDeliveredText("{\\\"sku\\\":7}", "GEMINI_SCHEMA_MISMATCH");
		assertRejectsDeliveredText("{\\\"other\\\":\\\"a-1\\\"}", "GEMINI_SCHEMA_MISMATCH");
	}

	@Test
	void reportsTheTokensOfARejectedResponseSoItsCallStaysCounted() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(200, envelope("{\\\"sku\\\":7}"));

			assertThat(failureOf(send(stub, SCHEMA)).tokenUsage())
				.isEqualTo(new ModelTokenUsage(4L, 2L, 6L, null));
		}
	}

	@Test
	void passesAtransportLevelRejectionThroughUntouchedAndNeverRetriesIt() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(429, "{}");

			ModelTransportResult.Failed failed = failureOf(send(stub, SCHEMA));

			assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.RATE_LIMITED);
			assertThat(failed.providerReasonCode()).isEqualTo("GEMINI_RATE_LIMITED");
			assertThat(failed.retryable()).isTrue();
			assertThat(stub.requests()).hasSize(1);
		}
	}

	@Test
	void sendsTheApprovedRequestBodyCarryingTheCallersOwnSchema() throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(200, envelope("{\\\"sku\\\":\\\"a-1\\\"}"));

			send(stub, SCHEMA);

			String body = new String(
					stub.requests().getFirst().body(), StandardCharsets.UTF_8);
			assertThat(body).contains("\"responseJsonSchema\":" + SCHEMA);
			assertThat(body).contains("\"text\":\"input text\"");
			assertThat(body).startsWith("{\"store\":false,");
		}
	}

	@Test
	void emitsEveryClosedEnvelopeCategoryWithOneTerminalAndNoProviderContent() {
		for (var fixture : GeminiResponseEnvelopeTest.diagnosticCases()) {
			AtomicInteger calls = new AtomicInteger();
			try (var logs = new CapturedPipelineLogs(GeminiExchange.class, GeminiModelTransport.class)) {
				var transport = new GeminiModelTransport(new GeminiExchange((request, cap) -> {
					calls.incrementAndGet();
					return new GeminiBoundedResponse(200, fixture.body().getBytes(StandardCharsets.UTF_8));
				}), new NetworkntModelOutputSchemaValidator(), this.objectMapper);
				var result = transport.send(sentinelRequest(SCHEMA));
				fixture.assertPublicResult(result);
				assertThat(calls.get()).isEqualTo(1);
				assertThat(logs.messages().stream().filter(m -> m.contains("stage=TERMINAL"))).hasSize(1);
				assertThat(logs.messages().stream().filter(m -> m.contains("stage=ENVELOPE")))
						.singleElement().asString().contains("diagnostic=" + fixture.category());
				assertThat(logs.messages().stream().filter(m -> m.contains("stage=SCHEMA")))
						.hasSize(fixture.failure() == null ? 1 : 0);
				logs.assertSafe();
			}
		}
	}

	@Test
	void observesSchemaAndTerminalWithoutLeakingModelOutputOrUnboundedTokenCounts() {
		String modelText = String.join(" ", CapturedPipelineLogs.FORBIDDEN);
		try (var logs = new CapturedPipelineLogs(GeminiModelTransport.class)) {
			var transport = new GeminiModelTransport(new GeminiExchange((request, cap) ->
					new GeminiBoundedResponse(200, envelope(modelText)
							.replace("\"totalTokenCount\":6", "\"totalTokenCount\":9223372036854775807")
							.getBytes(StandardCharsets.UTF_8))),
					new NetworkntModelOutputSchemaValidator(), this.objectMapper);
			var failed = failureOf(transport.send(sentinelRequest(SCHEMA)));
			assertThat(failed.providerReasonCode()).isEqualTo("GEMINI_INVALID_JSON");
			assertThat(failed.retryable()).isFalse();
			assertThat(failed.tokenUsage().totalTokenCount()).isEqualTo(Long.MAX_VALUE);
			assertThat(logs.messages()).anySatisfy(m -> assertThat(m)
					.contains("stage=SCHEMA", "schema=MALFORMED_JSON", "tokens=1000000"));
			logs.assertSafe();
		}
	}

	@Test
	void failingLoggersPreserveSuccessTypedFailuresAndZeroOrOneCall() {
		Logger throwing = mock(Logger.class, invocation -> {
			if (invocation.getMethod().getName().equals("info")) {
				throw new IllegalStateException(String.join(" ", CapturedPipelineLogs.FORBIDDEN));
			}
			return null;
		});
		for (var fixture : GeminiResponseEnvelopeTest.diagnosticCases()) {
			AtomicInteger calls = new AtomicInteger();
			var transport = new GeminiModelTransport(new GeminiExchange((request, cap) -> {
				calls.incrementAndGet();
				return new GeminiBoundedResponse(200, fixture.body().getBytes(StandardCharsets.UTF_8));
			}, throwing), new NetworkntModelOutputSchemaValidator(), this.objectMapper, throwing);
			fixture.assertPublicResult(transport.send(sentinelRequest(SCHEMA)));
			assertThat(calls.get()).isEqualTo(1);
			var failed = failureOf(transport.send(sentinelRequest("{\"type\":123}")));
			assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.MISCONFIGURED);
			assertThat(calls.get()).isEqualTo(1);
		}
	}


    @Test void observesOneDispatchAndOneCostEvenWhenOutputValidationFails() {
        try(var metrics=new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            var transport=costTransport(metrics,(wire,cap)->new GeminiBoundedResponse(200,costEnvelope("{\"sku\":7}","{\"promptTokenCount\":1200,\"cachedContentTokenCount\":200,\"candidatesTokenCount\":100,\"thoughtsTokenCount\":50,\"totalTokenCount\":1350}")));
            assertThat(metrics.count("pinpop.provider.dispatches","provider","gemini")).isZero();
            assertThat(metrics.registry.find("pinpop.provider.dispatches").counter()).isNotNull();
            assertThat(transport.send(costRequest(()->false))).isInstanceOf(ModelTransportResult.Failed.class);
            assertThat(metrics.count("pinpop.provider.dispatches","provider","gemini")).isEqualTo(1);
            assertThat(metrics.count("pinpop.provider.attempt.results","provider","gemini","outcome","invalid_response")).isEqualTo(1);
            assertThat(metrics.count("pinpop.provider.usage.units","provider","gemini","unit","input_uncached_token")).isEqualTo(1000);
            assertThat(metrics.count("pinpop.provider.estimated.cost.usd","provider","gemini")).isCloseTo(0.000681,org.assertj.core.data.Offset.offset(1e-12));
            assertThat(metrics.count("pinpop.provider.cost.observations","provider","gemini","state","estimated")).isEqualTo(1);
            assertThat(metrics.scrape()).doesNotContain("R7_FORBIDDEN_PROMPT","R7_FORBIDDEN_CREDENTIAL","R7_FORBIDDEN_SCHEMA","tokens=");
        }
    }
    @Test void optionalUsageNeverChangesBusinessOutputAndInvalidFieldsDoNotInferZero() {
        for(String usage:java.util.List.of(
                "{\"promptTokenCount\":4,\"cachedContentTokenCount\":0,\"candidatesTokenCount\":2}",
                "{\"promptTokenCount\":4,\"cachedContentTokenCount\":5,\"candidatesTokenCount\":2,\"thoughtsTokenCount\":0}",
                "{\"promptTokenCount\":4,\"cachedContentTokenCount\":-1,\"candidatesTokenCount\":2,\"totalTokenCount\":6}",
                "{\"promptTokenCount\":4,\"candidatesTokenCount\":2}",
                "{\"promptTokenCount\":4,\"cachedContentTokenCount\":null,\"candidatesTokenCount\":2,\"totalTokenCount\":6}",
                "{\"promptTokenCount\":4,\"cachedContentTokenCount\":\"0\",\"candidatesTokenCount\":2,\"totalTokenCount\":6}",
                "{\"promptTokenCount\":4,\"cachedContentTokenCount\":0,\"candidatesTokenCount\":2,\"thoughtsTokenCount\":\"0\",\"totalTokenCount\":6}",
                "{\"promptTokenCount\":4,\"cachedContentTokenCount\":0,\"candidatesTokenCount\":2,\"thoughtsTokenCount\":0,\"totalTokenCount\":9}")) {
            try(var metrics=new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
                var transport=costTransport(metrics,(wire,cap)->new GeminiBoundedResponse(200,costEnvelope("{\"sku\":\"a\"}",usage)));
                assertThat(transport.send(costRequest(()->false))).isInstanceOf(ModelTransportResult.Succeeded.class);
                assertThat(metrics.count("pinpop.provider.cost.observations","provider","gemini","state","missing_usage")).as(usage).isEqualTo(1);
                assertThat(metrics.count("pinpop.provider.estimated.cost.usd","provider","gemini")).isZero();
                assertThat(metrics.count("pinpop.provider.usage.units","provider","gemini","unit","output_token")).isEqualTo(2);
            }
        }
        for(String usage:java.util.List.of(
                "{\"promptTokenCount\":4,\"cachedContentTokenCount\":0,\"candidatesTokenCount\":2,\"totalTokenCount\":6}",
                "{\"promptTokenCount\":4,\"candidatesTokenCount\":2,\"totalTokenCount\":6}",
                "{\"promptTokenCount\":4,\"candidatesTokenCount\":2,\"thoughtsTokenCount\":0,\"totalTokenCount\":6}")) {
            try(var metrics=new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
                var transport=costTransport(metrics,(wire,cap)->new GeminiBoundedResponse(200,costEnvelope("{\"sku\":\"a\"}",usage)));
                assertThat(transport.send(costRequest(()->false))).isInstanceOf(ModelTransportResult.Succeeded.class);
                assertThat(metrics.count("pinpop.provider.cost.observations","state","estimated")).as(usage).isEqualTo(1);
                assertThat(metrics.count("pinpop.provider.cost.observations","state","missing_usage")).isZero();
                assertThat(metrics.count("pinpop.provider.usage.units","unit","input_uncached_token")).isEqualTo(4);
                assertThat(metrics.count("pinpop.provider.usage.units","unit","input_cached_token")).isZero();
                assertThat(metrics.count("pinpop.provider.estimated.cost.usd","provider","gemini")).isCloseTo(0.0000062,org.assertj.core.data.Offset.offset(1e-12));
            }
        }
    }
    @Test void preDispatchCancellationIsZeroAndRepeatedAttemptsHaveDistinctResults() {
        try(var metrics=new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
            var calls=new AtomicInteger();
            var transport=costTransport(metrics,(wire,cap)->{
                if(calls.incrementAndGet()==1) throw new java.net.http.HttpTimeoutException("synthetic");
                return new GeminiBoundedResponse(429,new byte[0]);
            });
            transport.send(costRequest(()->true));
            assertThat(metrics.count("pinpop.provider.dispatches")).isZero();
            assertThat(metrics.count("pinpop.provider.cost.observations")).isZero();
            transport.send(costRequest(()->false));transport.send(costRequest(()->false));
            assertThat(metrics.count("pinpop.provider.dispatches")).isEqualTo(2);
            assertThat(metrics.count("pinpop.provider.attempt.results","outcome","timeout")).isEqualTo(1);
            assertThat(metrics.count("pinpop.provider.attempt.results","outcome","http_error")).isEqualTo(1);
            assertThat(metrics.count("pinpop.provider.cost.observations","state","missing_usage")).isEqualTo(2);
        }
    }
    private GeminiModelTransport costTransport(com.pinpop.opsobservability.fixture.ProviderMetricsFixture metrics,GeminiHttpTransport transport) {
        return new GeminiModelTransport(new GeminiExchange(transport),new NetworkntModelOutputSchemaValidator(),this.objectMapper,
                metrics.observer(com.pinpop.modelinference.application.port.out.ProviderUsageObserver.class,"gemini"));
    }
    private static ModelTransportRequest costRequest(java.util.function.BooleanSupplier cancellation) {
        return new ModelTransportRequest(new ModelProviderSnapshot("R7_FORBIDDEN_CREDENTIAL",URI.create("http://127.0.0.1:8081"),Duration.ofSeconds(5)),
                "gemini-3.5-flash-lite","R7_FORBIDDEN_PROMPT",SCHEMA,"R7_FORBIDDEN_PRIVATE_BODY",4096,Duration.ofSeconds(5),cancellation);
    }
    private byte[] costEnvelope(String model,String usage) {
        var root=this.objectMapper.createObjectNode();root.set("usageMetadata",this.objectMapper.readTree(usage));
        var candidate=this.objectMapper.createObjectNode();candidate.put("finishReason","STOP");
        var content=this.objectMapper.createObjectNode();var parts=this.objectMapper.createArrayNode();parts.add(this.objectMapper.createObjectNode().put("text",model));
        content.set("parts",parts);candidate.set("content",content);var candidates=this.objectMapper.createArrayNode();candidates.add(candidate);root.set("candidates",candidates);
        return this.objectMapper.writeValueAsBytes(root);
    }

	private static ModelTransportRequest sentinelRequest(String schema) {
		return new ModelTransportRequest(
				new ModelProviderSnapshot("R7_FORBIDDEN_CREDENTIAL",
						URI.create("http://127.0.0.1:8081"), Duration.ofSeconds(5)),
				"R7_FORBIDDEN_PROVIDER_ID", "R7_FORBIDDEN_PROMPT",
				schema.replace("\"type\":\"object\"", "\"description\":\"R7_FORBIDDEN_SCHEMA\",\"type\":\"object\""),
				String.join(" ", CapturedPipelineLogs.FORBIDDEN), 1024, Duration.ofSeconds(5), () -> false);
	}

	private void assertRejectsDeliveredText(String modelText, String providerReasonCode)
			throws Exception {
		try (GeminiStubServer stub = new GeminiStubServer()) {
			stub.enqueue(200, envelope(modelText));

			ModelTransportResult.Failed failed = failureOf(send(stub, SCHEMA));

			assertThat(failed.reason()).isEqualTo(ModelTransportFailureReason.INVALID_OUTPUT);
			assertThat(failed.providerReasonCode()).isEqualTo(providerReasonCode);
			assertThat(failed.retryable()).isFalse();
			assertThat(stub.requests()).hasSize(1);
		}
	}

	private static String envelope(String modelText) {
		return """
				{"usageMetadata":{"promptTokenCount":4,"candidatesTokenCount":2,"totalTokenCount":6},\
				"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":\""""
				+ modelText + "\"}]}}]}";
	}

	private ModelTransportResult send(GeminiStubServer stub, String responseSchemaJson) {
		try (GeminiHttpTransport httpTransport = new LoopbackOnlyGeminiHttpTransport(
				new JdkGeminiHttpTransport(HttpClient.newHttpClient()))) {
			ModelTransport transport = new GeminiModelTransport(
					new GeminiExchange(httpTransport),
					new NetworkntModelOutputSchemaValidator(),
					this.objectMapper);
			return transport.send(new ModelTransportRequest(
					new ModelProviderSnapshot("test-credential", stub.baseUri(), Duration.ofSeconds(5)),
					"gemini-3.5-flash-lite",
					"system instruction",
					responseSchemaJson,
					"input text",
					1_024,
					Duration.ofSeconds(5),
					() -> false));
		}
	}

	private static ModelTransportResult.Failed failureOf(ModelTransportResult result) {
		assertThat(result).isInstanceOf(ModelTransportResult.Failed.class);
		return (ModelTransportResult.Failed) result;
	}
}
