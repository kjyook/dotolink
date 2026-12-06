package com.pinpop.modelinference.infrastructure.gemini;

import static org.assertj.core.api.Assertions.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.*;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.modelinference.application.port.out.*;
import com.pinpop.modelinference.application.service.*;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Real loopback HTTP, actual dispatch leases and schema validation; never a live provider. */
class GeminiSourceRecoveryIntegrationTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private static final com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3 SOURCE =
            new com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3();

    @Test void complete503ThenSuccessRecordsTwoPhysicalPostsAndUnknownFirstUsage() throws Exception {
        try(var stub=new GeminiStubServer()) {
            stub.enqueue(503,"{}");stub.enqueue(200,envelope(0));
            var result=run(stub,true,Duration.ofSeconds(5),()->false,ModelOutputObserver.NONE);
            assertThat(result).isInstanceOf(RunStructuredPromptResult.Succeeded.class);
            assertThat(result.observation().callCount()).isEqualTo(2);
            assertThat(result.observation().attempts()).extracting(ModelInvocationObservation.Attempt::ordinal).containsExactly(1,2);
            assertThat(result.observation().attempts()).allSatisfy(a->assertThat(a.completion()).isEqualTo(ModelInvocationObservation.Completion.ENDED));
            assertThat(result.observation().promptTokenCount()).isNull();
            assertThat(result.observation().attempts().getLast().promptTokenCount()).isEqualTo(4L);
            assertThat(stub.requests()).hasSize(2);
            assertThat(stub.requests().getFirst().body()).containsExactly(stub.requests().getLast().body());
        }
    }
    @Test void oversizePlacesRetryRetainsBothCallbackAndTokenFactsButStopsAfterTwo() throws Exception {
        for(int second:new int[]{0,11})try(var stub=new GeminiStubServer()) {
            stub.enqueue(200,envelope(11));stub.enqueue(200,envelope(second));
            var callbacks=new AtomicInteger();
            var result=run(stub,true,Duration.ofSeconds(5),()->false,(json,verdict)->callbacks.incrementAndGet());
            assertThat(result.observation().callCount()).isEqualTo(2);
            assertThat(result.observation().promptTokenCount()).isEqualTo(8L);
            assertThat(callbacks).hasValue(2);assertThat(stub.requests()).hasSize(2);
            assertThat(result instanceof RunStructuredPromptResult.Succeeded).isEqualTo(second==0);
        }
    }
    @Test void twoComplete503ResponsesStopAtTwoAndLegacyProfileStaysAtOne() throws Exception {
        for(boolean optIn:new boolean[]{false,true})try(var stub=new GeminiStubServer()) {
            stub.enqueue(503,"{}");stub.enqueue(503,"{}");
            var result=run(stub,optIn,Duration.ofSeconds(5),()->false,ModelOutputObserver.NONE);
            assertThat(result).isInstanceOf(RunStructuredPromptResult.Failed.class);
            assertThat(result.observation().callCount()).isEqualTo(optIn?2:1);
            assertThat(stub.requests()).hasSize(optIn?2:1);
        }
    }
    @Test void mixedRecoveryTriggersStillShareOnlyOneRetry() throws Exception {
        for(boolean first503:new boolean[]{false,true})try(var stub=new GeminiStubServer()) {
            stub.enqueue(first503?503:200,first503?"{}":envelope(11));
            stub.enqueue(first503?200:503,first503?envelope(11):"{}");
            var result=run(stub,true,Duration.ofSeconds(5),()->false,ModelOutputObserver.NONE);
            assertThat(result).isInstanceOf(RunStructuredPromptResult.Failed.class);
            assertThat(result.observation().callCount()).isEqualTo(2);
            assertThat(result.observation().attempts()).allSatisfy(a->assertThat(a.completion()).isEqualTo(ModelInvocationObservation.Completion.ENDED));
            assertThat(stub.requests()).hasSize(2);
        }
    }
    @Test void emptySuccess429InvalidJsonAndOtherSchemaFailureNeverRetry() throws Exception {
        for(int variant=0;variant<4;variant++)try(var stub=new GeminiStubServer()) {
            stub.enqueue(variant==1?429:200,variant==0?envelope(0):variant==2?"not-json":envelopeText("{\"places\":null}"));
            var result=run(stub,true,Duration.ofSeconds(5),()->false,ModelOutputObserver.NONE);
            assertThat(result.observation().callCount()).isOne();assertThat(stub.requests()).hasSize(1);
        }
    }
    @Test void firstResponseCannotSettleAnUnknownSecondPostOrResetTheAbsoluteWindow() throws Exception {
        try(var stub=new GeminiStubServer()) {
            stub.enqueue(503,"{}");stub.enqueueStalledBody(200,1500);
            long start=System.nanoTime();
            var result=run(stub,true,Duration.ofMillis(450),()->false,ModelOutputObserver.NONE);
            assertThat(result.observation().callCount()).isEqualTo(2);
            assertThat(result.observation().attempts()).extracting(ModelInvocationObservation.Attempt::completion)
                    .containsExactly(ModelInvocationObservation.Completion.ENDED,ModelInvocationObservation.Completion.UNKNOWN);
            assertThat(Duration.ofNanos(System.nanoTime()-start)).isLessThan(Duration.ofMillis(1400));
            assertThat(stub.requests()).hasSize(2);
        }
    }
    @Test void cancellationAfterCompleteFirstResponsePreventsSecondDispatch() throws Exception {
        try(var stub=new GeminiStubServer()) {
            stub.enqueue(200,envelope(11));var cancelled=new AtomicBoolean();
            var result=run(stub,true,Duration.ofSeconds(5),cancelled::get,(json,verdict)->cancelled.set(true));
            assertThat(result.observation().callCount()).isOne();assertThat(stub.requests()).hasSize(1);
            assertThat(result.observation().attempts().getFirst().completion()).isEqualTo(ModelInvocationObservation.Completion.ENDED);
        }
    }
    @Test void oversizedArrayWithAnotherSchemaErrorNeverGetsARecoveryPost() throws Exception {
        for (boolean missingRequired : new boolean[]{false, true}) try (var stub = new GeminiStubServer()) {
            var root = (tools.jackson.databind.node.ObjectNode) JSON.readTree(sourceText(11));
            if (missingRequired) root.remove("sourcePresentation");
            else root.putArray("places").addNull().addNull().addNull().addNull().addNull()
                    .addNull().addNull().addNull().addNull().addNull().addNull();
            String text = JSON.writeValueAsString(root);
            assertThat(new NetworkntModelOutputSchemaValidator().validate(SOURCE.responseSchemaJson(), text))
                    .isEqualTo(ModelOutputVerdict.SCHEMA_MISMATCH);
            stub.enqueue(200, envelopeText(text));
            var result = run(stub, true, Duration.ofSeconds(5), () -> false, ModelOutputObserver.NONE);
            assertThat(result).isInstanceOf(RunStructuredPromptResult.Failed.class);
            assertThat(result.observation().callCount()).isOne();
            assertThat(stub.requests()).hasSize(1);
        }
    }
    @Test void suppliedGenericArrayBoundIsCopiedAcrossPortsWithoutHardcodedPropertyOrLimit() throws Exception {
        String schema = "{\"type\":\"object\",\"properties\":{\"items\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},\"required\":[\"items\"]}";
        try (var stub = new GeminiStubServer()) {
            stub.enqueue(200, envelopeText("{\"items\":[\"a\",\"b\",\"c\"]}"));
            stub.enqueue(200, envelopeText("{\"items\":[\"a\",\"b\"]}"));
            var result = run(stub, true, Duration.ofSeconds(5), () -> false, ModelOutputObserver.NONE,
                    schema, new RunStructuredPromptCommand.OutputArrayLimit("items", 2));
            assertThat(result).isInstanceOf(RunStructuredPromptResult.Succeeded.class);
            assertThat(result.observation().callCount()).isEqualTo(2);
            assertThat(stub.requests()).hasSize(2);
            assertThat(stub.requests().getFirst().body()).containsExactly(stub.requests().getLast().body());
        }
    }
    @Test void legacyOversizeAndMalformedStructuralDocumentsNeverTriggerAnotherPost() throws Exception {
        for (String text : new String[]{sourceText(11), sourceText(11) + "{}",
                "{\"places\":[]," + sourceText(11).substring(1)}) try (var stub = new GeminiStubServer()) {
            stub.enqueue(200, envelopeText(text));
            var result = run(stub, !text.equals(sourceText(11)), Duration.ofSeconds(5), () -> false, ModelOutputObserver.NONE);
            assertThat(result.observation().callCount()).isOne();
            assertThat(stub.requests()).hasSize(1);
        }
    }
    private static RunStructuredPromptResult run(GeminiStubServer stub,boolean optIn,Duration window,
            com.pinpop.modelinference.application.port.in.CancellationSignal cancel,ModelOutputObserver observer) {
        return run(stub, optIn, window, cancel, observer, SOURCE.responseSchemaJson(),
                optIn ? new RunStructuredPromptCommand.OutputArrayLimit("places", 10) : null);
    }
    private static RunStructuredPromptResult run(GeminiStubServer stub,boolean optIn,Duration window,
            com.pinpop.modelinference.application.port.in.CancellationSignal cancel,ModelOutputObserver observer,
            String schema, RunStructuredPromptCommand.OutputArrayLimit limit) {
        try(var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{},System::nanoTime);
            var http=new LoopbackOnlyGeminiHttpTransport(new JdkGeminiHttpTransport(HttpClient.newHttpClient()))) {
            long deadline=System.nanoTime()+window.toNanos();
            var admission=((AdmissionResult.Granted)coordinator.acquireRequest(new RequestAdmissionCommand(
                    ProviderRoute.PLACE_RESOLUTION,deadline,()->false,optIn?RequestAdmissionCommand.CallBudgetPolicy.NAVER_SOURCE_RECOVERY_V1:RequestAdmissionCommand.CallBudgetPolicy.LEGACY))).lease();
            try(admission) {
                try(var apify=((StageAdmissionResult.Granted)coordinator.acquireStage(new StageAdmissionCommand(admission,ProviderStage.APIFY,deadline,()->false))).lease()) {
                    apify.recordDispatch(1);apify.complete("SUCCEEDED","PROVIDER_TERMINAL");coordinator.recordCleanupTerminal(admission,"SUCCEEDED","PROVIDER_TERMINAL");
                }
                var session=((ModelInferenceReadiness.Ready)new ModelInferenceReadinessService(()->new ModelProviderResolution.Resolved(
                        new ModelProviderSnapshot("synthetic-only",stub.baseUri(),Duration.ofSeconds(15)))).check()).session();
                var transport=new GeminiModelTransport(new GeminiExchange(http),new NetworkntModelOutputSchemaValidator(),JSON);
                var profile=new StructuredPromptProfile("source",optIn?"gemini-place-collection-context-v3":"other-profile-v1",SOURCE.modelId(),SOURCE.systemInstruction(),schema,SOURCE.maxOutputBytes());
                var command=new RunStructuredPromptCommand("synthetic",session,profile,new StructuredPromptInput("synthetic caption"),window,cancel,admission,observer,null,
                        optIn?RunStructuredPromptCommand.RecoveryPolicy.NAVER_SOURCE_RECOVERY:RunStructuredPromptCommand.RecoveryPolicy.NONE,
                        limit);
                return new StructuredPromptService(Optional.of(transport),coordinator,System::nanoTime).run(command);
            }
        }
    }
    private static String envelope(int places) {
        return envelopeText(sourceText(places));
    }
    private static String sourceText(int places) {
        var root = JSON.readTree("""
            {"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
             "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},
             "sharedPlaceClaims":[],"places":[],"nonCandidateMentions":[]}
            """);
        var place = JSON.readTree("""
            {"placeName":{"value":"카페","evidenceQuote":"카페"},"branchHint":{"value":null,"evidenceQuote":null},
             "regionHint":{"value":null,"evidenceQuote":null},"addressHint":{"value":null,"evidenceQuote":null},
             "contextHint":{"value":null,"evidenceQuote":null},"entryEvidenceQuote":null,
             "attribution":{"status":"NOT_STATED_FOR_PLACE","ambiguousEvidenceQuotes":[]},
             "summary":{"value":null,"evidenceQuotes":[]},"keywords":[],"mentionedItems":[],"businessHours":[]}
            """);
        var array = (tools.jackson.databind.node.ArrayNode)root.get("places");
        for (int i=0;i<places;i++) array.add(place);
        String text = JSON.writeValueAsString(root);
        assertThat(new NetworkntModelOutputSchemaValidator().validate(SOURCE.responseSchemaJson(),text))
                .as("actual provider schema accepts even eleven complete source places")
                .isEqualTo(ModelOutputVerdict.CONFORMS);
        return text;
    }
    private static String envelopeText(String text) {
        return JSON.writeValueAsString(Map.of("candidates",List.of(Map.of("content",Map.of("parts",List.of(Map.of("text",text))),"finishReason","STOP")),
                "usageMetadata",Map.of("promptTokenCount",4,"candidatesTokenCount",2,"totalTokenCount",6)));
    }
}
