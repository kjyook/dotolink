package com.pinpop.auth.bootstrap.security;

import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.recommendation.api.DayRecommendationController;
import com.pinpop.recommendation.application.port.in.*;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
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

class DayRecommendationSecurityHttpIntegrationTest {
    static final UUID OWNER=UUID.randomUUID(),EPOCH=UUID.randomUUID();static final String CSRF="A".repeat(43),PATH="/api/v2/recommendations";
    static final AtomicInteger READS=new AtomicInteger(),CALLS=new AtomicInteger();static final List<ResolveSessionUseCase.ResolveAccessCommand> AUTH=new CopyOnWriteArrayList<>();
    static ConfigurableApplicationContext context;static int port;final HttpClient http=HttpClient.newHttpClient();
    @BeforeAll static void start(){context=boot(true);port=((WebServerApplicationContext)context).getWebServer().getPort();}
    @AfterAll static void stop(){context.close();}
    @BeforeEach void reset(){READS.set(0);CALLS.set(0);AUTH.clear();}
    static ConfigurableApplicationContext boot(boolean graph){return new SpringApplicationBuilder(Application.class).web(WebApplicationType.SERVLET).run(
        "--server.port=0","--server.address=127.0.0.1","--spring.main.banner-mode=off","--pinpop.auth.enabled=true","--pinpop.auth.serving-enabled=true",
        "--PINPOP_WEB_PUBLIC_ORIGIN=http://localhost:3000","--PINPOP_AUTH_TERMS_VERSION=terms-v1","--PINPOP_AUTH_PRIVACY_VERSION=privacy-v1","--test.day-graph="+graph);}
    HttpRequest.Builder request(int p){return HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+p+PATH)).header("Content-Type","application/json");}
    HttpResponse<String> send(HttpRequest.Builder builder,String body)throws Exception{return http.send(builder.POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());}
    @Test void existingBearerAndCookieCsrfReachTheNewApiWithUntouchedBodyAndPrincipal()throws Exception{
        for(boolean web:List.of(false,true)){
            reset();var builder=request(port);
            if(web)builder.header("Cookie",AuthSecurityCookies.ACCESS+"=opaque; "+AuthSecurityCookies.CSRF+"="+CSRF).header("Origin","http://localhost:3000").header("Sec-Fetch-Site","same-origin").header("X-PinPop-CSRF",CSRF);
            else builder.header("Authorization","Bearer opaque");
            var result=send(builder,"{\"query\":\"조용한 식당\",\"scope\":\"MY_PLACES\"}");assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
            assertThat(CALLS.get()).isEqualTo(1);assertThat(READS.get()).isGreaterThan(0);assertThat(AUTH).singleElement().satisfies(c->assertThat(c.source()).isEqualTo(web?ResolveSessionUseCase.CredentialSource.COOKIE:ResolveSessionUseCase.CredentialSource.BEARER));
            assertThat(result.body()).contains("pinpop-day-recommendation.v1").doesNotContain(OWNER.toString(),"opaque");assertThat(result.headers().firstValue("Cache-Control").orElse("")).contains("private","no-store");
        }
    }
    @Test void authenticationCsrfAndRestrictedSessionsRejectBeforeReadingBodyOrPaidWork()throws Exception{
        for(String token:List.of("","invalid","pending","policy","cookie")){
            reset();var builder=request(port);if(token.equals("cookie"))builder.header("Cookie",AuthSecurityCookies.ACCESS+"=opaque");else if(!token.isEmpty())builder.header("Authorization","Bearer "+token);
            var result=send(builder,"not-json");assertThat(result.statusCode()).as(token+" "+result.body()).isIn(401,403);assertThat(READS.get()).isZero();assertThat(CALLS.get()).isZero();
        }
    }
    @Test void authenticatedInvalidAndOversizedBodiesDoNotReachRecommendationAndOffGraphDoesNotReadBody()throws Exception{
        assertThat(send(request(port).header("Authorization","Bearer opaque")," ".repeat(131073)).statusCode()).isEqualTo(413);assertThat(CALLS.get()).isZero();
        assertThat(send(request(port).header("Authorization","Bearer opaque"),"{\"query\":\"x\",\"scope\":\"MY_PLACES\",\"ownerId\":\"foreign\"}").statusCode()).isEqualTo(400);assertThat(CALLS.get()).isZero();
        try(var disabled=boot(false)){reset();int p=((WebServerApplicationContext)disabled).getWebServer().getPort();assertThat(send(request(p).header("Authorization","Bearer opaque"),"not-json").statusCode()).isEqualTo(503);assertThat(READS.get()).isZero();assertThat(CALLS.get()).isZero();}
    }
    @TestConfiguration(proxyBeanMethods=false) @EnableAutoConfiguration(exclude=DataSourceAutoConfiguration.class)
    @Import(AuthSecurityBootstrapConfiguration.class) static class Application {
        @Bean ResolveSessionUseCase sessions(){return c->{AUTH.add(c);if(c.credential().equals("invalid"))throw new AuthSessionException(AuthSessionException.Code.AUTH_ACCESS_INVALID);
            return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(OWNER,UUID.randomUUID()),c.source()==ResolveSessionUseCase.CredentialSource.COOKIE?ResolveSessionUseCase.Channel.WEB:ResolveSessionUseCase.Channel.NATIVE,c.credential().equals("pending")?ResolveSessionUseCase.State.PENDING_CONFIRMATION:ResolveSessionUseCase.State.ACTIVE,c.credential().equals("policy"));};}
        @Bean DayRecommendationController controller(org.springframework.beans.factory.ObjectProvider<DayRecommendationUseCase> cases){return new DayRecommendationController(cases,p->((RequestPrincipal)p).userId());}
        @Bean @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="test.day-graph",havingValue="true") DayRecommendationUseCase service(){return r->{assertThat(r.owner()).isEqualTo(OWNER);assertThat(r.query()).isEqualTo("조용한 식당");CALLS.incrementAndGet();return new DayRecommendationUseCase.Result("pinpop-day-recommendation.v1",EPOCH,"EMPTY","PLACE",r.scope(),List.of(),null,List.of(),List.of());};}
        @Bean FilterRegistrationBean<Filter> bodyReads(){Filter f=(request,response,chain)->chain.doFilter(new HttpServletRequestWrapper((HttpServletRequest)request){@Override public ServletInputStream getInputStream()throws IOException{READS.incrementAndGet();return super.getInputStream();}},response);
            var registration=new FilterRegistrationBean<>(f);registration.setOrder(Ordered.HIGHEST_PRECEDENCE);return registration;}
    }
}
