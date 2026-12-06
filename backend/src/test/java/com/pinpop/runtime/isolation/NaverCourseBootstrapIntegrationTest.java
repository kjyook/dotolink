package com.pinpop.runtime.isolation;

import static org.assertj.core.api.Assertions.*;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import javax.sql.DataSource;
import com.pinpop.auth.api.security.*;
import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import com.pinpop.placeresolution.application.service.NeutralPlaceAccessService;
import com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralPlaceAuthorityStore;
import com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.bootstrap.courseprojection.CoursePlaceProjectionBootstrapConfiguration;
import com.pinpop.savedplacecourse.bootstrap.SavedPlaceCourseBootstrapConfiguration;
import com.pinpop.savedplacecourse.bootstrap.database.SavedPlaceCourseDatabaseBootstrapConfiguration;
import com.pinpop.savedplacecourse.bootstrap.database.SavedPlaceCourseCatalogReadiness;
import org.junit.jupiter.api.Test;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.health.contributor.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Only Auth session resolution is synthetic. Course bootstrap, catalog, service, SQL and HTTP are actual. */
class NaverCourseBootstrapIntegrationTest {
    static DisposableNaverDatabase database;
    static final UUID OWNER=UUID.fromString("30000000-0000-4000-8000-000000000001");
    @Test void freshAndUpgradedV30ActivateTheActualCourseGraphAndAuthenticatedRoutes() throws Exception {
        for(boolean upgrade:List.of(false,true))try(var db=new DisposableNaverDatabase()) {
            database=db;if(upgrade){db.migrate(29);db.provision();}db.migrate(30);db.provision();
            db.admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:owner,'ACTIVE',now(),now())").param("owner",OWNER).update();
            var store=new JdbcNeutralPlacePersistenceStore(JdbcClient.create(db.runtime));
            var tx=new TransactionTemplate(new JdbcTransactionManager(db.runtime));
            UUID card=tx.execute(status->store.privateCard(OWNER,"https://www.instagram.com/p/CourseBootstrap/",new com.pinpop.savedplacecard.domain.UserConfirmedPlace(UUID.randomUUID(),"내 장소","내 주소","127.000000000000000","37.000000000000000",null),Instant.now()).cardId());
            try(var context=new SpringApplicationBuilder(Application.class).web(WebApplicationType.SERVLET).profiles("api").run("--server.port=0","--spring.main.banner-mode=off","--logging.level.root=ERROR","--pinpop.saved-place-courses.enabled=true")) {
                assertThat(context.getBean("savedPlaceCourseUseCase")).isInstanceOf(com.pinpop.savedplacecourse.application.service.SavedPlaceCourseService.class);
                int port=((WebServerApplicationContext)context).getWebServer().getPort();var client=HttpClient.newHttpClient();String base="http://127.0.0.1:"+port+"/api/v1/saved-place-courses";
                var request=HttpRequest.newBuilder(URI.create(base)).header("Authorization","Bearer pp_at_v1."+"A".repeat(43)).header("X-PinPop-Place-Contract","neutral-v2");
                var empty=client.send(request.GET().build(),HttpResponse.BodyHandlers.ofString());assertThat(empty.statusCode()).isEqualTo(200);assertThat(empty.body()).contains("saved-place-course.neutral.v2");
                var saved=client.send(request.header("Content-Type","application/json").header("Idempotency-Key",UUID.randomUUID().toString()).POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"내 코스\",\"cardIds\":[\""+card+"\"]}")).build(),HttpResponse.BodyHandlers.ofString());assertThat(saved.statusCode()).as(saved.body()).isEqualTo(201);assertThat(saved.body()).contains("saved-place-course.neutral.v2");
                assertThat(db.admin.sql("select count(*) from pinpop.user_place_courses where user_id=:owner").param("owner",OWNER).query(Long.class).single()).isOne();
                var anonymous=client.send(HttpRequest.newBuilder(URI.create(base)).GET().build(),HttpResponse.BodyHandlers.ofString());assertThat(anonymous.statusCode()).isEqualTo(401);
            } finally {database=null;}
        }
    }
    @Configuration(proxyBeanMethods=false)
    @EnableAutoConfiguration(exclude=DataSourceAutoConfiguration.class)
    @Import({SavedPlaceCourseBootstrapConfiguration.class,SavedPlaceCourseDatabaseBootstrapConfiguration.class,CoursePlaceProjectionBootstrapConfiguration.class})
    static class Application {
        @Bean DataSource source(){return database.runtime;}
        @Bean JdbcClient jdbc(DataSource source){return JdbcClient.create(source);}
        @Bean JdbcTransactionManager manager(DataSource source){return new JdbcTransactionManager(source);}
        @Bean Clock clock(){return Clock.systemUTC();}
        @Bean(name="postgresqlAuthHealthIndicator") HealthIndicator databasePrerequisite(JdbcClient jdbc){return ()->jdbc.sql("select 1").query(Integer.class).single()==1?Health.up().build():Health.down().build();}
        @Bean NeutralCourseProjectionSupport neutral(JdbcClient jdbc,DataSource source,Clock clock){return new NeutralCourseProjectionSupport(new NeutralPlaceAccessService(new JdbcNeutralPlaceAuthorityStore(new JdbcTemplate(source)),Map::of,()->false,clock),new JdbcNeutralPlacePersistenceStore(jdbc));}
        @Bean AuthRuntimeSettings auth(){return new AuthRuntimeSettings(true,true,false,false,false,"http://localhost:3000","terms-v1","privacy-v1","");}
        @Bean AuthSecurityCookies cookies(){return new AuthSecurityCookies();}
        @Bean AuthProblemWriter problems(){return new AuthProblemWriter();}
        @Bean AuthCookieWriter writer(){return new AuthCookieWriter();}
        @Bean AuthRequestSecurity security(AuthRuntimeSettings settings,AuthSecurityCookies cookies){return new AuthRequestSecurity(settings,cookies);}
        @Bean ResolveSessionUseCase sessions(){return command->new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(OWNER,UUID.fromString("30000000-0000-4000-8000-000000000002")),ResolveSessionUseCase.Channel.NATIVE,ResolveSessionUseCase.State.ACTIVE,false);}
    }
}
