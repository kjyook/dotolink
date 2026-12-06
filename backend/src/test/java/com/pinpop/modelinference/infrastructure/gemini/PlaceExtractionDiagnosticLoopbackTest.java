package com.pinpop.modelinference.infrastructure.gemini;

import static org.assertj.core.api.Assertions.assertThat;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import com.pinpop.modelinference.application.port.out.*;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.placeresolution.application.port.out.contextcache.*;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.*;
import com.pinpop.placeresolution.infrastructure.context.*;
import com.pinpop.placeresolution.infrastructure.diagnostics.PrivatePlaceExtractionDiagnostics;
import com.pinpop.extraction.infrastructure.observability.CapturedPipelineLogs;

class PlaceExtractionDiagnosticLoopbackTest {
    @TempDir Path directory;
    @Test void v2AndV3ModelSchemaMapperAndCacheEventsRetainOriginalIndexesAndMaskOnlyDiagnosticContacts() throws Exception {
        var json = JsonMapper.builder().build();
        String caption = "콘센트 제공\n#이얼즈 킷사 📍대구 중구 달구벌대로447길 43 1층";
        String fixture = """
            {"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
            "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},"sharedPlaceClaims":[],
            "places":[{"placeName":{"value":"이얼즈 킷사","evidenceQuote":"이얼즈 킷사"},
            "branchHint":{"value":null,"evidenceQuote":null},"regionHint":{"value":null,"evidenceQuote":null},
            "addressHint":{"value":"대구 중구 달구벌대로447길 43 1층","evidenceQuote":"대구 중구 달구벌대로447길 43 1층"},
            "contextHint":{"value":null,"evidenceQuote":null},"attribution":{"status":"AVAILABLE","ambiguousEvidenceQuotes":[]},
            "summary":{"value":null,"evidenceQuotes":[]},"keywords":[{"text":"무제한 주차","evidenceQuote":"없는 근거 @years.daegu"},{"text":"콘센트","evidenceQuote":"콘센트 제공"}],
            "mentionedItems":[],"businessHours":[]}]}
            """;
        for (boolean quality : List.of(false, true)) {
            var v2 = new SourceContextProfileV2(); var v3 = new SourceContextProfileV3();
            var extraction = quality ? v3.extraction() : v2.extraction();
            var root = (tools.jackson.databind.node.ObjectNode) json.readTree(fixture);
            if (quality) { root.putArray("nonCandidateMentions"); ((tools.jackson.databind.node.ObjectNode)root.path("places").get(0)).putNull("entryEvidenceQuote"); }
            String model = root.toString();
            Path output = directory.toRealPath().resolve(quality ? "quality" : "legacy");
            try (var sink = new PrivatePlaceExtractionDiagnostics(true, output.toString(), quality ? "WORKER" : "API", Clock.systemUTC());
                 var stub = new GeminiStubServer();
                 var http = new LoopbackOnlyGeminiHttpTransport(new JdkGeminiHttpTransport(HttpClient.newHttpClient()));
                 var logs = new CapturedPipelineLogs(GeminiExchange.class)) {
                var capture = sink.open(extraction, new byte[32]);
                String envelope = json.writeValueAsString(Map.of("candidates", List.of(Map.of("finishReason", "STOP", "content", Map.of("parts", List.of(Map.of("text", model)))))));
                stub.enqueue(200, envelope);
                var transport = new GeminiModelTransport(new GeminiExchange(http), new NetworkntModelOutputSchemaValidator(), json);
                var sent = transport.send(new ModelTransportRequest(new ModelProviderSnapshot("test-credential", stub.baseUri(), Duration.ofSeconds(5)),
                    extraction.modelId(), "synthetic instruction", quality ? v3.responseSchemaJson() : v2.responseSchemaJson(), caption,
                    131072, Duration.ofSeconds(5), () -> false,
                    (value, verdict) -> capture.observe(value, SchemaVerdict.valueOf(verdict)),
                    capture.diagnosticId()));
                assertThat(sent).isInstanceOf(ModelTransportResult.Succeeded.class);
                capture.modelCompleted("SUCCEEDED");
                List<Decision> decisions = new ArrayList<>();
                var mapped = quality ? new SourceContextMapperV3().validate(model, caption, extraction, decisions::add)
                    : new SourceContextMapperV2().validate(model, caption, extraction, decisions::add);
                assertThat(mapped.snapshot()).as(mapped.outcome().toString()).isNotNull();
                assertThat(mapped.snapshot().placeContexts().getFirst().placeContext().keywords()).as(extraction.profileVersion()+decisions).hasSize(quality ? 1 : 0);
                capture.mapping("AVAILABLE", mapped.snapshot(), decisions, null);
                var record = new SourceContextCacheRecord(UUID.randomUUID(), mapped.snapshot(), mapped.digests());
                capture.cache(new SourceContextCacheResult.Found(record, SourceContextCacheResult.Origin.MISS_WON));
                for (var origin : List.of(SourceContextCacheResult.Origin.HIT, SourceContextCacheResult.Origin.MISS_LOST))
                    sink.open(extraction, new byte[32]).cache(new SourceContextCacheResult.Found(record, origin));
                List<String> lines = List.of();
                for (int attempt=0; attempt<100; attempt++) {
                    try (var files=Files.list(output)) { var log=files.filter(f->f.toString().endsWith(".jsonl")).findFirst();
                        if (log.isPresent()) lines=Files.readAllLines(log.get()); }
                    if (lines.size()==5) break;
                    Thread.sleep(10);
                }
                assertThat(stub.requests()).hasSize(1);
                assertThat(lines).hasSize(5);
                assertThat(String.join("", lines)).doesNotContain("years.daegu").contains("[REDACTED]");
                var raw=json.readTree(lines.get(0)); var accepted=json.readTree(lines.get(1)); var cached=json.readTree(lines.get(2));
                assertThat(raw.path("profileId").stringValue()).isEqualTo(extraction.profileVersion());
                assertThat(raw.path("payload").path("schemaVerdict").stringValue()).isEqualTo("CONFORMS");
                assertThat(raw.path("payload").path("modelJson").path("places").get(0).path("keywords")).hasSize(2);
                assertThat(raw.path("omittedFieldCount").intValue()).isZero();
                assertThat(accepted.path("payload").path("acceptedJson").path("placeContexts").get(0).path("placeContext").path("keywords")).hasSize(quality ? 1 : 0);
                assertThat(decisions).anySatisfy(d->{ assertThat(d.fieldPath()).isEqualTo("/places/0/keywords/0"); assertThat(d.outcome()).isEqualTo(Outcome.DROPPED); });
                assertThat(decisions).anySatisfy(d->{ assertThat(d.fieldPath()).isEqualTo("/places/0/keywords/1"); assertThat(d.acceptedPlaceId()).isEqualTo("pc-1"); assertThat(d.outcome()).isEqualTo(quality ? Outcome.ACCEPTED : Outcome.DROPPED); });
                assertThat(raw.path("diagnosticId")).isEqualTo(accepted.path("diagnosticId")).isEqualTo(cached.path("diagnosticId"));
                assertThat(logs.messages().getLast()).contains("diagnosticId=" + capture.diagnosticId(),
                    "schemaPropertyCount=", "shapeCountsSaturated=").doesNotContain(caption);
                assertThat(cached.path("cacheStatus").stringValue()).isEqualTo("MISS_WON");
                assertThat(lines.subList(2, 5)).extracting(line -> {
                    try { return json.readTree(line).path("cacheStatus").stringValue(); }
                    catch (Exception failure) { throw new IllegalStateException(failure); }
                }).containsExactly("MISS_WON", "HIT", "MISS_LOST");
            }
        }
    }
}
