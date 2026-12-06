package com.pinpop.auth.bootstrap.security;

import static com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase.*;
import static org.assertj.core.api.Assertions.*;

import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.placeenrichment.api.OperatorEnrichmentController;
import com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;

class OperatorEnrichmentSecurityHttpIntegrationTest {
    private static final UUID ACTOR=UUID.randomUUID(),SESSION=UUID.randomUUID(),BATCH=UUID.randomUUID();
    private static final UUID PLACE=UUID.fromString("00000000-0000-5000-8000-0000000000ab");
    private static final String PLACES="/api/v1/ops/places",RETRIES="/api/v1/ops/place-enrichment-retries";
    private static final String CSRF="A".repeat(43);
    private static final AtomicInteger BODY=new AtomicInteger(),CALLS=new AtomicInteger(),MUTATIONS=new AtomicInteger();
    private static final AtomicBoolean AUTHORIZED=new AtomicBoolean(true),REVOKE_ON_ASYNC=new AtomicBoolean(false);
    private static final List<ResolveSessionUseCase.ResolveAccessCommand> AUTH=new CopyOnWriteArrayList<>();
    private static ConfigurableApplicationContext context;
    private static int port;

    @BeforeAll static void start() {
        context=new SpringApplicationBuilder(Application.class).web(WebApplicationType.SERVLET).run(
                "--server.port=0","--server.address=127.0.0.1","--spring.main.banner-mode=off",
                "--pinpop.auth.enabled=true","--pinpop.auth.serving-enabled=true","--pinpop.support.ops-enabled=true",
                "--pinpop.place-enrichment-ops.enabled=true","--PINPOP_WEB_PUBLIC_ORIGIN=http://localhost:3000",
                "--PINPOP_AUTH_TERMS_VERSION=terms-v1","--PINPOP_AUTH_PRIVACY_VERSION=privacy-v1");
        port=((WebServerApplicationContext)context).getWebServer().getPort();
    }
    @AfterAll static void stop() { context.close(); }
    @BeforeEach void reset() { BODY.set(0); CALLS.set(0); MUTATIONS.set(0); AUTH.clear(); AUTHORIZED.set(true); REVOKE_ON_ASYNC.set(false); }

