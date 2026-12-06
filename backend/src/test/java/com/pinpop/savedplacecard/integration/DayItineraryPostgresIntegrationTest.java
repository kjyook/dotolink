package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.savedplacecard.integration.NaverNeutralCourseIntegrationTest.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.pinpop.savedplacecard.application.service.courseprojection.CoursePlaceProjectionService;
import com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport;
import com.pinpop.savedplacecard.domain.UserConfirmedPlace;
import com.pinpop.savedplacecard.infrastructure.courseprojection.JdbcCoursePlaceProjectionRepository;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecourse.api.*;
import com.pinpop.savedplacecourse.application.port.in.SavedPlaceCourseUseCase;
import com.pinpop.savedplacecourse.application.service.SavedPlaceCourseService;
import com.pinpop.savedplacecourse.bootstrap.TransactionTemplateCourseTransactions;
import com.pinpop.savedplacecourse.bootstrap.database.SavedPlaceCourseCatalogReadiness;
import com.pinpop.savedplacecourse.infrastructure.JdbcCourseStore;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;

/** Real Flyway chain and runtime ACL, real projections/transactions, synthetic private cards only. */
class DayItineraryPostgresIntegrationTest {
    @BeforeAll static void start() throws Exception {
        NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(54,MapVisitPostgresFixture.vectorImage());
    }
    @AfterAll static void stop() { if(NaverMapSaveIntegrationTest.database!=null)NaverMapSaveIntegrationTest.database.close(); }

