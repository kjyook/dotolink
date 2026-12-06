package com.pinpop.support.infrastructure;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.support.application.port.out.SupportNotificationPort.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DiscordSupportNotificationTest {
    static final Metadata METADATA=new Metadata("SUP-ABCDEFGHIJKL","BUG","IOS","1.2+qa","42",Instant.parse("2026-10-22T01:02:03.004Z"),"합성 문의 제목 😀","첫째 줄\n둘째 줄");
    static final String TRUNCATED="\n\n이하 생략 · 전체 내용은 관리자 페이지에서 확인해 주세요.";
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final class Stub implements AutoCloseable {
        final HttpServer server;final ExecutorService executor=Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());
        final AtomicInteger calls=new AtomicInteger();volatile Consumer<HttpExchange> behavior;
        volatile byte[] received;volatile String path,query,method;
        Stub(Consumer<HttpExchange> behavior) throws Exception {
            this.behavior=behavior;server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
            server.createContext("/",e->{calls.incrementAndGet();path=e.getRequestURI().getPath();query=e.getRequestURI().getRawQuery();method=e.getRequestMethod();received=e.getRequestBody().readAllBytes();try {this.behavior.accept(e);} finally {e.close();}});server.start();
        }
        URI target() { return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/api/v10/webhooks/123456789/fixture-token?wait=true"); }
        DiscordSupportNotification port() { return new DiscordSupportNotification(target(),"https://ops.pinpop.test"); }
        public void close() { server.stop(0);executor.shutdownNow(); }
    }
    static void respond(HttpExchange e,int status,String body) {
        try {byte[] bytes=body.getBytes(StandardCharsets.UTF_8);e.getResponseHeaders().set("Content-Type","application/json");e.sendResponseHeaders(status,status==204?-1:bytes.length);if(status!=204)e.getResponseBody().write(bytes);}
        catch(java.io.IOException disconnected) { /* Deadline cancellation is expected in slow-response cases. */ }
    }
    @Test void contentEmbedHasNoMentionsAndAnExactFixedOperationsLink() throws Exception {
        try(var stub=new Stub(e->respond(e,200,"{\"id\":\"12345678901234567890\",\"other\":true}"));var port=stub.port()) {
            assertThat(port.send(METADATA).messageId()).isEqualTo("12345678901234567890");assertThat(stub.calls.get()).isEqualTo(1);
            assertThat(stub.method).isEqualTo("POST");assertThat(stub.path).isEqualTo("/api/v10/webhooks/123456789/fixture-token");assertThat(stub.query).isEqualTo("wait=true");
            var payload=JSON.readTree(stub.received);assertThat(payload.propertyNames()).containsExactlyInAnyOrder("content","embeds","allowed_mentions","tts");
            assertThat(payload.get("tts").asBoolean()).isFalse();assertThat(payload.get("allowed_mentions").propertyNames()).containsExactly("parse");assertThat(payload.get("allowed_mentions").get("parse").isEmpty()).isTrue();
            String content=payload.get("content").asString();assertThat(content.length()).isLessThanOrEqualTo(1500);
            assertThat(content).contains(METADATA.number(),"BUG","IOS","1.2+qa","42","2026-10-22T01:02:03.004Z","https://ops.pinpop.test/ops/support");
            assertThat(content).doesNotContain("fixture-token","webhooks","title","body","owner","osMajor","screen","?","#","@everyone");
            assertThat(content).doesNotContain(METADATA.title(),METADATA.body());
            assertThat(payload.get("embeds").size()).isEqualTo(1);var embed=payload.get("embeds").get(0);
            assertThat(embed.propertyNames()).containsExactlyInAnyOrder("title","description","url");
            assertThat(embed.get("title").asString()).isEqualTo(METADATA.title());
            assertThat(embed.get("description").asString()).isEqualTo(METADATA.body());
            assertThat(embed.get("url").asString()).isEqualTo("https://ops.pinpop.test/ops/support");
        }
    }
    @Test void bodyBudgetPreservesExactTextOrMarksTheLongestCompleteCodePointPrefix() throws Exception {
        int prefixBudget=3500-TRUNCATED.length();
        for(String body:List.of("가".repeat(3500),"가".repeat(5000),"😀".repeat(5000),
                "가".repeat(prefixBudget-1)+"😀"+"나".repeat(5000-prefixBudget),
                "첫째\n\t둘째\n```\n@everyone @here <@123> <@&456> [입력 링크](https://example.test)")) {
            try(var stub=new Stub(e->respond(e,200,"{\"id\":\"123\"}"));var port=stub.port()) {
                var metadata=new Metadata(METADATA.number(),METADATA.category(),null,null,null,METADATA.receivedAt(),"😀".repeat(80),body);
                assertThat(port.send(metadata).messageId()).isEqualTo("123");assertThat(stub.calls.get()).isEqualTo(1);
                var payload=JSON.readTree(stub.received);var embed=payload.get("embeds").get(0);
                String description=embed.get("description").asString();
                assertThat(description.length()).isLessThanOrEqualTo(3500);
                assertThat(embed.get("title").asString()).isEqualTo(metadata.title()).hasSize(160);
                assertThat(description.length()+metadata.title().length()).isLessThanOrEqualTo(6000);
                if(body.length()<=3500) assertThat(description).isEqualTo(body);
                else {
                    assertThat(description).endsWith(TRUNCATED);
                    String prefix=description.substring(0,description.length()-TRUNCATED.length());
                    assertThat(body).startsWith(prefix);assertThat(prefix.length()).isBetween(prefixBudget-1,prefixBudget);
                    assertThat(Character.isHighSurrogate(prefix.charAt(prefix.length()-1))).isFalse();
                    assertThat(prefix.length()+Character.charCount(body.codePointAt(prefix.length()))).isGreaterThan(prefixBudget);
                }
                assertThat(payload.get("allowed_mentions").get("parse").isEmpty()).isTrue();
                assertThat(payload.get("tts").asBoolean()).isFalse();
                assertThat(payload.get("content").asString()).contains("https://ops.pinpop.test/ops/support").doesNotContain("@everyone","example.test");
                assertThat(embed.get("url").asString()).isEqualTo("https://ops.pinpop.test/ops/support");
            }
        }
    }
    @Test void operationsUrlUsesTheConfiguredOriginIncludingTheCurrentServiceAndLegacyOrigin() throws Exception {
        for(String origin:List.of("https://dotolink.example","https://dev.dotolink.example"))
            try(var stub=new Stub(e->respond(e,200,"{\"id\":\"123\"}"));var port=new DiscordSupportNotification(stub.target(),origin)) {
                assertThat(port.send(METADATA).messageId()).isEqualTo("123");var payload=JSON.readTree(stub.received);
                assertThat(payload.get("content").asString()).contains("운영함: "+origin+"/ops/support");
                assertThat(payload.get("embeds").get(0).get("url").asString()).isEqualTo(origin+"/ops/support");
            }
    }
    @Test void notificationTextIsBoundedAndPrivateValuesAreRedactedFromDiagnosticStrings() {
        assertThat(METADATA.toString()).doesNotContain(METADATA.title(),METADATA.body(),METADATA.number());
        for(String title:List.of("","가".repeat(81),"\uD83D"))
            assertThatThrownBy(()->new Metadata(METADATA.number(),"BUG",null,null,null,METADATA.receivedAt(),title,METADATA.body()))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid notification metadata");
        for(String body:List.of("","가".repeat(5001),"\uDE00"))
            assertThatThrownBy(()->new Metadata(METADATA.number(),"BUG",null,null,null,METADATA.receivedAt(),METADATA.title(),body))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid notification metadata");
    }
    @Test void allTerminalResponsesAreSingleShotAndRedirectsAreNeverFollowed() throws Exception {
        for(int status:new int[]{301,302,307,308,400,401,403,404,409,418,422,499}) {
            try(var stub=new Stub(e->{e.getResponseHeaders().set("Location","/second");respond(e,status,"{}");});var port=stub.port()) {
                assertThat(port.send(METADATA).failure()).as("status %s",status).isEqualTo(Failure.PROVIDER_REJECTED);assertThat(stub.calls.get()).isEqualTo(1);
            }
        }
    }
    @Test void providerErrorsAndAmbiguousSuccessHaveClosedFailuresWithoutAutomaticHttpRetries() throws Exception {
        for(int status:new int[]{500,502,503,599,204,201,203}) {
            try(var stub=new Stub(e->respond(e,status,"{}"));var port=stub.port()) {
                assertThat(port.send(METADATA).failure()).as("status %s",status).isEqualTo(status>=500?Failure.PROVIDER_5XX:Failure.INVALID_RESPONSE);assertThat(stub.calls.get()).isEqualTo(1);
            }
        }
    }
    @Test void invalidSuccessJsonIdsDuplicatesTrailingTokensAndOversizeAreNotSent() throws Exception {
        for(String body:List.of("{}","{\"id\":0}","{\"id\":\"0\"}","{\"id\":\"123456789012345678901\"}","{\"id\":\"123\",\"id\":\"456\"}","{\"id\":\"123\"} {}","x".repeat(65537))) {
            try(var stub=new Stub(e->respond(e,200,body));var port=stub.port()) {assertThat(port.send(METADATA).failure()).isEqualTo(Failure.INVALID_RESPONSE);assertThat(stub.calls.get()).isEqualTo(1);}
        }
    }
    @Test void malformedUtf8AndUnexpectedMediaTypeAreRejected() throws Exception {
        for(boolean utf8:new boolean[]{true,false}) try(var stub=new Stub(e->{try {
            e.getResponseHeaders().set("Content-Type",utf8?"application/json":"text/plain");byte[] bytes=utf8?new byte[]{(byte)0xc3,0x28}:"{\"id\":\"123\"}".getBytes(StandardCharsets.UTF_8);
            e.sendResponseHeaders(200,bytes.length);e.getResponseBody().write(bytes);
        } catch(java.io.IOException ignored) {}});var port=stub.port()) {assertThat(port.send(METADATA).failure()).isEqualTo(Failure.INVALID_RESPONSE);}
    }
    @Test void rateLimitKeepsTheLongerFractionalHeaderOrBodyAndHasAConservativeFallback() throws Exception {
        String[][] cases={{"2.1","4.01","4.01"},{"172800.1","1","172800.1"},{"invalid","2.01","2.01"},{"invalid","null","60"},{"0","0","0"},{"invalid","1e30","1e30"}};
        for(var test:cases) try(var stub=new Stub(e->{e.getResponseHeaders().set("Retry-After",test[0]);respond(e,429,"{\"retry_after\":"+test[1]+"}");});var port=stub.port()) {
            Result result=port.send(METADATA);assertThat(result.failure()).isEqualTo(Failure.RATE_LIMITED);assertThat(result.retryAfterSeconds()).isEqualByComparingTo(new BigDecimal(test[2]));assertThat(stub.calls.get()).isEqualTo(1);
        }
    }
    @Test void rateLimitHeaderSurvivesMalformedAndOversizedResponseBodies() throws Exception {
        for(String body:List.of("broken","x".repeat(65537),"{\"retry_after\":-1}")) try(var stub=new Stub(e->{e.getResponseHeaders().set("Retry-After","120.5");respond(e,429,body);});var port=stub.port()) {
            assertThat(port.send(METADATA).retryAfterSeconds()).isEqualByComparingTo("120.5");assertThat(stub.calls.get()).isEqualTo(1);
        }
    }
    @Test void totalFiveSecondDeadlineCancelsSlowTrickleIncludingAnObserved429() throws Exception {
        for(int status:new int[]{200,429}) try(var stub=new Stub(e->{try {
            e.getResponseHeaders().set("Content-Type","application/json");if(status==429)e.getResponseHeaders().set("Retry-After","172800.1");e.sendResponseHeaders(status,0);
            for(int i=0;i<50;i++){e.getResponseBody().write(' ');e.getResponseBody().flush();Thread.sleep(200);}
        } catch(java.io.IOException | InterruptedException cancelled) {}});var port=stub.port()) {
            long started=System.nanoTime();Result result=port.send(METADATA);long elapsed=System.nanoTime()-started;
            assertThat(elapsed).isBetween(4_500_000_000L,6_000_000_000L);assertThat(stub.calls.get()).isEqualTo(1);
            assertThat(result.failure()).isEqualTo(status==429?Failure.RATE_LIMITED:Failure.TIMEOUT);
            if(status==429)assertThat(result.retryAfterSeconds()).isEqualByComparingTo("172800.1");
        }
    }
    @Test void refusedConnectionIsNetworkFailureWithNoLeakedUrlOrRetry() throws Exception {
        int port;try(var socket=new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))){port=socket.getLocalPort();}
        try(var client=new DiscordSupportNotification(URI.create("http://127.0.0.1:"+port+"/api/v10/webhooks/1/fixture-token?wait=true"),"https://ops.pinpop.test")) {assertThat(client.send(METADATA).failure()).isEqualTo(Failure.NETWORK);}
    }
    @Test void productionConfigurationAndLoopbackSeamRejectArbitraryTargetsWithoutEchoingInputs() {
        for(String origin:List.of("http://ops.pinpop.test","https://ops.pinpop.test/","https://ops.pinpop.test/a","https://user:fixture-token@ops.pinpop.test","https://ops.pinpop.test?x=y","https://ops.pinpop.test#x"))
            assertThatThrownBy(()->new DiscordSupportNotification("123","fixture-token",origin)).hasMessage("invalid support delivery configuration").hasCause(null);
        for(String url:List.of("https://discord.com/api/v10/webhooks/1/fixture-token?wait=true","http://localhost:12/api/v10/webhooks/1/fixture-token?wait=true","http://127.0.0.1:12/other?wait=true","http://127.0.0.1:12/api/v10/webhooks/1/fixture-token?wait=false"))
            assertThatThrownBy(()->new DiscordSupportNotification(URI.create(url),"https://ops.pinpop.test")).hasMessage("invalid support delivery configuration");
        assertThatThrownBy(()->new DiscordSupportNotification("123/../../","fixture-token","https://ops.pinpop.test")).hasMessage("invalid support delivery configuration");
    }
}
