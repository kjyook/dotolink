package com.pinpop.modelinference.infrastructure.gemini;

import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.modelinference.application.port.out.*;
import com.pinpop.modelinference.application.service.EmbedTextService;
import com.sun.net.httpserver.HttpServer;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GeminiEmbeddingTransportTest {
    HttpServer server;
    JdkGeminiHttpTransport http;
    final AtomicInteger calls=new AtomicInteger();
    final AtomicReference<String> received=new AtomicReference<>();
    final AtomicReference<String> response=new AtomicReference<>();
    @BeforeEach void loopback() throws Exception {
        server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),0);
        server.createContext("/v1beta/models/gemini-embedding-2:batchEmbedContents",exchange->{
            calls.incrementAndGet();received.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            byte[] bytes=response.get().getBytes(StandardCharsets.UTF_8);
            // Chunked framing exercises the actual streamed cap rather than just Content-Length rejection.
            exchange.sendResponseHeaders(200,0);
            try(var stream=exchange.getResponseBody()){stream.write(bytes);}catch(java.io.IOException cancelled){/* bounded client may close early */}
        });server.start();http=new JdkGeminiHttpTransport(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build());
    }
    @AfterEach void stop(){if(http!=null)http.close();if(server!=null)server.stop(0);}
    ModelProviderSnapshot provider(){return new ModelProviderSnapshot("synthetic-key",URI.create("http://127.0.0.1:"+server.getAddress().getPort()),Duration.ofSeconds(15));}
    String body(int count,boolean usage){
        String values=String.join(",",Collections.nCopies(768,"0.123456789123"));
        return "{\"embeddings\":["+String.join(",",Collections.nCopies(count,"{\"values\":["+values+"]}"))+"]"+(usage?",\"usageMetadata\":{\"promptTokenCount\":123}":"")+"}";
    }
    @Test void twentyIndependentRequestsAcceptMoreThanTheGenerationCapAndOnlyReportRealInputTokens(){
        String body=body(20,true);assertThat(body.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(128*1024).isLessThan(512*1024);response.set(body);
        var observer=mock(ProviderUsageObserver.class);var call=mock(ProviderUsageObserver.Call.class);when(observer.open(anyString(),anyString())).thenReturn(call);
        var result=new GeminiEmbeddingTransport(http,observer).embed(provider(),Collections.nCopies(20,"title: 매장 | text: 보강 설명"),Duration.ofSeconds(15));
        assertThat(result.failure()).isNull();assertThat(result.vectors()).hasSize(20);assertThat(result.vectors().getFirst()).hasSize(768);assertThat(calls).hasValue(1);
        var json=JsonMapper.builder().build().readTree(received.get());
        assertThat(json.path("requests").size()).isEqualTo(20);
        for(var request:json.path("requests")) {
            assertThat(request.path("content").path("parts").size()).isEqualTo(1);
            assertThat(request.path("embedContentConfig").path("outputDimensionality").intValue()).isEqualTo(768);
            assertThat(request.has("taskType")).isFalse();
        }
        verify(call).dispatched();verify(call).result("success");
        verify(call).usage(Map.of("input_uncached_token",BigDecimal.valueOf(123)),true,"estimated",null);
        verify(call,times(1)).usage(anyMap(),anyBoolean(),any(),isNull());
        assertThat(GeminiProtocol.RESPONSE_BODY_CAP_BYTES).isEqualTo(128*1024);
    }
    @Test void missingUsageDoesNotInventTokensAndOverflowOrCountMismatchReturnNoVectors(){
        response.set(body(1,false));
        var observer=mock(ProviderUsageObserver.class);var call=mock(ProviderUsageObserver.Call.class);when(observer.open(anyString(),anyString())).thenReturn(call);
        assertThat(new GeminiEmbeddingTransport(http,observer).embed(provider(),List.of("text"),Duration.ofSeconds(15)).failure()).isNull();
        verify(call).usage(Map.of(),false,"missing_usage",null);
        for(String invalid:List.of(body(1,true)+" ".repeat(512*1024),body(2,true),"{\"embeddings\":[{\"values\":[0]}]}")) {
            response.set(invalid);
            var result=new GeminiEmbeddingTransport(http,ProviderUsageObserver.noop()).embed(provider(),List.of("text"),Duration.ofSeconds(15));
            assertThat(result.failure()).isEqualTo(EmbeddingTransport.Failure.INVALID_RESPONSE);assertThat(result.vectors()).isEmpty();
        }
    }
    @Test void runtimePolicyAndCancellationRefuseBeforeResolvingCredentialsOrCallingTransport(){
        var configuration=mock(ModelProviderConfigurationSource.class);var transport=mock(EmbeddingTransport.class);
        var request=new EmbedTextUseCase.Request(List.of("text"),Duration.ofSeconds(30),()->false);
        assertThat(new EmbedTextService(configuration,()->false,Optional.of(transport)).embed(request).failure()).isEqualTo(EmbedTextUseCase.Failure.UNAVAILABLE);
        assertThat(new EmbedTextService(configuration,()->true,Optional.of(transport)).embed(new EmbedTextUseCase.Request(List.of("text"),Duration.ofSeconds(15),()->true)).failure()).isEqualTo(EmbedTextUseCase.Failure.CANCELLED);
        verifyNoInteractions(configuration,transport);assertThat(calls).hasValue(0);
        when(configuration.resolve()).thenReturn(new ModelProviderResolution.Resolved(provider()));
        when(transport.embed(any(),anyList(),any())).thenReturn(new EmbeddingTransport.Response(List.of(),EmbeddingTransport.Failure.TIMEOUT));
        assertThat(new EmbedTextService(configuration,()->true,Optional.of(transport)).embed(request).failure()).isEqualTo(EmbedTextUseCase.Failure.TIMEOUT);
        verify(transport).embed(any(),eq(List.of("text")),eq(Duration.ofSeconds(15)));
    }
}
