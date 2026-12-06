package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.savedplacecard.application.service.courseprojection.CoursePlaceProjectionService;
import com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport;
import com.pinpop.savedplacecard.infrastructure.courseprojection.JdbcCoursePlaceProjectionRepository;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.domain.UserConfirmedPlace;
import com.pinpop.savedplacecourse.api.*;
import com.pinpop.savedplacecourse.application.port.in.SavedPlaceCourseUseCase;
import com.pinpop.savedplacecourse.application.service.SavedPlaceCourseService;
import com.pinpop.savedplacecourse.bootstrap.TransactionTemplateCourseTransactions;
import com.pinpop.savedplacecourse.infrastructure.JdbcCourseStore;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Actual minimum-privilege saves -> existing transactional course/schedule APIs; no mocked projection. */
class NaverNeutralCourseIntegrationTest {
    static final JsonMapper JSON=JsonMapper.builder().build();
    @BeforeAll static void start()throws Exception{NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(30);}
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    @Test void predecessorSchemaKeepsManualCoursesReadyWithoutDayCreationCapability() {
        var catalog=new com.pinpop.savedplacecourse.bootstrap.database.SavedPlaceCourseCatalogReadiness(NaverMapSaveIntegrationTest.database.jdbc);
        assertThat(catalog.isReady()).isTrue();assertThat(catalog.supportsDayItineraries()).isFalse();
    }
    static MockMvc mvc(NaverMapSaveIntegrationTest.Flow f){
        var db=NaverMapSaveIntegrationTest.database;var beans=new StaticListableBeanFactory();
        var projection=new CoursePlaceProjectionService(new JdbcCoursePlaceProjectionRepository(db.jdbc),new NeutralCourseProjectionSupport(f.access,new JdbcNeutralPlacePersistenceStore(db.jdbc)));
        beans.addBean("course",new SavedPlaceCourseService(new JdbcCourseStore(db.jdbc),new TransactionTemplateCourseTransactions(new JdbcTransactionManager(db.runtimeData),db.jdbc),projection,UUID::randomUUID,Clock.systemUTC()));
        return MockMvcBuilders.standaloneSetup(new SavedPlaceCourseController(beans.getBeanProvider(SavedPlaceCourseUseCase.class),new SavedPlaceCourseAvailability(){public boolean enabled(){return true;}public boolean available(){return true;}},(r,p)->{throw new AssertionError("unexpected owner fence");},(a,b,c)->{})).build();
    }
    static org.springframework.mock.web.MockHttpServletResponse request(MockMvc mvc,NaverMapSaveIntegrationTest.Flow f,MockHttpServletRequestBuilder request,boolean neutral)throws Exception{
        var auth=UsernamePasswordAuthenticationToken.authenticated(new SavedPlaceCoursePrincipal(f.owner,false),null,List.of());request.principal(auth);
        if(neutral)request.header("X-PinPop-Place-Contract","neutral-v2");return mvc.perform(request).andReturn().getResponse();
    }
    static JsonNode ok(MockMvc mvc,NaverMapSaveIntegrationTest.Flow f,MockHttpServletRequestBuilder request,int status)throws Exception{
        var response=request(mvc,f,request,true);assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);assertThat(response.getHeader("Cache-Control")).contains("no-store");return JSON.readTree(response.getContentAsByteArray());
    }
    static MockHttpServletRequestBuilder create(String name,List<UUID> cards,String key){return MockMvcRequestBuilders.post("/api/v1/saved-place-courses").header("Idempotency-Key",key).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("name",name,"cardIds",cards)));}
    private record Replay(java.util.function.Supplier<MockHttpServletRequestBuilder> request,int status,tools.jackson.databind.JsonNode body) { }
    @Test void currentCourseCarriesTheSamePublicUuidAsMapSaveAndRejectsTheV1Reader()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var search=f.search();var candidate=(com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate)search.results().getFirst();var saved=f.save(f.compose(search,candidate),candidate,UUID.randomUUID().toString());var http=mvc(f);
            String key=UUID.randomUUID().toString();var created=ok(http,f,create("공용 장소 코스",List.of(saved.cardId()),key),201);
            assertThat(ok(http,f,create("공용 장소 코스",List.of(saved.cardId()),key),201)).isEqualTo(created);
            var cross=request(http,f,create("공용 장소 코스",List.of(saved.cardId()),key).header("X-PinPop-Place-Contract","neutral-v1"),false);assertThat(cross.getStatus()).isEqualTo(409);assertThat(cross.getContentAsString()).contains("IDEMPOTENCY_CONFLICT");
            var oldNew=request(http,f,create("공용 장소 코스",List.of(saved.cardId()),UUID.randomUUID().toString()).header("X-PinPop-Place-Contract","neutral-v1"),false);assertThat(oldNew.getStatus()).isEqualTo(409);assertThat(oldNew.getContentAsString()).contains("PLACE_CONTRACT_REQUIRED");assertThat(NaverMapSaveIntegrationTest.database.count("user_place_course_requests")).isOne();String course=created.path("result").path("courseId").asString();
            var detail=ok(http,f,MockMvcRequestBuilders.get("/api/v1/saved-place-courses/"+course),200);var place=detail.path("stops").get(0).path("place");assertThat(place.path("placeId").asString()).isEqualTo(candidate.placeId().toString());assertThat(place.path("identityScheme").asString()).isEqualTo("NAVER_LOCAL_PUBLIC_V1");
            var prior=MockMvcRequestBuilders.get("/api/v1/saved-place-courses/"+course).header("X-PinPop-Place-Contract","neutral-v1");assertThat(request(http,f,prior,false).getStatus()).isEqualTo(409);assertThat(f.dispatches).hasValue(1);
        }
    }
    @Test void genuinelyCommittedPredecessorReceiptReplaysThroughTheV1HttpControllerOnly()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var db=NaverMapSaveIntegrationTest.database;var store=new JdbcNeutralPlacePersistenceStore(db.jdbc);
            UUID card=db.tx.execute(status->store.privateCard(f.owner,"https://www.instagram.com/p/OldCourse/",new UserConfirmedPlace(UUID.randomUUID(),"개인 장소","내 주소","127.000000000000000","37.000000000000000",null),Instant.now()).cardId());
            UUID key=UUID.randomUUID(),course=UUID.randomUUID(),receipt=UUID.randomUUID(),epoch=f.access.state(f.owner).dataEpoch();var mutation=new com.pinpop.savedplacecourse.domain.CourseRecords.Mutation(f.owner,com.pinpop.savedplacecourse.domain.CourseRecords.Action.CREATE_COURSE,key,null,null,null,"이전 코스",List.of(card),null,null,epoch,"neutral-v1");var old=new JdbcCourseStore(db.jdbc);var now=Instant.now();
            db.tx.executeWithoutResult(tx->{assertThat(old.lockNeutralOwner(f.owner)).isTrue();assertThat(old.reserve(receipt,mutation,com.pinpop.savedplacecourse.domain.CourseDigests.key(key),com.pinpop.savedplacecourse.domain.CourseDigests.request(mutation),now,null)).isTrue();old.createCourse(f.owner,course,"이전 코스",List.of(card),now);old.record(receipt,f.owner,new com.pinpop.savedplacecourse.domain.CourseRecords.Receipt(mutation.action(),course,null,1L,null),now);});
            var http=mvc(f);var retained=request(http,f,create("이전 코스",List.of(card),key.toString()).header("X-PinPop-Place-Contract","neutral-v1"),false);assertThat(retained.getStatus()).as(retained.getContentAsString()).isEqualTo(201);assertThat(retained.getContentAsString()).contains("saved-place-course.neutral.v1",course.toString());
            assertThat(request(http,f,create("이전 코스",List.of(card),key.toString()),true).getStatus()).isEqualTo(409);assertThat(request(http,f,create("이전 코스",List.of(card),UUID.randomUUID().toString()).header("X-PinPop-Place-Contract","neutral-v1"),false).getStatus()).isEqualTo(409);assertThat(db.count("user_place_courses")).isOne();assertThat(db.count("user_place_course_requests")).isOne();assertThat(f.dispatches).hasValue(0);
        }
    }
    @Test void noProjectionReceiptsPreserveEpochForPrivateAndRemovedCourseScheduleMutations()throws Exception {
        for(String shape:List.of("private","removed","removed-private"))try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var db=NaverMapSaveIntegrationTest.database;var mvc=mvc(f);var cards=new ArrayList<UUID>();
            if(!shape.equals("private"))cards.add(NaverNeutralVisitIntegrationTest.save(f));
            if(!shape.equals("removed"))cards.add(db.tx.execute(status->new JdbcNeutralPlacePersistenceStore(db.jdbc).privateCard(f.owner,"https://www.instagram.com/p/no-projection/",new UserConfirmedPlace(UUID.randomUUID(),"개인 장소","개인 주소","126.900000000000000","37.500000000000000",null),Instant.now())).cardId());
            var replays=new ArrayList<Replay>();String createKey=UUID.randomUUID().toString();
            java.util.function.Supplier<MockHttpServletRequestBuilder> create=()->create("보관 코스",cards,createKey);
            var created=ok(mvc,f,create.get(),201);String course=created.path("result").path("courseId").asString();
            String date=LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(1).toString(),scheduleKey=UUID.randomUUID().toString();
            java.util.function.Supplier<MockHttpServletRequestBuilder> schedule=()->MockMvcRequestBuilders.post("/api/v1/saved-place-schedules").header("Idempotency-Key",scheduleKey).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("courseId",course,"expectedCourseRevision",1,"plannedForDate",date)));
            var scheduled=ok(mvc,f,schedule.get(),201);String scheduleId=scheduled.path("result").path("scheduleId").asString();
            if(shape.equals("private")){replays.add(new Replay(create,201,created));replays.add(new Replay(schedule,201,scheduled));}
            else db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp(),updated_at=clock_timestamp(),revision=revision+1 where id=:id").param("id",cards.getFirst()).update();
            f.profiles.set(Map.of());f.producer.set(false);db.admin.sql("update pinpop.place_runtime_state set producer_enabled=false where singleton").update();
            int calls=f.dispatches.get();String updateKey=UUID.randomUUID().toString();
            java.util.function.Supplier<MockHttpServletRequestBuilder> update=()->MockMvcRequestBuilders.put("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",updateKey).header("X-PinPop-Expected-Revision",1).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("name","이름 변경","cardIds",cards)));
            replays.add(new Replay(update,200,ok(mvc,f,update.get(),200)));
            String updateScheduleKey=UUID.randomUUID().toString();
            java.util.function.Supplier<MockHttpServletRequestBuilder> updateSchedule=()->MockMvcRequestBuilders.put("/api/v1/saved-place-schedules/"+scheduleId).header("Idempotency-Key",updateScheduleKey).header("X-PinPop-Expected-Revision",1).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("plannedForDate",date,"startTime","13:00")));
            replays.add(new Replay(updateSchedule,200,ok(mvc,f,updateSchedule.get(),200)));
            String deleteScheduleKey=UUID.randomUUID().toString();
            java.util.function.Supplier<MockHttpServletRequestBuilder> deleteSchedule=()->MockMvcRequestBuilders.delete("/api/v1/saved-place-schedules/"+scheduleId).header("Idempotency-Key",deleteScheduleKey).header("X-PinPop-Expected-Revision",2);
            replays.add(new Replay(deleteSchedule,200,ok(mvc,f,deleteSchedule.get(),200)));
            assertThat(request(mvc,f,MockMvcRequestBuilders.put("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",updateKey).header("X-PinPop-Expected-Revision",1).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("name","변경된 요청","cardIds",cards))),true).getStatus()).isEqualTo(409);
            String deleteKey=UUID.randomUUID().toString();
            java.util.function.Supplier<MockHttpServletRequestBuilder> delete=()->MockMvcRequestBuilders.delete("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",deleteKey).header("X-PinPop-Expected-Revision",2).header("X-PinPop-Expected-Linked-Schedule-Count",0);
            replays.add(new Replay(delete,200,ok(mvc,f,delete.get(),200)));
            for(var replay:replays) {
                assertThat(ok(mvc,f,replay.request().get(),replay.status())).isEqualTo(replay.body());
                var noHeader=request(mvc,f,replay.request().get(),false);assertThat(noHeader.getStatus()).isEqualTo(409);assertThat(noHeader.getContentAsString()).contains("PLACE_CONTRACT_REQUIRED");
            }
            assertThat(db.admin.sql("select count(*) from pinpop.user_place_course_requests where contract_profile='NEUTRAL_NO_PROJECTION_V1' and data_epoch is not null and neutral_rights_id is null").query(Long.class).single()).isEqualTo(replays.size());
            long before=db.count("user_place_course_requests");
            db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch",UUID.randomUUID()).update();
            for(var replay:replays) {
                var expired=request(mvc,f,replay.request().get(),true);assertThat(expired.getStatus()).as("%s %s",shape,expired.getContentAsString()).isEqualTo(410);assertThat(expired.getContentAsString()).contains("PLACE_DATA_EPOCH_EXPIRED");
            }
            assertThat(db.count("user_place_course_requests")).isEqualTo(before);assertThat(f.dispatches).hasValue(calls);
        }
    }
    @Test void privateNoProjectionConcurrentReplayAndRollbackStayAtomic()throws Exception {
        try(var f=new NaverMapSaveIntegrationTest.Flow()) {
            var db=NaverMapSaveIntegrationTest.database;var mvc=mvc(f);
            UUID card=db.tx.execute(status->new JdbcNeutralPlacePersistenceStore(db.jdbc).privateCard(f.owner,"https://www.instagram.com/p/private-race/",new UserConfirmedPlace(UUID.randomUUID(),"개인 장소","개인 주소","126.900000000000000","37.500000000000000",null),Instant.now())).cardId();
            f.profiles.set(Map.of());f.producer.set(false);db.admin.sql("update pinpop.place_runtime_state set producer_enabled=false where singleton").update();
            String key=UUID.randomUUID().toString();
            try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var a=pool.submit(()->ok(mvc,f,create("개인 코스",List.of(card),key),201));
                var b=pool.submit(()->ok(mvc,f,create("개인 코스",List.of(card),key),201));
                assertThat(a.get(20,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(b.get(20,java.util.concurrent.TimeUnit.SECONDS));
            }
            assertThat(db.count("user_place_courses")).isOne();assertThat(db.count("user_place_course_requests")).isOne();
            var rejected=request(mvc,f,create("잘못된 코스",List.of(UUID.randomUUID()),UUID.randomUUID().toString()),true);
            assertThat(rejected.getStatus()).isEqualTo(404);assertThat(db.count("user_place_courses")).isOne();assertThat(db.count("user_place_course_requests")).isOne();assertThat(f.dispatches).hasValue(0);
        }
    }
    @Test void revokedHistoricalProjectionBlocksCourseReadAndNewMutation()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            UUID card=NaverNeutralVisitIntegrationTest.save(f);assertThat(NaverNeutralVisitIntegrationTest.save(f)).isEqualTo(card);var db=NaverMapSaveIntegrationTest.database;var mvc=mvc(f);
            String key=UUID.randomUUID().toString();var created=ok(mvc,f,create("코스",List.of(card),key),201);String course=created.path("result").path("courseId").asString();
            db.admin.sql("update pinpop.place_observation_rights set bindings=jsonb_set(bindings,'{0,rightsProfileDigest}',to_jsonb(cast(:digest as text))) where id=(select neutral_rights_id from pinpop.user_place_card_sources where card_id=:card) and id<>(select neutral_rights_id from pinpop.user_place_cards where id=:card)").param("digest","b".repeat(64)).param("card",card).update();
            for(var route:List.of("/api/v1/saved-place-courses/"+course,"/api/v1/saved-place-courses"))assertThat(request(mvc,f,MockMvcRequestBuilders.get(route),true).getStatus()).isEqualTo(503);
            assertThat(request(mvc,f,create("추가",List.of(card),UUID.randomUUID().toString()),true).getStatus()).isEqualTo(503);
            assertThat(db.count("user_place_courses")).isOne();assertThat(db.count("user_place_course_requests")).isOne();assertThat(f.dispatches).hasValue(2);
        }
    }
    @Test void committedReplayUsesRetainedRightsBeforeChangedCourseMembership()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var db=NaverMapSaveIntegrationTest.database;var cards=NaverNeutralLibraryIntegrationTest.saveThree(f);var mvc=mvc(f);
            String createKey=UUID.randomUUID().toString(),updateKey=UUID.randomUUID().toString();
            var created=ok(mvc,f,create("원래 코스",List.of(cards.get(0)),createKey),201);String course=created.path("result").path("courseId").asString();
            var firstUpdate=MockMvcRequestBuilders.put("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",updateKey).header("X-PinPop-Expected-Revision",1).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("name","기존 수정","cardIds",List.of(cards.get(0)))));
            var updated=ok(mvc,f,firstUpdate,200);
            ok(mvc,f,MockMvcRequestBuilders.put("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",UUID.randomUUID()).header("X-PinPop-Expected-Revision",2).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("name","새 구성","cardIds",List.of(cards.get(1))))),200);
            db.admin.sql("update pinpop.place_observation_rights set bindings=jsonb_set(bindings,'{0,rightsProfileDigest}',to_jsonb(cast(:digest as text))) where id=(select neutral_rights_id from pinpop.user_place_cards where id=:card)").param("digest","b".repeat(64)).param("card",cards.get(1)).update();
            assertThat(ok(mvc,f,MockMvcRequestBuilders.put("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",updateKey).header("X-PinPop-Expected-Revision",1).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("name","기존 수정","cardIds",List.of(cards.get(0))))),200)).isEqualTo(updated);
            assertThat(request(mvc,f,MockMvcRequestBuilders.put("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",updateKey).header("X-PinPop-Expected-Revision",1).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("name","다른 요청","cardIds",List.of(cards.get(0))))),true).getStatus()).isEqualTo(409);
            assertThat(request(mvc,f,MockMvcRequestBuilders.delete("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",UUID.randomUUID()).header("X-PinPop-Expected-Revision",3).header("X-PinPop-Expected-Linked-Schedule-Count",0),true).getStatus()).isEqualTo(503);
            db.admin.sql("update pinpop.place_observation_rights set bindings=jsonb_set(bindings,'{0,rightsProfileDigest}',to_jsonb(cast(:digest as text))) where id=(select neutral_rights_id from pinpop.user_place_course_requests where key_digest=decode(:key,'hex'))").param("digest","b".repeat(64)).param("key",java.util.HexFormat.of().formatHex(com.pinpop.savedplacecourse.domain.CourseDigests.key(UUID.fromString(createKey)))).update();
            assertThat(request(mvc,f,create("원래 코스",List.of(cards.get(0)),createKey),true).getStatus()).isEqualTo(503);
            assertThat(db.count("user_place_course_requests")).isEqualTo(3);
        }
    }
    @Test void actualMixedCourseScheduleCalendarAndSixMutationReceiptsKeepUuidOrderStoredCategoryAndCurrentRights()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var db=NaverMapSaveIntegrationTest.database;var cards=new ArrayList<>(NaverNeutralLibraryIntegrationTest.saveThree(f));
            var personal=db.tx.execute(status->new JdbcNeutralPlacePersistenceStore(db.jdbc).privateCard(f.owner,"https://www.instagram.com/p/course-private/",new UserConfirmedPlace(UUID.randomUUID(),"내 장소","내 주소","126.900000000000000","37.500000000000000",null),Instant.now()));cards.add(personal.cardId());
            var mvc=mvc(f);String key=UUID.randomUUID().toString();var create=ok(mvc,f,create("내 코스",cards,key),201);var course=create.path("result").path("courseId").asString();String epoch=create.path("dataEpoch").asString();
            assertThat(ok(mvc,f,create("내 코스",cards,key),201)).isEqualTo(create);
            var detail=ok(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-courses/"+course),200);assertThat(detail.path("stops").size()).isEqualTo(4);
            for(int i=0;i<3;i++){var p=detail.path("stops").get(i).path("place");assertThat(p.path("cardId").asString()).isEqualTo(cards.get(i).toString());assertThat(p.path("dataEpoch").asString()).isEqualTo(epoch);assertThat(p.path("category").path("groupCode").isNull()).isTrue();assertThat(p.path("location").path("longitude").asString()).isEqualTo("126.987388200000000");}
            assertThat(detail.path("stops").get(3).path("place").path("origin").asString()).isEqualTo("USER_CONFIRMED");
            String date=LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(1).toString();
            var scheduled=ok(mvc,f,MockMvcRequestBuilders.post("/api/v1/saved-place-schedules").header("Idempotency-Key",UUID.randomUUID()).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("courseId",course,"expectedCourseRevision",1,"plannedForDate",date))),201);String schedule=scheduled.path("result").path("scheduleId").asString();
            var scheduleDetail=ok(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-schedules/"+schedule),200);assertThat(scheduleDetail.path("course").path("dataEpoch").asString()).isEqualTo(epoch);
            var courses=ok(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-courses?limit=1"),200);
            var schedules=ok(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-schedules?plannedForDate="+date),200);
            var monday=LocalDate.parse(date).with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));var calendar=ok(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-schedules/calendar?weekStart="+monday),200);
            assertThat(request(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-schedules/calendar?weekStart="+monday),false).getStatus()).isEqualTo(409);
            f.profiles.set(Map.of());
            for(var route:List.of("/api/v1/saved-place-courses/"+course,"/api/v1/saved-place-courses","/api/v1/saved-place-schedules/"+schedule,"/api/v1/saved-place-schedules?plannedForDate="+date,"/api/v1/saved-place-schedules/calendar?weekStart="+monday)){var denied=request(mvc,f,MockMvcRequestBuilders.get(route),true);assertThat(denied.getStatus()).as(denied.getContentAsString()).isEqualTo(503);assertThat(denied.getContentAsString()).contains("PLACE_CAPABILITY_UNAVAILABLE").doesNotContain("카페");}
            assertThat(ok(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-schedules/calendar?weekStart="+monday.plusWeeks(1)),200).path("days").size()).isEqualTo(7);
            var deniedReplay=request(mvc,f,create("내 코스",cards,key),true);assertThat(deniedReplay.getStatus()).isEqualTo(503);assertThat(db.count("user_place_courses")).isEqualTo(1);f.profiles.set(f.configuredProfiles);
            var update=ok(mvc,f,MockMvcRequestBuilders.put("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",UUID.randomUUID()).header("X-PinPop-Expected-Revision",1).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("name","수정 코스","cardIds",cards))),200);
            var editSchedule=ok(mvc,f,MockMvcRequestBuilders.put("/api/v1/saved-place-schedules/"+schedule).header("Idempotency-Key",UUID.randomUUID()).header("X-PinPop-Expected-Revision",1).contentType("application/json").content(JSON.writeValueAsBytes(Map.of("plannedForDate",date,"startTime","13:00"))),200);
            var deleteSchedule=ok(mvc,f,MockMvcRequestBuilders.delete("/api/v1/saved-place-schedules/"+schedule).header("Idempotency-Key",UUID.randomUUID()).header("X-PinPop-Expected-Revision",2),200);
            var deleteCourse=ok(mvc,f,MockMvcRequestBuilders.delete("/api/v1/saved-place-courses/"+course).header("Idempotency-Key",UUID.randomUUID()).header("X-PinPop-Expected-Revision",2).header("X-PinPop-Expected-Linked-Schedule-Count",0),200);
            assertThat(db.admin.sql("select count(*) from pinpop.user_place_course_requests where contract_profile='NAVER_V1' and data_epoch=:epoch and neutral_rights_id is not null").param("epoch",UUID.fromString(epoch)).query(Long.class).single()).isEqualTo(6);
            assertThat(request(mvc,f,create("내 코스",cards,key),false).getStatus()).isEqualTo(409);
            f.profiles.set(Map.of());assertThat(request(mvc,f,create("내 코스",cards,key),true).getStatus()).isEqualTo(503);f.profiles.set(f.configuredProfiles);
            var wire=new LinkedHashMap<String,Object>();wire.put("detail",detail);wire.put("courses",courses);wire.put("schedule",scheduleDetail);wire.put("schedules",schedules);wire.put("calendar",calendar);wire.put("receipts",List.of(create,scheduled,update,editSchedule,deleteSchedule,deleteCourse));
            String export=System.getenv("PINPOP_NEUTRAL_COURSE_EXPORT");if(export!=null)java.nio.file.Files.write(java.nio.file.Path.of(export),JSON.writeValueAsBytes(wire));
            assertThat(db.count("provider_places")).isZero();assertThat(db.count("place_enrichment_jobs")).isZero();assertThat(f.dispatches).hasValue(3);
        }
    }
    @Test void negotiationAndEpochCursorsFailClosedAndRemovedMemberStaysUnavailable()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var db=NaverMapSaveIntegrationTest.database;var cards=NaverNeutralLibraryIntegrationTest.saveThree(f);var mvc=mvc(f);
            assertThat(request(mvc,f,create("blocked",cards,UUID.randomUUID().toString()),false).getStatus()).isEqualTo(409);assertThat(db.count("user_place_courses")).isZero();
            var first=ok(mvc,f,create("first",cards,UUID.randomUUID().toString()),201);String id=first.path("result").path("courseId").asString();ok(mvc,f,create("second",cards,UUID.randomUUID().toString()),201);
            var page=ok(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-courses?limit=1"),200);String cursor=page.path("page").path("nextCursor").asString();assertThat(cursor).isNotEmpty();
            assertThat(ok(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-courses?limit=1&cursor="+cursor),200).path("items").size()).isEqualTo(1);
            assertThat(request(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-courses?limit=1&cursor="+cursor),false).getStatus()).isEqualTo(400);
            assertThat(request(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-courses/"+id).header("X-PinPop-Place-Contract","neutral-v2","neutral-v2"),false).getStatus()).isEqualTo(409);
            assertThat(request(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-courses/"+id).header("X-PinPop-Place-Contract"," neutral-v1"),false).getStatus()).isEqualTo(400);
            db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp(),updated_at=clock_timestamp(),revision=revision+1 where id=:id").param("id",cards.getFirst()).update();var removed=ok(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-courses/"+id),200);assertThat(removed.path("canSchedule").asBoolean()).isFalse();assertThat(removed.path("stops").get(0).path("place").isNull()).isTrue();
            db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch",UUID.randomUUID()).update();
            assertThat(request(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-courses/"+id),true).getStatus()).isEqualTo(410);assertThat(request(mvc,f,MockMvcRequestBuilders.get("/api/v1/saved-place-courses?limit=1&cursor="+cursor),true).getStatus()).isEqualTo(400);assertThat(f.dispatches).hasValue(3);
        }
    }
}