    @Test void exactCookieRoutesReauthorizeAsyncAndUseOnlySessionActor() throws Exception {
        for (String path:List.of(PLACES,PLACES+"/"+PLACE+"/enrichment",RETRIES+"/"+BATCH)) {
            AUTH.clear();
            var result=get(cookie(path));
            assertThat(result.statusCode()).as(path).isEqualTo(200);
            assertThat(result.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(result.headers().firstValue("Referrer-Policy")).contains("no-referrer");
            assertThat(AUTH).hasSize(2).allMatch(auth->auth.source()==ResolveSessionUseCase.CredentialSource.COOKIE);
        }
        assertThat(BODY).hasValue(0);
        AUTH.clear();
        var result=post(cookie(RETRIES),valid());
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(AUTH).hasSize(2).allSatisfy(auth->{
            assertThat(auth.source()).isEqualTo(ResolveSessionUseCase.CredentialSource.COOKIE);
            assertThat(auth.csrfRequired()).isTrue();
            assertThat(auth.csrfValue()).isEqualTo(CSRF);
        });
        assertThat(CALLS).hasValue(4);
        assertThat(MUTATIONS).hasValue(1);
        assertThat(BODY).hasPositiveValue();
    }

    @Test void missingBearerCsrfAndOperatorAuthorityAreRejectedBeforeBody() throws Exception {
        assertThat(post(request(RETRIES),"not-json").statusCode()).isEqualTo(401);
        assertThat(post(request(RETRIES).header("Authorization","Bearer fixture"),"not-json").statusCode()).isEqualTo(401);
        assertThat(post(request(RETRIES).header("Cookie",AuthSecurityCookies.ACCESS+"=fixture"),"not-json").statusCode()).isEqualTo(403);
        AUTHORIZED.set(false);
        assertThat(post(cookie(RETRIES),"not-json").statusCode()).isEqualTo(403);
        assertThat(BODY).hasValue(0);
        assertThat(CALLS).hasValue(0);
        assertThat(MUTATIONS).hasValue(0);
    }

    @Test void routeVariantsAndMalformedWireCannotReachMutation() throws Exception {
        for (String path:List.of(RETRIES+"/",RETRIES+"/extra",RETRIES.replace("place-","%70lace-"),PLACES,RETRIES+";x=y")) {
            assertThat(post(cookie(path),"not-json").statusCode()).isIn(400,401,403,404);
        }
        for (String path:List.of(PLACES+"/"+PLACE.toString().toUpperCase()+"/enrichment",RETRIES+"/"+PLACE,PLACES+"//"+PLACE+"/enrichment")) {
            assertThat(get(cookie(path)).statusCode()).isIn(400,401,403,404);
        }
        assertThat(BODY).hasValue(0);
        assertThat(CALLS).hasValue(0);
        assertThat(post(cookie(RETRIES),valid()+"{}").statusCode()).isEqualTo(400);
        assertThat(post(cookie(RETRIES),valid().replace("\"selections\":","\"selections\":[],\"selections\":")).statusCode()).isEqualTo(400);
        assertThat(post(cookie(RETRIES),valid().replace("\"selectionVersion\":","\"owner\":\"fixture\",\"selectionVersion\":")).statusCode()).isEqualTo(400);
        assertThat(post(cookie(RETRIES)," ".repeat(REQUEST_BYTES+1)).statusCode()).isEqualTo(413);
        assertThat(MUTATIONS).hasValue(0);
    }

    @Test void sessionRevocationOnAsyncSuppressesComputedPlacePayload() throws Exception {
        REVOKE_ON_ASYNC.set(true);
        var result=get(cookie(PLACES+"/"+PLACE+"/enrichment"));
        assertThat(result.statusCode()).isEqualTo(401);
        assertThat(AUTH).hasSize(2);
        assertThat(CALLS).hasValue(1);
        assertThat(result.body()).contains("AUTH_SESSION_REVOKED").doesNotContain("computed-fixture-label");
        assertThat(MUTATIONS).hasValue(0);
    }

    private static HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path));
    }
    private static HttpRequest.Builder cookie(String path) {
        return request(path).header("Cookie",AuthSecurityCookies.ACCESS+"=fixture; "+AuthSecurityCookies.CSRF+"="+CSRF)
                .header("Origin","http://localhost:3000").header("Sec-Fetch-Site","same-origin").header("X-PinPop-CSRF",CSRF);
    }
    private static HttpResponse<String> get(HttpRequest.Builder request) throws Exception { return send(request.GET().build()); }
    private static HttpResponse<String> post(HttpRequest.Builder request,String body) throws Exception {
        return send(request.header("Content-Type","application/json").header("Idempotency-Key","ops-enrich-v1."+Instant.now().toEpochMilli()+"."+BATCH)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }
    private static HttpResponse<String> send(HttpRequest request) throws Exception {
        try (var client=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            return client.send(request,HttpResponse.BodyHandlers.ofString());
        }
    }
    private static String valid() {
        return "{\"selections\":[{\"publicPlaceId\":\""+PLACE+"\",\"selectionVersion\":\""+("a".repeat(64))+"\"}]}";
    }
    private static void called(UUID actor) { assertThat(actor).isEqualTo(ACTOR);CALLS.incrementAndGet(); }

    @TestConfiguration(proxyBeanMethods=false)
    @EnableAutoConfiguration(exclude=DataSourceAutoConfiguration.class)
    @Import({AuthSecurityBootstrapConfiguration.class,OperatorEnrichmentController.class})
    static class Application {
        @Bean ResolveSessionUseCase sessions() {
            return command->{
                AUTH.add(command);
                if(REVOKE_ON_ASYNC.get() && AUTH.size()>1) throw new AuthSessionException(AuthSessionException.Code.AUTH_SESSION_REVOKED);
                return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(ACTOR,SESSION),
                        ResolveSessionUseCase.Channel.WEB,ResolveSessionUseCase.State.ACTIVE,false);
            };
        }
        @Bean OperatorEnrichmentController.Actor actor() {
            return ()->{
                var auth=org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
                return auth!=null&&auth.getPrincipal() instanceof RequestPrincipal value?value.userId():null;
            };
        }
        @Bean OperatorEnrichmentUseCase operations() {
            return new OperatorEnrichmentUseCase() {
                public void authorizeSubmission(UUID actor) {
                    assertThat(actor).isEqualTo(ACTOR);
                    if(!AUTHORIZED.get())throw new Rejected(Failure.FORBIDDEN);
                }
                public Page list(UUID actor, Filters filters) { called(actor);return new Page(List.of(),null); }
                public Detail detail(UUID actor,UUID id) {
                    called(actor);
                    return new Detail(new Row(id,"computed-fixture-label",null,Filter.NOT_REQUESTED,null,null,0,Phase.IDLE,
                            null,null,null,null,null,null,null,true,null,Mode.FULL,"a".repeat(64),null),null,false);
                }
                public Batch batch(UUID actor,UUID id) { called(actor);return new Batch(id,List.of(),List.of()); }
                public Batch submit(UUID actor,String key,List<Selection> selections) {
                    called(actor);MUTATIONS.incrementAndGet();
                    assertThat(selections).containsExactly(new Selection(PLACE,"a".repeat(64)));
                    return new Batch(BATCH,List.of(),List.of());
                }
            };
        }
        @Bean FilterRegistrationBean<jakarta.servlet.Filter> countReads() {
            var registration=new FilterRegistrationBean<jakarta.servlet.Filter>((request,response,chain)->
                chain.doFilter(new HttpServletRequestWrapper((HttpServletRequest)request) {
                    @Override public ServletInputStream getInputStream() throws IOException {
                        BODY.incrementAndGet();return super.getInputStream();
                    }
                },response));
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            registration.setDispatcherTypes(EnumSet.of(DispatcherType.REQUEST));
            registration.setAsyncSupported(true);
            return registration;
        }
    }
}
