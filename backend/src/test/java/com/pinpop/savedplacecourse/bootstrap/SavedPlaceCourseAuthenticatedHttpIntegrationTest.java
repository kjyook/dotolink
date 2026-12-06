package com.pinpop.savedplacecourse.bootstrap;

import static org.assertj.core.api.Assertions.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import com.pinpop.auth.api.security.*;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.bootstrap.courseprojection.CoursePlaceProjectionBootstrapConfiguration;
import com.pinpop.savedplacecourse.api.SavedPlaceCourseAvailability;
import com.pinpop.savedplacecourse.application.port.in.*;
import com.pinpop.savedplacecourse.bootstrap.database.SavedPlaceCourseDatabaseBootstrapConfiguration;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.*;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessResourceFailureException;

/** Real loopback HTTP, existing Auth authority, synthetic application outcomes and no DB/provider. */
class SavedPlaceCourseAuthenticatedHttpIntegrationTest {
    private static final UUID OWNER=UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID SESSION=UUID.fromString("10000000-0000-4000-8000-000000000002");
    private static final UUID COURSE=UUID.fromString("10000000-0000-4000-8000-000000000003");
    private static final UUID SCHEDULE=UUID.fromString("10000000-0000-4000-8000-000000000004");
    private static final String KEY="10000000-0000-4000-8000-000000000005";
    private static final String CSRF="A".repeat(43);
    private static final String COURSES="/api/v1/saved-place-courses",SCHEDULES="/api/v1/saved-place-schedules";
    private static final List<ResolveSessionUseCase.ResolveAccessCommand> RESOLUTIONS=new CopyOnWriteArrayList<>();
    private static final List<Object> BUSINESS=new CopyOnWriteArrayList<>();
    private static final AtomicReference<String> AUTH_MODE=new AtomicReference<>("ACTIVE");
    private static final AtomicReference<CourseResult.Reason> REASON=new AtomicReference<>();
    private static ConfigurableApplicationContext off,on,unready,dayOff;
    private final HttpClient client=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    @BeforeAll static void start() {off=boot(false,true);on=boot(true,true);unready=boot(true,false);dayOff=boot(true,true,false);}
    @AfterAll static void stop() {for(var context:new ConfigurableApplicationContext[]{off,on,unready,dayOff})if(context!=null)context.close();}
    @BeforeEach void reset() {RESOLUTIONS.clear();BUSINESS.clear();AUTH_MODE.set("ACTIVE");REASON.set(null);}
    private static ConfigurableApplicationContext boot(boolean enabled,boolean fixture) { return boot(enabled,fixture,true); }
    private static ConfigurableApplicationContext boot(boolean enabled,boolean fixture,boolean dayEnabled) {
        return new SpringApplicationBuilder(TestApplication.class).web(WebApplicationType.SERVLET).run(
                "--server.port=0","--spring.main.banner-mode=off","--logging.level.root=ERROR",
                "--pinpop.recommendation.enabled=true","--pinpop.recommendation.day-itinerary-enabled="+dayEnabled,"--pinpop.saved-place-courses.enabled="+enabled,"--test.course-usecase.enabled="+fixture);
    }
    @Test void dayRoutesUseExistingAuthAndRequireTheNeutralV2Contract() throws Exception {
        String path="/api/v1/day-itineraries";
        authProblem(send(on,path,"POST","not-json"),401,"AUTH_ACCESS_MISSING");
        courseProblem(send(on,path,"POST",dayBody(),"Authorization","Bearer opaque","Idempotency-Key",KEY),409,"PLACE_CONTRACT_REQUIRED");
        var created=send(on,path,"POST",dayBody(),"Content-Type","application/json","Authorization","Bearer opaque","Idempotency-Key",KEY,"X-PinPop-Place-Contract","neutral-v2");
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.body()).contains("pinpop-day-itinerary-mutation.v1","CREATE_DAY_ITINERARY",SESSION.toString());
        assertThat(BUSINESS).hasSize(1);
        assertThat(((CourseCommands.DayMutation)BUSINESS.getFirst()).ownerId()).isEqualTo(OWNER);
        privateHeaders(created);
        var csrf=send(on,path,"POST",dayBody(),"Cookie","__Host-pinpop_access=opaque; __Host-pinpop_csrf="+CSRF,
                "Origin","http://attacker.invalid","X-PinPop-CSRF",CSRF);
        assertThat(csrf.statusCode()).isEqualTo(403);
        assertThat(BUSINESS).hasSize(1);
    }
    @Test void dayFlagOffStopsOnlyNewCreationAndKeepsTheReaderAndEditorAvailable() throws Exception {
        courseProblem(send(dayOff,"/api/v1/day-itineraries","POST","not-json","Authorization","Bearer opaque"),503,"COURSE_TEMPORARILY_UNAVAILABLE");
        assertThat(BUSINESS).isEmpty();
        var edited=send(dayOff,"/api/v1/day-itineraries/"+SCHEDULE,"PUT",dayBody(),"Content-Type","application/json","Authorization","Bearer opaque",
                "Idempotency-Key",KEY,"X-PinPop-Expected-Revision","2","X-PinPop-Place-Contract","neutral-v2");
        assertThat(edited.statusCode()).isEqualTo(200);
        assertThat(edited.body()).contains("UPDATE_DAY_ITINERARY","\"revision\":3");
        var detail=send(dayOff,SCHEDULES+"/"+SCHEDULE+"?projection=day-itinerary-v1","GET",null,
                "Authorization","Bearer opaque","X-PinPop-Place-Contract","neutral-v2");
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(detail.body()).contains("pinpop-day-itinerary-detail.v1","REUSABLE","\"timetable\":null","saved-place-course.neutral.v2");
    }
    private static String dayBody() {
        return "{\"name\":\"하루 일정\",\"plannedForDate\":\"2026-11-12\",\"stops\":[{\"cardId\":\""+COURSE+"\",\"arrivalTime\":\"10:00\",\"stayMinutes\":60,\"travelMinutesToNext\":0}]}";
    }
    @Test void anonymousMalformedAndRevokedCredentialsPrecedeTheDisabledFeature() throws Exception {
        authProblem(send(off,COURSES+"/not-uuid","PUT","not-json"),401,"AUTH_ACCESS_MISSING");
        authProblem(send(off,COURSES,"POST","bad-json","Authorization","Bearer "),400,"AUTH_CREDENTIAL_MALFORMED");
        assertThat(RESOLUTIONS).isEmpty();AUTH_MODE.set("REVOKED");
        authProblem(send(off,COURSES,"POST","bad-json","Authorization","Bearer opaque"),401,"AUTH_SESSION_REVOKED");
        assertThat(RESOLUTIONS).hasSize(1);assertThat(BUSINESS).isEmpty();
    }
    @Test void originFetchAndCsrfRejectionsRunBeforeSessionLookupEvenWhenDisabled() throws Exception {
        String cookies="__Host-pinpop_access=opaque; __Host-pinpop_csrf="+CSRF;
        for (String[] headers:List.of(
                new String[]{"Cookie",cookies,"Origin","http://attacker.invalid","Sec-Fetch-Site","same-origin","X-PinPop-CSRF",CSRF},
                new String[]{"Cookie",cookies,"Origin","http://localhost:3000","Sec-Fetch-Site","cross-site","X-PinPop-CSRF",CSRF},
                new String[]{"Cookie",cookies,"Origin","http://localhost:3000","Sec-Fetch-Site","same-origin","X-PinPop-CSRF","mismatch"})) {
            var rejected=send(off,COURSES,"POST","bad-json",headers);
            assertThat(rejected.statusCode()).isEqualTo(403);assertThat(rejected.body()).contains("AUTH_").doesNotContain("COURSE_");
        }
        assertThat(RESOLUTIONS).isEmpty();assertThat(BUSINESS).isEmpty();
    }
    @Test void bearerRejectsAmbientAndConflictingCookiesWithoutSessionLookup() throws Exception {
        for(String cookie:List.of("ambient=anything","__Host-pinpop_access=opaque"))
            authProblem(send(off,COURSES,"GET",null,"Authorization","Bearer opaque","Cookie",cookie),401,"AUTH_CREDENTIAL_CONFLICT");
        assertThat(RESOLUTIONS).isEmpty();assertThat(BUSINESS).isEmpty();
    }
    @Test void existingAuthUnavailableConfirmationAndPolicyPrecedeFeature503() throws Exception {
        for (String[] expected:List.of(new String[]{"UNAVAILABLE","503","AUTH_INTERNAL_RETRYABLE"},
                new String[]{"CONFIRM","403","AUTH_SESSION_CONFIRMATION_REQUIRED"},
                new String[]{"POLICY","403","AUTH_POLICY_ACCEPTANCE_REQUIRED"})) {
            AUTH_MODE.set(expected[0]);authProblem(send(off,COURSES,"POST","bad-json","Authorization","Bearer opaque"),Integer.parseInt(expected[1]),expected[2]);
        }
        assertThat(RESOLUTIONS).hasSize(3);assertThat(BUSINESS).isEmpty();
    }
    @Test void authenticatedFlagOffNeverDecodesBusinessBodyQueryOrMetadataAndHasNoDatabaseRequirements() throws Exception {
        for(String[] request:List.of(new String[]{COURSES+"/not-a-uuid?unexpected=1","PUT"},new String[]{SCHEDULES+"?limit=invalid","GET"},new String[]{COURSES,"POST"})) {
            var response=send(off,request[0],request[1],request[1].equals("GET")?null:"not-json",
                    "Authorization","Bearer opaque","Idempotency-Key","bad","X-PinPop-Expected-Revision","bad");
            courseProblem(response,503,"COURSE_TEMPORARILY_UNAVAILABLE");
        }
        var web=send(off,COURSES,"POST","not-json","Cookie","__Host-pinpop_access=opaque; __Host-pinpop_csrf="+CSRF,
                "Origin","http://localhost:3000","Sec-Fetch-Site","same-origin","X-PinPop-CSRF",CSRF);
        courseProblem(web,503,"COURSE_TEMPORARILY_UNAVAILABLE");
        assertThat(RESOLUTIONS).hasSize(4);assertThat(RESOLUTIONS.getLast().csrfValue()).isEqualTo(CSRF);
        assertThat(BUSINESS).isEmpty();assertThat(off.getBeansOfType(DataSource.class)).isEmpty();
        assertThat(off.getBeansOfType(AuthSchemaRequirement.class)).isEmpty();
        assertThat(off.getBeansOfType(SavedPlaceCourseUseCase.class)).isEmpty();
        assertThat(off.getBean(SavedPlaceCourseRuntimeState.class).available()).isFalse();
    }
    @Test void flagOnMissingSchemaAndGraphKeepsTheAuthenticated503Shell() throws Exception {
        assertThat(unready.getBeansOfType(AuthSchemaRequirement.class)).hasSize(1);
        assertThat(unready.getBeansOfType(DataSource.class)).isEmpty();assertThat(unready.getBeansOfType(SavedPlaceCourseUseCase.class)).isEmpty();
        courseProblem(send(unready,COURSES,"GET",null,"Authorization","Bearer opaque"),503,"COURSE_TEMPORARILY_UNAVAILABLE");
        assertThat(BUSINESS).isEmpty();
    }
    @Test void allElevenMethodsUseTheAuthenticatedOwnerAndExactMutationStatuses() throws Exception {
        String courseBody="{\"name\":\"Private course\",\"cardIds\":[\""+COURSE+"\"]}";
        String scheduleBody="{\"courseId\":\""+COURSE+"\",\"expectedCourseRevision\":1,\"plannedForDate\":\"2026-10-03\"}";
        for(String path:List.of(COURSES,COURSES+"/"+COURSE,SCHEDULES+"?plannedForDate=2026-10-03",SCHEDULES+"/"+SCHEDULE,SCHEDULES+"/calendar?weekStart=2026-09-28")) {
            var response=send(on,path,"GET",null,"Authorization","Bearer opaque");assertThat(response.statusCode()).isEqualTo(200);privateHeaders(response);
        }
        for(String[] action:List.of(new String[]{COURSES,"POST",courseBody},new String[]{COURSES+"/"+COURSE,"PUT",courseBody},
                new String[]{COURSES+"/"+COURSE,"DELETE",null},new String[]{SCHEDULES,"POST",scheduleBody},
                new String[]{SCHEDULES+"/"+SCHEDULE,"PUT","{\"plannedForDate\":\"2026-10-03\",\"startTime\":null}"},new String[]{SCHEDULES+"/"+SCHEDULE,"DELETE",null})) {
            var headers=new java.util.ArrayList<>(List.of("Authorization","Bearer opaque","Idempotency-Key",KEY));
            if(!action[1].equals("POST"))headers.addAll(List.of("X-PinPop-Expected-Revision","1"));
            if(action[1].equals("DELETE")&&action[0].startsWith(COURSES))headers.addAll(List.of("X-PinPop-Expected-Linked-Schedule-Count","0"));
            if(action[2]!=null)headers.addAll(List.of("Content-Type","application/json"));
            var response=send(on,action[0],action[1],action[2],headers.toArray(String[]::new));
            assertThat(response.statusCode()).isEqualTo(action[1].equals("POST")?201:200);privateHeaders(response);
            assertThat(response.body()).contains("pinpop-saved-place-course-mutation.v1").doesNotContain("Private course","opaque");
        }
        assertThat(BUSINESS).hasSize(11);BUSINESS.forEach(command -> assertThat(command instanceof CourseCommands.Query q?q.ownerId():((CourseCommands.Mutation)command).ownerId()).isEqualTo(OWNER));
    }
    @Test void wireRejectionsNeverInvokeMutationAndBusinessFailuresStaySanitized() throws Exception {
        courseProblem(send(on,COURSES+"/"+COURSE,"DELETE",null,"Authorization","Bearer opaque","Idempotency-Key",KEY),428,"COURSE_PRECONDITION_REQUIRED");
        courseProblem(send(on,COURSES,"POST","{}","Authorization","Bearer opaque","Idempotency-Key",KEY,"Content-Type","text/plain"),415,"COURSE_UNSUPPORTED_MEDIA_TYPE");
        courseProblem(send(on,COURSES,"POST","x".repeat(4097),"Authorization","Bearer opaque","Idempotency-Key",KEY,"Content-Type","application/json"),413,"COURSE_REQUEST_TOO_LARGE");
        courseProblem(send(on,COURSES,"POST","bad-json","Authorization","Bearer opaque","Idempotency-Key",KEY,"Content-Type","application/json"),400,"COURSE_REQUEST_INVALID");
        assertThat(BUSINESS).isEmpty();
        REASON.set(CourseResult.Reason.SCHEDULE_DATE_INVALID);courseProblem(send(on,COURSES,"GET",null,"Authorization","Bearer opaque"),422,"SCHEDULE_DATE_INVALID");
        REASON.set(CourseResult.Reason.INTERNAL_ERROR);courseProblem(send(on,COURSES,"GET",null,"Authorization","Bearer opaque"),500,"COURSE_INTERNAL_ERROR");
        REASON.set(CourseResult.Reason.TEMPORARILY_UNAVAILABLE);courseProblem(send(on,COURSES,"GET",null,"Authorization","Bearer opaque"),503,"COURSE_TEMPORARILY_UNAVAILABLE");
    }
    @Test void ownerFenceUsesExistingAuth401AndClearsOnlyVerifiedWebCookies() throws Exception {
        REASON.set(CourseResult.Reason.OWNER_UNAVAILABLE);
        var bearer=send(on,COURSES,"GET",null,"Authorization","Bearer opaque");authProblem(bearer,401,"AUTH_ACCOUNT_DISABLED");
        assertThat(bearer.headers().allValues("Set-Cookie")).isEmpty();
        var web=send(on,COURSES,"GET",null,"Cookie","__Host-pinpop_access=opaque");authProblem(web,401,"AUTH_ACCOUNT_DISABLED");
        assertThat(web.headers().allValues("Set-Cookie")).hasSize(5).allSatisfy(cookie -> assertThat(cookie).contains("Max-Age=0"));
        assertThat(BUSINESS).hasSize(2);
    }
    @Test void observationsContainOnlyClosedOperationOutcomeAndReasonLabels() throws Exception {
        send(on,COURSES,"GET",null,"Authorization","Bearer private-token-never-log");
        var meters=on.getBean(SimpleMeterRegistry.class).getMeters().stream().filter(m -> m.getId().getName().equals("pinpop.saved_place_courses.duration")).toList();
        assertThat(meters).isNotEmpty();meters.forEach(meter -> {
            assertThat(meter.getId().getTags()).extracting(tag -> tag.getKey()).containsExactlyInAnyOrder("operation","outcome","reason");
            assertThat(meter.getId().toString()).doesNotContain("private-token",OWNER.toString(),COURSE.toString());
        });
    }
    private HttpResponse<String> send(ConfigurableApplicationContext context,String path,String method,String body,String... headers) throws Exception {
        int port=((WebServerApplicationContext)context).getWebServer().getPort();
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path));if(headers.length>0)request.headers(headers);
        return client.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    private static void authProblem(HttpResponse<String> response,int status,String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);assertThat(response.body()).contains(code).doesNotContain("opaque","Private course");
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");assertThat(response.headers().firstValue("Content-Type").orElseThrow()).contains("application/problem+json");
    }
    private static void courseProblem(HttpResponse<String> response,int status,String code) {assertThat(response.statusCode()).as(response.body()).isEqualTo(status);assertThat(response.body()).contains(code);privateHeaders(response);}
    private static void privateHeaders(HttpResponse<String> response) {
        assertThat(response.headers().firstValue("Cache-Control")).contains("private, no-store, max-age=0");
        assertThat(response.headers().firstValue("Pragma")).contains("no-cache");assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(response.headers().firstValue("ETag")).isEmpty();assertThat(response.headers().firstValue("Location")).isEmpty();
    }
    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude=DataSourceAutoConfiguration.class)
    @Import({SavedPlaceCourseBootstrapConfiguration.class,SavedPlaceCourseDatabaseBootstrapConfiguration.class,CoursePlaceProjectionBootstrapConfiguration.class})
    static class TestApplication {
        @Bean SimpleMeterRegistry simpleMeterRegistry(){return new SimpleMeterRegistry();}
        @Bean AuthRuntimeSettings authRuntimeSettings(){return new AuthRuntimeSettings(true,true,false,false,false,"http://localhost:3000","terms-v1","privacy-v1","");}
        @Bean AuthSecurityCookies authSecurityCookies(){return new AuthSecurityCookies();}
        @Bean AuthProblemWriter authProblemWriter(){return new AuthProblemWriter();}
        @Bean AuthCookieWriter authCookieWriter(){return new AuthCookieWriter();}
        @Bean AuthRequestSecurity authRequestSecurity(AuthRuntimeSettings settings,AuthSecurityCookies cookies){return new AuthRequestSecurity(settings,cookies);}
        @Bean ResolveSessionUseCase resolveSessionUseCase(){return command -> {
            RESOLUTIONS.add(command);
            switch(AUTH_MODE.get()) {
                case "REVOKED" -> throw new AuthSessionException(Code.AUTH_SESSION_REVOKED);
                case "UNAVAILABLE" -> throw new DataAccessResourceFailureException("synthetic unavailable");
                default -> { }
            }
            return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(OWNER,SESSION),
                    command.source()==ResolveSessionUseCase.CredentialSource.COOKIE?ResolveSessionUseCase.Channel.WEB:ResolveSessionUseCase.Channel.NATIVE,
                    AUTH_MODE.get().equals("CONFIRM")?ResolveSessionUseCase.State.PENDING_CONFIRMATION:ResolveSessionUseCase.State.ACTIVE,AUTH_MODE.get().equals("POLICY"));
        };}
        @Bean @Primary SavedPlaceCourseAvailability fixtureAvailability(Environment env) {
            return new SavedPlaceCourseAvailability(){public boolean enabled(){return env.getProperty("pinpop.saved-place-courses.enabled",Boolean.class,false);}
                public boolean available(){return enabled()&&env.getProperty("test.course-usecase.enabled",Boolean.class,true);}
                public boolean dayCreationEnabled(){return env.getProperty("pinpop.recommendation.day-itinerary-enabled",Boolean.class,false)&&env.getProperty("pinpop.recommendation.enabled",Boolean.class,false);}};
        }
        @Bean @ConditionalOnProperty(name={"pinpop.saved-place-courses.enabled","test.course-usecase.enabled"},havingValue="true")
        SavedPlaceCourseUseCase fixtureUseCase(){return new SavedPlaceCourseUseCase(){
            public UUID dataEpoch(UUID owner) { return SESSION; }
            public CourseResult mutateDay(CourseCommands.DayMutation command) {
                BUSINESS.add(command);
                return new CourseResult.Neutral(command.dataEpoch(),new CourseResult.Receipt(command.action(),COURSE,SCHEDULE,command.expectedRevision()==null?1L:command.expectedRevision()+1,null),command.placeContract());
            }
            public CourseResult mutate(CourseCommands.Mutation command){BUSINESS.add(command);if(REASON.get()!=null)return new CourseResult.Rejected(REASON.get());
                return new CourseResult.Receipt(command.action(),COURSE,command.action().name().endsWith("_SCHEDULE")?SCHEDULE:null,
                        command.action().name().startsWith("DELETE_")?null:1L,command.action()==CourseCommands.Action.DELETE_COURSE?0L:null);}
            public CourseResult query(CourseCommands.Query query){BUSINESS.add(query);if(REASON.get()!=null)return new CourseResult.Rejected(REASON.get());
                Instant now=Instant.parse("2026-10-03T00:00:00.000000Z");
                var place=new CourseResult.Place("Synthetic place",new CourseResult.Address("USER_CONFIRMED","Generic address",null,null),new CourseResult.Category(null,null,null,null),null);
                var course=new CourseResult.Course(COURSE,"Private course",1,List.of(new CourseResult.Stop(0,COURSE,"ACTIVE",place)),0,true,now,now);
                var schedule=new CourseResult.Schedule(SCHEDULE,1,LocalDate.parse("2026-10-03"),null,course,now,now);
                CourseResult result = switch(query.kind()) {
                    case COURSES -> new CourseResult.Courses(List.of(),query.limit(),null);case COURSE -> new CourseResult.CourseFound(course);
                    case SCHEDULES -> new CourseResult.Schedules(query.date(),List.of(schedule),query.limit(),null);case SCHEDULE -> new CourseResult.ScheduleFound(schedule);
                    case DAY_SCHEDULE -> new CourseResult.DayScheduleFound("REUSABLE",schedule,null);
                    case CALENDAR -> new CourseResult.Calendar(query.date(),IntStream.range(0,7).mapToObj(n -> new CourseResult.Day(query.date().plusDays(n),0)).toList());
                };
                return query.dataEpoch()==null?result:new CourseResult.Neutral(query.dataEpoch(),result,query.placeContract());
            }
        };}
    }
}
