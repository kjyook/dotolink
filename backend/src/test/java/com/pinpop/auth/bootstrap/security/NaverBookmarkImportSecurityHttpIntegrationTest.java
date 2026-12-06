package com.pinpop.auth.bootstrap.security;

import com.pinpop.auth.api.security.*;
import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.placeresolution.api.MapPlaceSearchOwnerResolver;
import com.pinpop.placeresolution.api.bookmarkimport.NaverBookmarkImportController;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase;
import com.pinpop.savedplacecard.api.MapPlaceSaveOwnerResolver;
import com.pinpop.savedplacecard.api.bookmarkimport.NaverBookmarkImportSaveController;
import com.pinpop.savedplacecard.api.enrichmentintent.EnrichmentIntentController;
import com.pinpop.savedplacecard.application.port.in.SaveNaverBookmarkImportBatchUseCase;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.core.Ordered;
import static org.assertj.core.api.Assertions.*;

/** Production SecurityFilterChain, real REQUEST/ASYNC dispatch and a body-read sentinel. No network except loopback. */
class NaverBookmarkImportSecurityHttpIntegrationTest {
    static final UUID OWNER=UUID.randomUUID(),SESSION=UUID.randomUUID(),CARD=UUID.randomUUID(),ITEM=UUID.randomUUID();
    static final String ROOT="/api/v3/naver-bookmark-imports/",CSRF="A".repeat(43);
    static final List<String> PATHS=List.of(ROOT+"preview",ROOT+"resolve",ROOT+"save-batches","/api/v3/saved-place-cards/enrichment-intents/query","/api/v3/saved-place-cards/"+CARD+"/enrichment-intents/retry");
    static final AtomicInteger READS=new AtomicInteger(),CALLS=new AtomicInteger();
    static final List<ResolveSessionUseCase.ResolveAccessCommand> AUTH=new CopyOnWriteArrayList<>();
    static final List<UUID> OWNERS=new CopyOnWriteArrayList<>();
    static final List<String> PREVIEW_URLS = new CopyOnWriteArrayList<>();
    static ConfigurableApplicationContext context;static int port;
    final HttpClient http=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    @BeforeAll static void start(){context=application(true);port=((WebServerApplicationContext)context).getWebServer().getPort();}
    @AfterAll static void stop(){context.close();}
    @BeforeEach void reset(){READS.set(0);CALLS.set(0);AUTH.clear();OWNERS.clear();PREVIEW_URLS.clear();}
    static ConfigurableApplicationContext application(boolean enabled){return application(enabled,true);}
    static ConfigurableApplicationContext application(boolean enabled,boolean graph){return new SpringApplicationBuilder(Application.class).web(WebApplicationType.SERVLET).run(
        "--server.port=0","--server.address=127.0.0.1","--spring.main.banner-mode=off","--pinpop.auth.enabled="+enabled,"--pinpop.auth.serving-enabled="+enabled,
        "--PINPOP_WEB_PUBLIC_ORIGIN=http://localhost:3000","--PINPOP_AUTH_TERMS_VERSION=terms-v1","--PINPOP_AUTH_PRIVACY_VERSION=privacy-v1","--test.import-graph="+graph);}
    HttpRequest.Builder request(int index){return HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+PATHS.get(index))).header("Content-Type","application/json").header("Idempotency-Key",UUID.randomUUID().toString());}
    HttpRequest.Builder cookie(int index,String token){return request(index).header("Cookie",AuthSecurityCookies.ACCESS+"="+token+"; "+AuthSecurityCookies.CSRF+"="+CSRF).header("Origin","http://localhost:3000").header("Sec-Fetch-Site","same-origin").header("X-PinPop-CSRF",CSRF);}
    HttpResponse<String> send(HttpRequest.Builder b,String body)throws Exception{return http.send(b.POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());}
    static String body(int index){return switch(index){
        case 0->"{\"url\":\"https://naver.me/fixture\"}";
        case 1->"{\"itemToken\":\"fixture\"}";
        case 2->"{\"schemaVersion\":\"naver-bookmark-save-batch.v1\",\"rows\":[{\"itemId\":\""+ITEM+"\",\"idempotencyKey\":\""+UUID.randomUUID()+"\",\"saveAuthorizationToken\":\"fixture\",\"saveRequest\":{\"saveProof\":\"fixture\",\"selectedCandidateIds\":[\"fixture\"],\"identityChoices\":[]}}]}";
        case 3->"{\"cardIds\":[\""+CARD+"\"]}";
        default->"{\"expectedGeneration\":\"1\"}";};}
    @Test void allFiveRoutesRecheckBearerAndCookieOnAsyncAndInvokeExactlyOnce()throws Exception{
        for(boolean web:List.of(false,true))for(int n=0;n<PATHS.size();n++){
            reset();var result=send(web?cookie(n,"opaque"):request(n).header("Authorization","Bearer opaque"),body(n));
            assertThat(result.statusCode()).as(PATHS.get(n)+" web="+web+" "+result.body()).isEqualTo(200);
            assertThat(AUTH).hasSize(2);assertThat(CALLS.get()).isEqualTo(1);assertThat(OWNERS).containsExactly(OWNER);assertThat(READS.get()).isGreaterThan(0);
            assertThat(AUTH).allSatisfy(c->{assertThat(c.source()).isEqualTo(web?ResolveSessionUseCase.CredentialSource.COOKIE:ResolveSessionUseCase.CredentialSource.BEARER);if(web){assertThat(c.csrfRequired()).isTrue();assertThat(c.csrfValue()).isEqualTo(CSRF);}});
            assertThat(result.headers().firstValue("Cache-Control").orElse("")).contains("no-store");assertThat(result.body()).doesNotContain(OWNER.toString(),"opaque");
        }
    }
    @Test void optInDeferredProjectionKeepsDefaultKeysAndRechecksAuthorityOnAsync()throws Exception{
        var json=new tools.jackson.databind.json.JsonMapper();
        String opt=body(3).replace("}",",\"projection\":\"deferred-v2\"}");
        var modern=send(cookie(3,"opaque"),opt);assertThat(modern.statusCode()).isEqualTo(200);
        var node=json.readTree(modern.body());assertThat(node.get("schemaVersion").asString()).isEqualTo("enrichment-intents.v2");
        var item=node.get("items").get(0);assertThat(item.size()).isEqualTo(18);assertThat(item.get("expiresAt").isNull()).isTrue();
        assertThat(item.get("waitState").asString()).isEqualTo("DEFERRED_CAPACITY");assertThat(item.get("executionDeadline").isNull()).isTrue();
        assertThat(AUTH).hasSize(2);assertThat(OWNERS).containsExactly(OWNER);reset();
        var legacy=send(cookie(3,"opaque"),body(3));assertThat(json.readTree(legacy.body()).get("items").get(0).size()).isEqualTo(12);
        for(String invalid:List.of(opt.replace("deferred-v2","future"),opt.replace("deferred-v2",""),opt.replace("}",",\"ownerId\":\""+OWNER+"\"}"))){
            reset();assertThat(send(cookie(3,"opaque"),invalid).statusCode()).isEqualTo(400);assertThat(CALLS.get()).isZero();
        }
        reset();var revoked=send(cookie(3,"AUTH_SESSION_REVOKED"),opt);assertThat(revoked.statusCode()).isEqualTo(401);
        assertThat(revoked.body()).doesNotContain(CARD.toString(),"firstAcceptedAt");assertThat(AUTH).hasSize(2);
    }
    @Test void missingInvalidConflictAndCsrfFailureReadNoBodyAndDoNoWork()throws Exception{
        for(int n=0;n<PATHS.size();n++)for(int kind=0;kind<4;kind++){
            reset();var b=request(n);if(kind==1)b.header("Authorization","Bearer invalid");if(kind==2)b.header("Authorization","Bearer opaque").header("Cookie","ambient=x");if(kind==3)b.header("Cookie",AuthSecurityCookies.ACCESS+"=opaque");
            var result=send(b,"not-json");assertThat(result.statusCode()).isEqualTo(kind==3?403:401);assertThat(READS.get()).isZero();assertThat(CALLS.get()).isZero();assertThat(OWNERS).isEmpty();
        }
    }
    @Test void revocationOrExpiredSessionSuppressesAlreadyComputedPayloadForEveryRoute()throws Exception{
        for(int n=0;n<PATHS.size();n++)for(String code:List.of("AUTH_SESSION_REVOKED","AUTH_ACCESS_EXPIRED","AUTH_ACCESS_INVALID")){
            reset();var result=send(cookie(n,code),body(n));assertThat(result.statusCode()).isEqualTo(401);assertThat(result.body()).contains(code).doesNotContain("computed-payload",CARD.toString(),ITEM.toString());
            assertThat(AUTH).hasSize(2);assertThat(CALLS.get()).isEqualTo(1);assertThat(result.headers().allValues("Set-Cookie")).hasSize(code.equals("AUTH_SESSION_REVOKED")?5:0);
        }
    }
    @Test void wrongMethodPathAndNonCanonicalUuidNeverReachBodyOrUseCases()throws Exception{
        for(String path:List.of(ROOT+"preview/extra",ROOT+"future",ROOT+"%70review",ROOT+"./preview",ROOT+"preview;x=1","/api/v3/saved-place-cards/not-a-uuid/enrichment-intents/retry","/api/v3/saved-place-cards/"+CARD.toString().toUpperCase()+"/enrichment-intents/retry")){
            reset();var result=send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Authorization","Bearer opaque"),"not-json");assertThat(result.statusCode()).isIn(400,401,403);assertThat(READS.get()).isZero();assertThat(CALLS.get()).isZero();
        }
        for(int n=0;n<PATHS.size();n++){
            reset();var result=http.send(request(n).header("Authorization","Bearer opaque").GET().build(),HttpResponse.BodyHandlers.ofString());assertThat(result.statusCode()).isIn(401,403);assertThat(READS.get()).isZero();assertThat(CALLS.get()).isZero();
        }
    }
    @Test void authenticatedWireBoundsRejectBeforeBatchOrProviderWork()throws Exception{
        for(int n=0;n<PATHS.size();n++){
            reset();int cap=n==0?16384:n==1?65536:n==2?2_097_152:n==3?8192:1024;
            var response=send(request(n).header("Authorization","Bearer opaque")," ".repeat(cap+1));
            assertThat(response.statusCode()).as(PATHS.get(n)+" "+response.body()).isEqualTo(413);assertThat(CALLS.get()).isZero();
        }
        for(String invalid:List.of(body(2).replace("\"schemaVersion\":","\"schemaVersion\":\"naver-bookmark-save-batch.v1\",\"schemaVersion\":"),body(2)+"{}",body(2).replace("\"rows\":[","\"unexpected\":true,\"rows\":["),"{\"schemaVersion\":\"naver-bookmark-save-batch.v1\",\"rows\":[]}")){
            reset();var result=send(request(2).header("Authorization","Bearer opaque"),invalid);assertThat(result.statusCode()).isEqualTo(400);assertThat(CALLS.get()).isZero();
        }
        reset();var chunked=HttpRequest.BodyPublishers.ofInputStream(()->new java.io.ByteArrayInputStream(new byte[2_097_153]));
        var result=http.send(request(2).header("Authorization","Bearer opaque").POST(chunked).build(),HttpResponse.BodyHandlers.ofString());assertThat(result.statusCode()).isEqualTo(413);assertThat(CALLS.get()).isZero();
    }
    @Test void previewPassesOnlyTheSingleHttpsUrlToTheUseCase() throws Exception {
        var json = new tools.jackson.databind.json.JsonMapper();
        String url = "https://naver.me/AbCd1234";
        String atLimit = "가".repeat(2047 - url.length()) + " " + url;
        for (String input : List.of(url, "[네이버지도] 내카페 " + url,
                "\t[네이버지도]\r\n내카페\u00a0" + url + "\u3000", atLimit)) {
            reset();
            var result = send(request(0).header("Authorization", "Bearer opaque"),
                    json.writeValueAsString(Map.of("url", input)));
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(PREVIEW_URLS).containsExactly(url);
            assertThat(result.body()).doesNotContain("내카페");
            assertThat(result.headers().firstValue("Cache-Control").orElseThrow()).isEqualTo("private, no-store");
        }
    }
    @Test void previewRejectsAmbiguousOrMalformedInputBeforeTheUseCase() throws Exception {
        var json = new tools.jackson.databind.json.JsonMapper();
        String url = "https://naver.me/AbCd1234";
        for (String input : List.of("", "내카페", "title" + url, url + " " + url, "HTTP://example.com " + url,
                "http://naver.me/AbCd1234", "HTTPS://naver.me/AbCd1234", url + " ".repeat(2049 - url.length()))) {
            var result = send(request(0).header("Authorization", "Bearer opaque"),
                    json.writeValueAsString(Map.of("url", input)));
            assertThat(result.statusCode()).isEqualTo(400);
            assertThat(result.body()).contains("INVALID_URL");
        }
        for (String input : List.of("{\"url\":42}", "{\"url\":\"\\ud800 " + url + "\"}",
                "{\"url\":\"title\\u0000 " + url + "\"}")) {
            var result = send(request(0).header("Authorization", "Bearer opaque"), input);
            assertThat(result.statusCode()).isEqualTo(400);
            assertThat(result.body()).contains("REQUEST_INVALID");
        }
        var resolve = send(request(1).header("Authorization", "Bearer opaque"), "{\"itemToken\":\"one\\ntwo\"}");
        assertThat(resolve.statusCode()).isEqualTo(400);
        assertThat(resolve.body()).contains("REQUEST_INVALID");
        assertThat(CALLS.get()).isZero();
    }
    @Test void authDisabledReturns503BeforeBodyForEveryRoute()throws Exception{
        try(var disabled=application(false)){
            int p=((WebServerApplicationContext)disabled).getWebServer().getPort();
            for(String path:PATHS){reset();var result=send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+p+path)),"not-json");assertThat(result.statusCode()).isEqualTo(503);assertThat(result.body()).contains("AUTH_DISABLED");assertThat(READS.get()).isZero();assertThat(CALLS.get()).isZero();}
        }
    }
    @Test void missingDefaultOffImportGraphReturns503ForAuthenticatedRequests()throws Exception{
        try(var disabled=application(true,false)){
            int p=((WebServerApplicationContext)disabled).getWebServer().getPort();
            for(int n=0;n<PATHS.size();n++){reset();var result=send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+p+PATHS.get(n))).header("Authorization","Bearer opaque").header("Content-Type","application/json").header("Idempotency-Key",UUID.randomUUID().toString()),body(n));assertThat(result.statusCode()).isEqualTo(503);assertThat(CALLS.get()).isZero();}
        }
    }
    static void called(UUID owner){CALLS.incrementAndGet();OWNERS.add(owner);}
    @TestConfiguration(proxyBeanMethods=false) @EnableAutoConfiguration(exclude=DataSourceAutoConfiguration.class)
    @Import({AuthSecurityBootstrapConfiguration.class,NaverBookmarkImportController.class,NaverBookmarkImportSaveController.class,EnrichmentIntentController.class})
    static class Application {
        @Bean ResolveSessionUseCase sessions(){return c->{AUTH.add(c);if(c.credential().equals("invalid")||AUTH.stream().filter(a->a.credential().equals(c.credential())).count()>1&&c.credential().startsWith("AUTH_"))throw new AuthSessionException(c.credential().equals("invalid")?AuthSessionException.Code.AUTH_ACCESS_INVALID:AuthSessionException.Code.valueOf(c.credential()));return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(OWNER,SESSION),c.source()==ResolveSessionUseCase.CredentialSource.COOKIE?ResolveSessionUseCase.Channel.WEB:ResolveSessionUseCase.Channel.NATIVE,ResolveSessionUseCase.State.ACTIVE,false);};}
        @Bean MapPlaceSearchOwnerResolver searchOwner(){return a->a!=null&&a.getPrincipal() instanceof RequestPrincipal p?p.userId():null;}
        @Bean MapPlaceSaveOwnerResolver saveOwner(){return a->a!=null&&a.getPrincipal() instanceof RequestPrincipal p?p.userId():null;}
        @Bean NaverBookmarkImportUseCase imports(org.springframework.core.env.Environment environment){
            if(!environment.getProperty("test.import-graph",Boolean.class,false))return new com.pinpop.placeresolution.application.service.bookmarkimport.NaverBookmarkImportService(()->false,"",null,null,null,null,null,java.time.Clock.systemUTC(),System::nanoTime,Thread::sleep);
            return new NaverBookmarkImportUseCase(){
            public Preview preview(UUID owner,String url,long deadline,java.util.function.BooleanSupplier cancelled){called(owner);PREVIEW_URLS.add(url);return new Preview("computed-payload",UUID.randomUUID(),Instant.now(),Instant.now().plusSeconds(60),"synthetic",0,0,Completeness.COMPLETE,SelectionScope.NONE,null,List.of());}
            public Resolution resolve(UUID owner,String token,long deadline,java.util.function.BooleanSupplier cancelled){called(owner);return new Resolution(ResolutionState.NEEDS_CHECK,ItemReason.NO_UNIQUE_MATCH,null,null,null,null);}
        };}
        @Bean @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="test.import-graph",havingValue="true") SaveNaverBookmarkImportBatchUseCase batch(){return (owner,rows,deadline)->{called(owner);return new SaveNaverBookmarkImportBatchUseCase.Result("computed-payload",List.of(new SaveNaverBookmarkImportBatchUseCase.Item(ITEM,SaveNaverBookmarkImportBatchUseCase.State.SAVED,CARD,UUID.randomUUID(),1L,null,null)));};}
        @Bean @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="test.import-graph",havingValue="true") EnrichmentIntentUseCase intents(){return new EnrichmentIntentUseCase(){
            public boolean available(){return true;}public void recordSaved(UUID o,UUID e,UUID c,UUID p,String digest,Instant until){throw new AssertionError();}public void cancelPending(UUID o,UUID c){throw new AssertionError();}
            public List<Status> query(UUID owner,List<UUID> ids,long deadline){called(owner);return List.of(status());}
            public List<DeferredStatus> queryDeferred(UUID owner,List<UUID> ids,long deadline){called(owner);var now=Instant.now();return List.of(new DeferredStatus(new Status(CARD,"1",State.WAITING,null,null,null,Reason.BACKLOG_FULL,null,now,null,false,now),"DEFERRED_CAPACITY",now.minusSeconds(108000),null,null,null,null));}
            public Status retry(UUID owner,UUID card,long expected,String key,long deadline){called(owner);return status();}
            Status status(){return new Status(CARD,"1",State.WAITING,null,null,null,null,Instant.now().plusSeconds(100),Instant.now(),null,false,Instant.now());}
        };}
        @Bean FilterRegistrationBean<Filter> bodySentinel(){
            Filter f=(request,response,chain)->chain.doFilter(new HttpServletRequestWrapper((HttpServletRequest)request){@Override public ServletInputStream getInputStream()throws IOException{READS.incrementAndGet();return super.getInputStream();}},response);
            var registration=new FilterRegistrationBean<>(f);registration.setOrder(Ordered.HIGHEST_PRECEDENCE);registration.setAsyncSupported(true);registration.setDispatcherTypes(DispatcherType.REQUEST,DispatcherType.ASYNC);return registration;
        }
    }
}