    @Test void timetableRoundTripsAndDedicatedCoursesStayOutOfReusableLists() throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var db=NaverMapSaveIntegrationTest.database;UUID card=card(f);var enabled=new AtomicBoolean(true);var mvc=dayMvc(f,enabled);
            assertThat(new SavedPlaceCourseCatalogReadiness(db.jdbc).isReady()).isTrue();
            String key=UUID.randomUUID().toString();var created=ok(mvc,f,day(post("/api/v1/day-itineraries"),card,key,60),201);
            assertThat(created.path("schemaVersion").asString()).isEqualTo("pinpop-day-itinerary-mutation.v1");
            assertThat(ok(mvc,f,day(post("/api/v1/day-itineraries"),card,key,60),201)).isEqualTo(created);
            String schedule=created.path("result").path("scheduleId").asString();
            var detail=ok(mvc,f,get("/api/v1/saved-place-schedules/"+schedule).queryParam("projection","day-itinerary-v1"),200);
            assertThat(detail.path("schemaVersion").asString()).isEqualTo("pinpop-day-itinerary-detail.v1");
            assertThat(detail.path("kind").asString()).isEqualTo("DAY_ITINERARY");
            assertThat(detail.path("timetable").path("stops").get(0).path("stayMinutes").asInt()).isEqualTo(60);
            var legacy=ok(mvc,f,get("/api/v1/saved-place-schedules/"+schedule),200);
            assertThat(legacy.has("timetable")).isFalse();assertThat(legacy.has("kind")).isFalse();
            assertThat(legacy.path("startTime").asString()).isEqualTo("10:00");
            assertThat(db.jdbc.sql("select count(*) from pinpop.user_place_courses where usage_kind='DAY_ITINERARY'").query(Long.class).single()).isOne();
            assertThat(ok(mvc,f,get("/api/v1/saved-place-courses"),200).path("items").size()).isZero();
            assertThat(request(mvc,f,day(post("/api/v1/day-itineraries"),card,key,61),true).getStatus()).isEqualTo(409);
            enabled.set(false);
            assertThat(request(mvc,f,day(post("/api/v1/day-itineraries"),card,UUID.randomUUID().toString(),60),true).getStatus()).isEqualTo(503);
            assertThat(ok(mvc,f,get("/api/v1/saved-place-schedules/"+schedule).queryParam("projection","day-itinerary-v1"),200)).isEqualTo(detail);
        }
    }

    @Test void editRevisionAndDeletePreservePlacesAndReplayWithoutRecreatingTheDay() throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var db=NaverMapSaveIntegrationTest.database;UUID card=card(f);var enabled=new AtomicBoolean(true);var mvc=dayMvc(f,enabled);
            String key=UUID.randomUUID().toString();var created=ok(mvc,f,day(post("/api/v1/day-itineraries"),card,key,60),201);
            String schedule=created.path("result").path("scheduleId").asString(),course=created.path("result").path("courseId").asString();
            var copied=ok(mvc,f,day(post("/api/v1/day-itineraries"),card,UUID.randomUUID().toString(),60),201);
            String copyId=copied.path("result").path("scheduleId").asString();
            assertThat(copyId).isNotEqualTo(schedule);
            assertThat(copied.path("result").path("courseId").asString()).isNotEqualTo(course);
            assertThat(request(mvc,f,put("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",UUID.randomUUID()).header("X-PinPop-Expected-Revision","1").contentType("application/json").content(JSON.writeValueAsBytes(Map.of("name","구 API 편집","cardIds",List.of(card)))),true).getStatus()).isEqualTo(409);
            // An existing removed card remains a placeholder in its day; a new day cannot copy it.
            db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now() where id=:card").param("card",card).update();
            assertThat(request(mvc,f,day(post("/api/v1/day-itineraries"),card,UUID.randomUUID().toString(),60),true).getStatus()).isEqualTo(409);
            var copyBefore=ok(mvc,f,get("/api/v1/saved-place-schedules/"+copyId).queryParam("projection","day-itinerary-v1"),200);
            enabled.set(false);
            var updated=ok(mvc,f,day(put("/api/v1/day-itineraries/"+schedule),card,UUID.randomUUID().toString(),75).header("X-PinPop-Expected-Revision","1"),200);
            assertThat(updated.path("result").path("revision").asInt()).isEqualTo(2);
            assertThat(request(mvc,f,day(put("/api/v1/day-itineraries/"+schedule),card,UUID.randomUUID().toString(),90).header("X-PinPop-Expected-Revision","1"),true).getStatus()).isEqualTo(409);
            ok(mvc,f,delete("/api/v1/saved-place-schedules/"+schedule).header("Idempotency-Key",UUID.randomUUID()).header("X-PinPop-Expected-Revision","2"),200);
            assertThat(db.count("user_place_courses")).isOne();assertThat(db.count("user_place_course_schedules")).isOne();assertThat(db.count("user_place_cards")).isOne();
            assertThat(ok(mvc,f,get("/api/v1/saved-place-schedules/"+copyId).queryParam("projection","day-itinerary-v1"),200)).isEqualTo(copyBefore);
            enabled.set(true);
            assertThat(ok(mvc,f,day(post("/api/v1/day-itineraries"),card,key,60),201)).isEqualTo(created);
            assertThat(db.count("user_place_courses")).isOne();
            db.admin.sql("delete from pinpop.auth_users where id=:owner").param("owner",f.owner).update();
            assertThat(db.count("user_place_course_requests")).isZero();assertThat(db.count("user_place_course_request_results")).isZero();
        }
    }

    @Test void receiptFailureRollsBackTheEntireDayAndConcurrentRetriesCommitOnce() throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var db=NaverMapSaveIntegrationTest.database;UUID card=card(f);var mvc=dayMvc(f,new AtomicBoolean(true));String key=UUID.randomUUID().toString();
            db.admin.sql("create function public.reject_day_receipt() returns trigger language plpgsql as $$ begin raise exception 'synthetic receipt failure'; end $$").update();
            db.admin.sql("create trigger reject_day_receipt before insert on pinpop.user_place_course_request_results for each row execute function public.reject_day_receipt()").update();
            try {
                assertThat(request(mvc,f,day(post("/api/v1/day-itineraries"),card,key,60),true).getStatus()).isEqualTo(500);
                for(String table:List.of("user_place_courses","user_place_course_stops","user_place_course_schedules","user_place_course_requests","user_place_course_request_results"))assertThat(db.count(table)).as(table).isZero();
            } finally {
                db.admin.sql("drop trigger reject_day_receipt on pinpop.user_place_course_request_results").update();
                db.admin.sql("drop function public.reject_day_receipt()").update();
            }
            try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var a=pool.submit(()->ok(mvc,f,day(post("/api/v1/day-itineraries"),card,key,60),201));
                var b=pool.submit(()->ok(mvc,f,day(post("/api/v1/day-itineraries"),card,key,60),201));
                assertThat(a.get(20,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(b.get(20,java.util.concurrent.TimeUnit.SECONDS));
            }
            for(String table:List.of("user_place_courses","user_place_course_schedules","user_place_course_requests","user_place_course_request_results"))assertThat(db.count(table)).as(table).isOne();
        }
    }

    @Test void otherOwnersCannotReadOrEditAndReusableSchedulesKeepTheirSharedCourse() throws Exception {
        try(var owner=new NaverMapSaveIntegrationTest.Flow();var other=new NaverMapSaveIntegrationTest.Flow(false,owner.configuredProfiles)) {
            UUID ownCard=card(owner),foreignCard=card(other);var mvc=dayMvc(owner,new AtomicBoolean(true));
            assertThat(request(mvc,owner,day(post("/api/v1/day-itineraries"),foreignCard,UUID.randomUUID().toString(),60),true).getStatus()).isEqualTo(404);
            var day=ok(mvc,owner,day(post("/api/v1/day-itineraries"),ownCard,UUID.randomUUID().toString(),60),201);
            String dayId=day.path("result").path("scheduleId").asString(),dayCourse=day.path("result").path("courseId").asString();
            assertThat(request(mvc,other,get("/api/v1/saved-place-schedules/"+dayId).queryParam("projection","day-itinerary-v1"),true).getStatus()).isEqualTo(404);
            assertThat(request(mvc,other,day(put("/api/v1/day-itineraries/"+dayId),foreignCard,UUID.randomUUID().toString(),60).header("X-PinPop-Expected-Revision","1"),true).getStatus()).isEqualTo(404);
            assertThat(request(mvc,owner,attach(dayCourse,1),true).getStatus()).isEqualTo(409);
            assertThat(request(mvc,owner,put("/api/v1/saved-place-schedules/"+dayId).header("Idempotency-Key",UUID.randomUUID()).header("X-PinPop-Expected-Revision","1").contentType("application/json").content(JSON.writeValueAsBytes(Map.of("plannedForDate",date(),"startTime","11:00"))),true).getStatus()).isEqualTo(409);
            var reusable=ok(mvc,owner,create("공유 코스",List.of(ownCard),UUID.randomUUID().toString()),201);
            String course=reusable.path("result").path("courseId").asString();
            var first=ok(mvc,owner,attach(course,1),201);var second=ok(mvc,owner,attach(course,1),201);
            ok(mvc,owner,put("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",UUID.randomUUID()).header("X-PinPop-Expected-Revision","1").contentType("application/json").content(JSON.writeValueAsBytes(Map.of("name","함께 변경","cardIds",List.of(ownCard)))),200);
            for(var schedule:List.of(first,second)) {
                String id=schedule.path("result").path("scheduleId").asString();
                var detail=ok(mvc,owner,get("/api/v1/saved-place-schedules/"+id).queryParam("projection","day-itinerary-v1"),200);
                assertThat(detail.path("kind").asString()).isEqualTo("REUSABLE");assertThat(detail.path("timetable").isNull()).isTrue();
                assertThat(detail.path("schedule").path("course").path("name").asString()).isEqualTo("함께 변경");
            }
            var rows=ok(mvc,owner,get("/api/v1/saved-place-courses"),200).path("items");
            assertThat(rows.isArray()).isTrue();assertThat(rows.size()).isEqualTo(1);
            var listed=request(mvc,owner,get("/api/v1/saved-place-schedules").queryParam("plannedForDate",date())
                    .header("X-PinPop-Source-Contract","tiktok-v1").header("X-PinPop-Course-List-Projection","list-preview-v1"),true);
            assertThat(listed.getStatus()).as(listed.getContentAsString()).isEqualTo(200);
            assertThat(listed.getHeaders("X-PinPop-Course-List-Projection")).containsExactly("list-preview-v1");
            var items=JSON.readTree(listed.getContentAsByteArray()).path("items");
            assertThat(items.size()).isEqualTo(3);
            for(var item:items) {
                boolean dayItem=item.path("scheduleId").asString().equals(dayId);
                assertThat(item.path("kind").asString()).isEqualTo(dayItem?"DAY_ITINERARY":"REUSABLE");
                if(dayItem) {
                    var stop=item.path("timetable").path("stops").get(0);
                    assertThat(stop.path("cardId").asString()).isEqualTo(ownCard.toString());
                    assertThat(stop.path("arrivalTime").asString()).isEqualTo("10:00");
                    assertThat(stop.path("stayMinutes").asInt()).isEqualTo(60);
                } else assertThat(item.path("timetable").isNull()).isTrue();
            }
            var legacyList=ok(mvc,owner,get("/api/v1/saved-place-schedules").queryParam("plannedForDate",date()),200).path("items");
            for(var item:legacyList){assertThat(item.has("kind")).isFalse();assertThat(item.has("timetable")).isFalse();}
        }
    }

    private static UUID card(NaverMapSaveIntegrationTest.Flow f) {
        var db=NaverMapSaveIntegrationTest.database;
        return db.tx.execute(status->new JdbcNeutralPlacePersistenceStore(db.jdbc).privateCard(f.owner,"https://www.instagram.com/p/day_private/",new UserConfirmedPlace(UUID.randomUUID(),"내 장소","내 주소","127.000000000000000","37.000000000000000",null),Instant.now())).cardId();
    }
    private static MockHttpServletRequestBuilder day(MockHttpServletRequestBuilder request,UUID card,String key,int stay) {
        return request.header("Idempotency-Key",key).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("name","하루 일정","plannedForDate",date(),"stops",List.of(Map.of("cardId",card,"arrivalTime","10:00","stayMinutes",stay,"travelMinutesToNext",0)))));
    }
    private static String date() { return LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(1).toString(); }
    private static MockHttpServletRequestBuilder attach(String course,long revision) {
        return post("/api/v1/saved-place-schedules").header("Idempotency-Key",UUID.randomUUID()).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("courseId",course,"expectedCourseRevision",revision,"plannedForDate",date(),"startTime","10:00")));
    }
    private static MockMvc dayMvc(NaverMapSaveIntegrationTest.Flow f,AtomicBoolean enabled) {
        var db=NaverMapSaveIntegrationTest.database;var beans=new StaticListableBeanFactory();
        var projection=new CoursePlaceProjectionService(new JdbcCoursePlaceProjectionRepository(db.jdbc),new NeutralCourseProjectionSupport(f.access,new JdbcNeutralPlacePersistenceStore(db.jdbc)));
        beans.addBean("course",new SavedPlaceCourseService(new JdbcCourseStore(db.jdbc),new TransactionTemplateCourseTransactions(new JdbcTransactionManager(db.runtimeData),db.jdbc),projection,UUID::randomUUID,Clock.systemUTC()));
        return MockMvcBuilders.standaloneSetup(new SavedPlaceCourseController(beans.getBeanProvider(SavedPlaceCourseUseCase.class),new SavedPlaceCourseAvailability(){public boolean enabled(){return true;}public boolean available(){return true;}public boolean dayCreationEnabled(){return enabled.get();}},(r,p)->{throw new AssertionError("unexpected owner fence");},(a,b,c)->{})).build();
    }
}
