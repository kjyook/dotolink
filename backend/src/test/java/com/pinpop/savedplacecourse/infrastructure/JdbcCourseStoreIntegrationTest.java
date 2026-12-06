package com.pinpop.savedplacecourse.infrastructure;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.savedplacecourse.infrastructure.CourseDatabaseFixture.*;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.sql.DataSource;
import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase;
import com.pinpop.savedplacecard.application.service.courseprojection.CoursePlaceProjectionService;
import com.pinpop.savedplacecard.infrastructure.courseprojection.JdbcCoursePlaceProjectionRepository;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.Action;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.QueryKind;
import com.pinpop.savedplacecourse.application.port.in.CourseResult;
import com.pinpop.savedplacecourse.application.port.in.CourseResult.Reason;
import com.pinpop.savedplacecourse.application.port.out.CourseTransactions;
import com.pinpop.savedplacecourse.application.service.SavedPlaceCourseService;
import com.pinpop.savedplacecourse.bootstrap.TransactionTemplateCourseTransactions;
import com.pinpop.savedplacecourse.bootstrap.database.SavedPlaceCourseCatalogReadiness;
import com.pinpop.savedplacecourse.bootstrap.database.SavedPlaceCourseSchemaRequirement;
import org.junit.jupiter.api.*;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class JdbcCourseStoreIntegrationTest {
    private static CourseDatabaseFixture db;
    private MutableClock clock;
    private SavedPlaceCourseService service;
    private static final LocalDate TODAY=LocalDate.parse("2026-10-03");
    @BeforeAll static void start() throws Exception { db=new CourseDatabaseFixture(); }
    @AfterAll static void stop() { if (db!=null) db.close(); }
    @BeforeEach void reset() { db.reset();clock=new MutableClock(NOW);service=db.service(clock); }

    @Test void sharedSuccessorReplaysOnlyTheSameContractAndChecksOldEpochBeforeFingerprint() throws Exception {
        try(var current=new com.pinpop.savedplacecard.integration.MapVisitPostgresFixture(30)) {
            UUID owner=UUID.randomUUID();current.reset(owner);var store=new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(current.jdbc);
            UUID card=current.tx.execute(status->store.privateCard(owner,"https://www.instagram.com/p/CourseShared/",new com.pinpop.savedplacecard.domain.UserConfirmedPlace(UUID.randomUUID(),"개인 장소","내 주소","127.000000000000000","37.000000000000000",null),Instant.now()).cardId());
            var access=new com.pinpop.placeresolution.application.service.NeutralPlaceAccessService(new com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralPlaceAuthorityStore(new org.springframework.jdbc.core.JdbcTemplate(current.runtimeData)),()->java.util.Map.of(),()->false,Clock.systemUTC());
            UUID epoch=access.state(owner).dataEpoch(),key=UUID.randomUUID();
            var projection=new CoursePlaceProjectionService(new JdbcCoursePlaceProjectionRepository(current.jdbc),new com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport(access,store));
            var service=new SavedPlaceCourseService(new JdbcCourseStore(current.jdbc),new TransactionTemplateCourseTransactions(new JdbcTransactionManager(current.runtimeData),current.jdbc),projection,UUID::randomUUID,Clock.systemUTC());
            var two=new CourseCommands.Mutation(owner,Action.CREATE_COURSE,key,null,null,null,"내 코스",List.of(card),null,null,epoch,"neutral-v2");
            var one=new CourseCommands.Mutation(owner,Action.CREATE_COURSE,key,null,null,null,"내 코스",List.of(card),null,null,epoch,"neutral-v1");
            var saved=service.mutate(two);assertThat(saved).isInstanceOf(CourseResult.Neutral.class);assertThat(((CourseResult.Neutral)saved).result()).isInstanceOf(CourseResult.Receipt.class);
            assertThat(service.mutate(two)).isEqualTo(saved);rejected(service.mutate(one),Reason.IDEMPOTENCY_CONFLICT);
            var newOne=new CourseCommands.Mutation(owner,Action.CREATE_COURSE,UUID.randomUUID(),null,null,null,"내 코스",List.of(card),null,null,epoch,"neutral-v1");rejected(service.mutate(newOne),Reason.PLACE_CONTRACT_REQUIRED);
            assertThat(current.count("user_place_courses")).isOne();assertThat(current.count("user_place_course_requests")).isOne();
            // A genuine predecessor request uses the original fingerprint, never a v2 reinterpretation.
            byte[] oldDigest=com.pinpop.savedplacecourse.domain.CourseDigests.request(new com.pinpop.savedplacecourse.domain.CourseRecords.Mutation(owner,com.pinpop.savedplacecourse.domain.CourseRecords.Action.CREATE_COURSE,key,null,null,null,"내 코스",List.of(card),null,null,epoch,"neutral-v1"));
            current.admin.sql("update pinpop.user_place_course_requests set request_digest=:digest where user_id=:owner").param("digest",oldDigest).param("owner",owner).update();
            assertThat(service.mutate(one)).isInstanceOf(CourseResult.Neutral.class);rejected(service.mutate(two),Reason.IDEMPOTENCY_CONFLICT);
            current.admin.sql("update pinpop.place_runtime_state set epoch=:epoch where singleton").param("epoch",UUID.randomUUID()).update();
            rejected(service.mutate(one),Reason.PLACE_DATA_EPOCH_EXPIRED);assertThat(current.count("user_place_courses")).isOne();assertThat(current.count("place_reward_groups")).isZero();
        }
    }
    @Test void duplicateDateOnlySchedulesStayIndependentAndLastDeleteKeepsTheCourse() {
        var course=create("My course",List.of(CARD,CARD_TWO));
        var one=schedule(course.courseId(),1,null);var two=schedule(course.courseId(),1,null);
        assertThat(one.scheduleId()).isNotEqualTo(two.scheduleId());
        var list=list(TODAY,20,null);assertThat(list.items()).extracting(CourseResult.Schedule::scheduleId).containsExactlyInAnyOrder(one.scheduleId(),two.scheduleId());
        assertThat(list.items()).allSatisfy(row -> {assertThat(row.startTime()).isNull();assertThat(row.revision()).isEqualTo(1);});
        assertThat(course(course.courseId()).linkedScheduleCount()).isEqualTo(2);
        var calendar=(CourseResult.Calendar)query(QueryKind.CALENDAR,null,LocalDate.parse("2026-09-28"),20,null);
        assertThat(calendar.days()).hasSize(7);assertThat(calendar.days().stream().mapToLong(CourseResult.Day::scheduleCount).sum()).isEqualTo(2);
        var delete=command(Action.DELETE_SCHEDULE,one.scheduleId(),1L,null,null,List.of(),null,null);
        var deleted=receipt(service.mutate(delete));assertThat(service.mutate(delete)).isEqualTo(deleted);
        assertThat(list(TODAY,20,null).items()).extracting(CourseResult.Schedule::scheduleId).containsExactly(two.scheduleId());
        receipt(service.mutate(command(Action.DELETE_SCHEDULE,two.scheduleId(),1L,null,null,List.of(),null,null)));
        assertThat(db.count("user_place_course_schedules")).isZero();assertThat(course(course.courseId()).linkedScheduleCount()).isZero();
        assertThat(course(course.courseId()).revision()).isEqualTo(1);
    }
    @Test void pastAndFutureChildrenReadTheCurrentCourseWithoutChangingTheirOwnRevision() {
        clock.set(Instant.parse("2026-09-01T00:00:00Z"));
        var course=create("Before",List.of(CARD,CARD_TWO));
        var past=receipt(service.mutate(command(Action.CREATE_SCHEDULE,course.courseId(),1L,null,null,List.of(),LocalDate.parse("2026-10-01"),LocalTime.of(8,0))));
        var future=receipt(service.mutate(command(Action.CREATE_SCHEDULE,course.courseId(),1L,null,null,List.of(),LocalDate.parse("2026-10-09"),null)));
        clock.set(NOW);
        receipt(service.mutate(command(Action.UPDATE_COURSE,course.courseId(),1L,null,"After",List.of(CARD_TWO,CARD),null,null)));
        for (UUID id:List.of(past.scheduleId(),future.scheduleId())) {
            var current=scheduleDetail(id);assertThat(current.course().name()).isEqualTo("After");assertThat(current.course().revision()).isEqualTo(2);
            assertThat(current.course().stops()).extracting(CourseResult.Stop::cardId).containsExactly(CARD_TWO,CARD);assertThat(current.revision()).isEqualTo(1);
        }
        assertThat(scheduleDetail(past.scheduleId()).plannedForDate()).isEqualTo(LocalDate.parse("2026-10-01"));
        assertThat(scheduleDetail(past.scheduleId()).startTime()).isEqualTo(LocalTime.of(8,0));
        assertThat(list(LocalDate.parse("2026-10-01"),20,null).items()).hasSize(1);
    }
    @Test void removedMembersCanRemainAndReorderWhileNewMembershipAndNewSchedulesAreRejected() {
        var course=create("Before",List.of(CARD,CARD_TWO));var existing=schedule(course.courseId(),1,LocalTime.of(10,0));
        db.remove(CARD,true);
        var removed=course(course.courseId());assertThat(removed.canSchedule()).isFalse();assertThat(removed.stops().getFirst().place()).isNull();
        receipt(service.mutate(command(Action.UPDATE_COURSE,course.courseId(),1L,null,"Renamed",List.of(CARD_TWO,CARD),null,null)));
        var edit=command(Action.UPDATE_SCHEDULE,existing.scheduleId(),1L,null,null,List.of(),TODAY,null);
        receipt(service.mutate(edit));assertThat(scheduleDetail(existing.scheduleId()).startTime()).isNull();
        assertThat(scheduleDetail(existing.scheduleId()).course().stops().getLast().availability()).isEqualTo("REMOVED");
        rejected(service.mutate(command(Action.CREATE_SCHEDULE,course.courseId(),2L,null,null,List.of(),TODAY,null)),Reason.REMOVED_PLACE_CONFLICT);
        var other=create("Other",List.of(CARD_TWO));
        rejected(service.mutate(command(Action.UPDATE_COURSE,other.courseId(),1L,null,"Other",List.of(CARD_TWO,CARD),null,null)),Reason.REMOVED_PLACE_CONFLICT);
        receipt(service.mutate(command(Action.UPDATE_COURSE,course.courseId(),2L,null,"Repaired",List.of(CARD_TWO),null,null)));
        schedule(course.courseId(),3,null);
        rejected(service.mutate(command(Action.UPDATE_COURSE,course.courseId(),3L,null,"Bad re-add",List.of(CARD_TWO,CARD),null,null)),Reason.REMOVED_PLACE_CONFLICT);
        db.remove(CARD,false);
        receipt(service.mutate(command(Action.UPDATE_COURSE,course.courseId(),3L,null,"Restored",List.of(CARD_TWO,CARD),null,null)));
        schedule(course.courseId(),4,null);assertThat(course(course.courseId()).canSchedule()).isTrue();
    }
    @Test void failuresRollbackReservationAndOwnerScopedResourcesDoNotRevealOtherAccounts() {
        var course=create("Course",List.of(CARD));schedule(course.courseId(),1,null);
        long requests=db.count("user_place_course_requests");
        rejected(service.mutate(command(Action.UPDATE_COURSE,course.courseId(),2L,null,"Changed",List.of(CARD),null,null)),Reason.REVISION_CONFLICT);
        rejected(service.mutate(command(Action.DELETE_COURSE,course.courseId(),1L,0L,null,List.of(),null,null)),Reason.LINKED_COUNT_CONFLICT);
        rejected(service.mutate(command(Action.CREATE_COURSE,null,null,null,"Other card",List.of(OTHER_CARD),null,null)),Reason.NOT_FOUND);
        rejected(service.query(new CourseCommands.Query(OTHER,QueryKind.COURSE,course.courseId(),null,20,null)),Reason.NOT_FOUND);
        rejected(service.query(new CourseCommands.Query(OWNER,QueryKind.COURSE,UUID.randomUUID(),null,20,null)),Reason.NOT_FOUND);
        assertThat(db.count("user_place_course_requests")).isEqualTo(requests);assertThat(db.count("user_place_course_request_results")).isEqualTo(requests);
    }
    @Test void allSixSuccessReceiptsReplayAfterEditingRemovalPastDatesAndResourceDeletion() {
        var create=command(Action.CREATE_COURSE,null,null,null,"Course",List.of(CARD),null,null);var c=receipt(service.mutate(create));
        var createSchedule=command(Action.CREATE_SCHEDULE,c.courseId(),1L,null,null,List.of(),TODAY,null);var s=receipt(service.mutate(createSchedule));
        var update=command(Action.UPDATE_COURSE,c.courseId(),1L,null,"Edited",List.of(CARD),null,null);var u=receipt(service.mutate(update));
        var editSchedule=command(Action.UPDATE_SCHEDULE,s.scheduleId(),1L,null,null,List.of(),TODAY,LocalTime.MIDNIGHT);var e=receipt(service.mutate(editSchedule));
        var deleteSchedule=command(Action.DELETE_SCHEDULE,s.scheduleId(),2L,null,null,List.of(),null,null);var d=receipt(service.mutate(deleteSchedule));
        var delete=command(Action.DELETE_COURSE,c.courseId(),2L,0L,null,List.of(),null,null);var dc=receipt(service.mutate(delete));
        db.remove(CARD,true);clock.set(Instant.parse("2027-01-01T00:00:00Z"));
        var commands=List.of(create,createSchedule,update,editSchedule,deleteSchedule,delete);var results=List.of(c,s,u,e,d,dc);
        for (int n=0;n<commands.size();n++) assertThat(service.mutate(commands.get(n))).isEqualTo(results.get(n));
        assertThat(db.count("user_place_courses")).isZero();assertThat(db.count("user_place_course_schedules")).isZero();
        assertThat(db.count("user_place_course_requests")).isEqualTo(6);assertThat(db.count("user_place_course_request_results")).isEqualTo(6);
    }
    @Test void sameKeyWithDifferentBodyOrResourceFailsBeforeCurrentResourceChecks() {
        var first=command(Action.CREATE_COURSE,null,null,null,"Course",List.of(CARD),null,null);var saved=receipt(service.mutate(first));
        var other=new CourseCommands.Mutation(OWNER,Action.CREATE_COURSE,first.key(),null,null,null,"Other",List.of(CARD),null,null);
        rejected(service.mutate(other),Reason.IDEMPOTENCY_CONFLICT);
        var differentAction=new CourseCommands.Mutation(OWNER,Action.DELETE_SCHEDULE,first.key(),UUID.randomUUID(),1L,null,null,List.of(),null,null);
        rejected(service.mutate(differentAction),Reason.IDEMPOTENCY_CONFLICT);
        assertThat(service.mutate(first)).isEqualTo(saved);assertThat(db.count("user_place_courses")).isEqualTo(1);assertThat(db.count("user_place_course_requests")).isEqualTo(1);
    }
    @Test void targetDateUsesSeoulTodayButTodayEarlierTimeIsAllowedAndNoopStillIncrements() {
        var c=create("Course",List.of(CARD));clock.set(Instant.parse("2026-10-02T15:00:00.000001Z"));
        rejected(service.mutate(command(Action.CREATE_SCHEDULE,c.courseId(),1L,null,null,List.of(),LocalDate.parse("2026-10-02"),null)),Reason.SCHEDULE_DATE_INVALID);
        var s=schedule(c.courseId(),1,LocalTime.MIDNIGHT);
        var current=scheduleDetail(s.scheduleId());assertThat(current.startTime()).isEqualTo(LocalTime.MIDNIGHT);
        receipt(service.mutate(command(Action.UPDATE_SCHEDULE,s.scheduleId(),1L,null,null,List.of(),TODAY,LocalTime.MIDNIGHT)));
        assertThat(scheduleDetail(s.scheduleId()).revision()).isEqualTo(2);
        clock.set(Instant.parse("2026-10-01T00:00:00Z"));
        var before=course(c.courseId()).updatedAt();receipt(service.mutate(command(Action.UPDATE_COURSE,c.courseId(),1L,null,"Course",List.of(CARD),null,null)));
        assertThat(course(c.courseId()).updatedAt()).isEqualTo(before);assertThat(course(c.courseId()).updatedAt().getNano()%1000).isZero();
    }
    @Test void concurrentSameKeyReplaysOnceWhileDifferentKeysCreateDuplicateRows() throws Exception {
        var c=create("Course",List.of(CARD));var input=command(Action.CREATE_SCHEDULE,c.courseId(),1L,null,null,List.of(),TODAY,null);
        var same=parallel(() -> service.mutate(input),() -> service.mutate(input));
        assertThat(same.get(0)).isInstanceOf(CourseResult.Receipt.class).isEqualTo(same.get(1));assertThat(db.count("user_place_course_schedules")).isEqualTo(1);
        var separate=parallel(() -> service.mutate(command(Action.CREATE_SCHEDULE,c.courseId(),1L,null,null,List.of(),TODAY,null)),
                () -> service.mutate(command(Action.CREATE_SCHEDULE,c.courseId(),1L,null,null,List.of(),TODAY,null)));
        assertThat(receipt(separate.get(0)).scheduleId()).isNotEqualTo(receipt(separate.get(1)).scheduleId());
        assertThat(db.count("user_place_course_schedules")).isEqualTo(3);assertThat(course(c.courseId()).linkedScheduleCount()).isEqualTo(3);
    }
    @Test void sameKeyAcrossTwoCourseLocksCannotInvertReservationOrder() throws Exception {
        var a=create("A",List.of(CARD));var b=create("B",List.of(CARD_TWO));UUID key=UUID.randomUUID();
        var one=new CourseCommands.Mutation(OWNER,Action.UPDATE_COURSE,key,a.courseId(),1L,null,"A edited",List.of(CARD),null,null);
        var two=new CourseCommands.Mutation(OWNER,Action.UPDATE_COURSE,key,b.courseId(),1L,null,"B edited",List.of(CARD_TWO),null,null);
        var results=parallel(() -> service.mutate(one),() -> service.mutate(two));
        assertThat(results.stream().filter(CourseResult.Receipt.class::isInstance).count()).isEqualTo(1);
        assertThat(results.stream().filter(result -> result instanceof CourseResult.Rejected failure && failure.reason()==Reason.IDEMPOTENCY_CONFLICT).count()).isEqualTo(1);
        assertThat(course(a.courseId()).revision()+course(b.courseId()).revision()).isEqualTo(3);assertThat(db.count("user_place_course_requests")).isEqualTo(3);
    }
    @Test void courseEditScheduleCreateAndCascadeCountSerializeOnTheSameParent() throws Exception {
        var c=create("Course",List.of(CARD));
        var results=parallel(() -> service.mutate(command(Action.UPDATE_COURSE,c.courseId(),1L,null,"Edited",List.of(CARD),null,null)),
                () -> service.mutate(command(Action.CREATE_SCHEDULE,c.courseId(),1L,null,null,List.of(),TODAY,null)));
        assertThat(results.getFirst()).isInstanceOf(CourseResult.Receipt.class);
        if (results.getLast() instanceof CourseResult.Receipt saved) assertThat(scheduleDetail(saved.scheduleId()).course().name()).isEqualTo("Edited");
        else rejected(results.getLast(),Reason.REVISION_CONFLICT);
        db.reset();var fresh=create("Fresh",List.of(CARD));
        var cascade=parallel(() -> service.mutate(command(Action.DELETE_COURSE,fresh.courseId(),1L,0L,null,List.of(),null,null)),
                () -> service.mutate(command(Action.CREATE_SCHEDULE,fresh.courseId(),1L,null,null,List.of(),TODAY,null)));
        if (cascade.getFirst() instanceof CourseResult.Receipt) {
            rejected(cascade.getLast(),Reason.NOT_FOUND);assertThat(db.count("user_place_course_schedules")).isZero();
        } else { rejected(cascade.getFirst(),Reason.LINKED_COUNT_CONFLICT);receipt(cascade.getLast());assertThat(db.count("user_place_courses")).isEqualTo(1); }
    }
    @Test void mixedTimePagesCanContinueAfterTheAnchorRowWasDeleted() {
        var c=create("Course",List.of(CARD));
        for (LocalTime time:new LocalTime[]{LocalTime.of(8,0),LocalTime.of(8,0),LocalTime.of(23,59),null,null}) schedule(c.courseId(),1,time);
        var first=list(TODAY,2,null);assertThat(first.items()).hasSize(2);assertThat(first.items()).allSatisfy(row -> assertThat(row.startTime()).isEqualTo(LocalTime.of(8,0)));
        var anchor=first.nextAnchor();receipt(service.mutate(command(Action.DELETE_SCHEDULE,anchor.id(),1L,null,null,List.of(),null,null)));
        var second=list(TODAY,2,anchor);assertThat(second.items()).hasSize(2);assertThat(second.items().getFirst().startTime()).isEqualTo(LocalTime.of(23,59));
        assertThat(second.items().getLast().startTime()).isNull();assertThat(second.nextAnchor().startTime()).isNull();
        var third=list(TODAY,2,second.nextAnchor());assertThat(third.items()).hasSize(1);assertThat(third.nextAnchor()).isNull();
        var ids=new ArrayList<UUID>();for(var page:List.of(first,second,third))page.items().forEach(row -> ids.add(row.scheduleId()));
        assertThat(ids).doesNotHaveDuplicates().hasSize(5);
    }
    @Test void coursePaginationAndChildChangesPreserveCourseRevisionAndAudit() {
        var first=create("One",List.of(CARD));create("Two",List.of(CARD_TWO));create("Three",List.of(CARD));
        var before=course(first.courseId());schedule(first.courseId(),1,null);var after=course(first.courseId());
        assertThat(after.revision()).isEqualTo(before.revision());assertThat(after.updatedAt()).isEqualTo(before.updatedAt());assertThat(after.linkedScheduleCount()).isEqualTo(1);
        var page=(CourseResult.Courses)query(QueryKind.COURSES,null,null,2,null);var anchor=page.nextAnchor();
        long count=course(anchor.id()).linkedScheduleCount();receipt(service.mutate(command(Action.DELETE_COURSE,anchor.id(),1L,count,null,List.of(),null,null)));
        var next=(CourseResult.Courses)query(QueryKind.COURSES,null,null,2,anchor);assertThat(next.items()).hasSize(1);assertThat(next.nextAnchor()).isNull();
    }
    @Test void accountDeletionBeforeOrAfterTheOwnerFenceNeverLeavesPrivateRows() throws Exception {
        var c=create("Course",List.of(CARD));schedule(c.courseId(),1,null);
        db.admin.sql("delete from pinpop.auth_users where id=:id").param("id",OWNER).update();
        rejected(service.mutate(command(Action.CREATE_COURSE,null,null,null,"New",List.of(CARD),null,null)),Reason.OWNER_UNAVAILABLE);
        for(String table:List.of("user_place_courses","user_place_course_stops","user_place_course_schedules","user_place_course_requests","user_place_course_request_results")) assertThat(db.count(table)).isZero();
        db.reset();CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1),deleting=new CountDownLatch(1);
        var delegate=new CoursePlaceProjectionService(new JdbcCoursePlaceProjectionRepository(db.runtime));
        CoursePlaceProjectionUseCase projected=request -> { var result=delegate.project(request);held.countDown();await(release);return result; };
        var fenced=new SavedPlaceCourseService(new JdbcCourseStore(db.runtime),new TransactionTemplateCourseTransactions(db.runtimeManager,db.runtime),projected,UUID::randomUUID,clock);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var write=pool.submit(() -> fenced.mutate(command(Action.CREATE_COURSE,null,null,null,"In flight",List.of(CARD),null,null)));
            assertThat(held.await(2,TimeUnit.SECONDS)).isTrue();
            var deletion=pool.submit(() -> { deleting.countDown();db.admin.sql("delete from pinpop.auth_users where id=:id").param("id",OWNER).update(); });
            assertThat(deleting.await(2,TimeUnit.SECONDS)).isTrue();release.countDown();receipt(write.get(4,TimeUnit.SECONDS));deletion.get(4,TimeUnit.SECONDS);
        } finally { release.countDown(); }
        assertThat(db.count("user_place_courses")).isZero();assertThat(db.count("user_place_course_request_results")).isZero();
    }
    @Test void cardRemovalAfterTheLockedProjectionKeepsExistingScheduleAndBlocksNewCreation() throws Exception {
        var c=create("Course",List.of(CARD));CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1),removing=new CountDownLatch(1);
        var delegate=new CoursePlaceProjectionService(new JdbcCoursePlaceProjectionRepository(db.runtime));
        CoursePlaceProjectionUseCase projected=request -> { var result=delegate.project(request);held.countDown();await(release);return result; };
        var locked=new SavedPlaceCourseService(new JdbcCourseStore(db.runtime),new TransactionTemplateCourseTransactions(db.runtimeManager,db.runtime),projected,UUID::randomUUID,clock);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var write=pool.submit(() -> locked.mutate(command(Action.CREATE_SCHEDULE,c.courseId(),1L,null,null,List.of(),TODAY,null)));
            assertThat(held.await(2,TimeUnit.SECONDS)).isTrue();var removal=pool.submit(() -> {removing.countDown();db.remove(CARD,true);});
            assertThat(removing.await(2,TimeUnit.SECONDS)).isTrue();release.countDown();var saved=receipt(write.get(4,TimeUnit.SECONDS));removal.get(4,TimeUnit.SECONDS);
            assertThat(scheduleDetail(saved.scheduleId()).course().stops().getFirst().place()).isNull();
        } finally {release.countDown();}
        rejected(service.mutate(command(Action.CREATE_SCHEDULE,c.courseId(),1L,null,null,List.of(),TODAY,null)),Reason.REMOVED_PLACE_CONFLICT);
    }
    @Test void realLockAndStatementTimeoutsRollbackAndNeverRetryAutomatically() throws Exception {
        CountDownLatch locked=new CountDownLatch(1),release=new CountDownLatch(1);
        try (var pool=Executors.newSingleThreadExecutor()) {
            var blocker=pool.submit(() -> new TransactionTemplate(new JdbcTransactionManager(db.adminDataSource)).executeWithoutResult(status -> {
                db.admin.sql("select id from pinpop.auth_users where id=:id for update").param("id",OWNER).query(UUID.class).single();locked.countDown();await(release);
            }));
            assertThat(locked.await(2,TimeUnit.SECONDS)).isTrue();
            try { rejected(service.mutate(command(Action.CREATE_COURSE,null,null,null,"Blocked",List.of(CARD),null,null)),Reason.TEMPORARILY_UNAVAILABLE); }
            finally {release.countDown();}blocker.get(4,TimeUnit.SECONDS);
        } finally {release.countDown();}
        assertThat(db.count("user_place_course_requests")).isZero();
        var transactions=new TransactionTemplateCourseTransactions(db.runtimeManager,db.runtime);var calls=new java.util.concurrent.atomic.AtomicInteger();
        assertThatThrownBy(() -> transactions.read(() -> {calls.incrementAndGet();return db.runtime.sql("select pg_sleep(2.1)").query((row,n)->1).single();}))
                .isInstanceOfSatisfying(CourseTransactions.Failure.class,failure -> assertThat(failure.kind()).isEqualTo(CourseTransactions.Failure.Kind.TEMPORARILY_UNAVAILABLE));
        assertThat(calls).hasValue(1);assertThat(db.count("user_place_course_request_results")).isZero();
    }
    @Test void exactCatalogAndAggregateHealthRejectGrantAndCheckDrift() throws Exception {
        var catalog=new SavedPlaceCourseCatalogReadiness(db.runtime);var health=aggregateHealth();
        assertThat(catalog.isReady()).isTrue();assertThat(health.health().getStatus()).as("aggregate readiness %s",health.health().getDetails()).isEqualTo(Status.UP);
        db.admin.sql("alter table pinpop.user_place_course_schedules alter column start_time set not null").update();
        try {assertThat(catalog.isReady()).isFalse();}finally {db.admin.sql("alter table pinpop.user_place_course_schedules alter column start_time drop not null").update();}
        db.admin.sql("revoke update(start_time) on pinpop.user_place_course_schedules from pinpop_auth_runtime").update();
        try {assertThat(catalog.isReady()).isFalse();assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);}
        finally {db.admin.sql("grant update(start_time) on pinpop.user_place_course_schedules to pinpop_auth_runtime").update();}
        String definition=db.admin.sql("select pg_get_constraintdef(oid,true) from pg_constraint where conname='user_place_course_schedules_time_check'").query(String.class).single();
        db.admin.sql("alter table pinpop.user_place_course_schedules drop constraint user_place_course_schedules_time_check").update();
        db.admin.sql("alter table pinpop.user_place_course_schedules add constraint user_place_course_schedules_time_check check (start_time is null or start_time<'24:00')").update();
        try {assertThat(catalog.isReady()).isFalse();assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);}
        finally {db.admin.sql("alter table pinpop.user_place_course_schedules drop constraint user_place_course_schedules_time_check").update();db.admin.sql("alter table pinpop.user_place_course_schedules add constraint user_place_course_schedules_time_check "+definition).update();}
        assertThat(catalog.isReady()).isTrue();assertThat(health.health().getStatus()).as("aggregate readiness %s",health.health().getDetails()).isEqualTo(Status.UP);
    }
    @Test void currentKakaoAndPersonalFieldsAreHydratedWithoutCopyingIntoTheCourseOrReceipt() {
        UUID kakao=id(104);db.kakao(kakao);
        var input=command(Action.CREATE_COURSE,null,null,null,"Course",List.of(kakao,CARD),null,null);var created=receipt(service.mutate(input));
        var saved=schedule(created.courseId(),1,null);var before=course(created.courseId());
        assertThat(before.stops().getFirst().place().displayName()).isEqualTo("Current cafe");
        assertThat(before.stops().getFirst().place().address().displayLabel()).isEqualTo("Current road");
        assertThat(before.stops().getFirst().place().category().displayLabel()).isEqualTo("Cafe");
        var personal=before.stops().getLast().place();assertThat(personal.address().kind()).isEqualTo("USER_CONFIRMED");
        assertThat(personal.address().road()).isNull();assertThat(personal.category().displayLabel()).isNull();assertThat(personal.thumbnail()).isNull();
        db.admin.sql("update pinpop.provider_place_snapshots set place_name='Updated cafe',road_address_name=null,category_group_name=null where id=:id").param("id",id(302)).update();
        db.admin.sql("update pinpop.user_sources set preview_url='https://scontent.example.fbcdn.net/second.jpg' where id=:id").param("id",id(201)).update();
        var current=scheduleDetail(saved.scheduleId()).course();assertThat(current.stops().getFirst().place().displayName()).isEqualTo("Updated cafe");
        assertThat(current.stops().getFirst().place().address().displayLabel()).isEqualTo("Current lot");
        assertThat(current.stops().getFirst().place().category().displayLabel()).isEqualTo("Food > Cafe");
        assertThat(current.stops().getFirst().place().thumbnail().url()).isEqualTo("https://scontent.example.fbcdn.net/second.jpg");
        assertThat(current.revision()).isEqualTo(before.revision());assertThat(current.updatedAt()).isEqualTo(before.updatedAt());
        assertThat(service.mutate(input)).isEqualTo(created);
        db.remove(kakao,true);assertThat(scheduleDetail(saved.scheduleId()).course().stops().getFirst().place()).isNull();
    }
    @Test void persistedPreviewWithMultipleLineTerminatorsReturnsClosedFailureAndRollsBack() {
        UUID kakao=id(104);db.kakao(kakao);var course=create("Course",List.of(kakao));
        db.admin.sql("update pinpop.user_sources set preview_url=:url where id=:id").param("url","https://cdninstagram.com/a\nb\nc").param("id",id(201)).update();
        rejected(query(QueryKind.COURSE,course.courseId(),null,20,null),Reason.INTERNAL_ERROR);
        long before=db.count("user_place_course_requests");
        rejected(service.mutate(command(Action.CREATE_COURSE,null,null,null,"Another",List.of(kakao),null,null)),Reason.INTERNAL_ERROR);
        assertThat(db.count("user_place_courses")).isEqualTo(1);assertThat(db.count("user_place_course_requests")).isEqualTo(before);
        assertThat(db.count("user_place_course_request_results")).isEqualTo(before);
    }
    @Test void repeatableReadKeepsCoreAndPlaceProjectionInTheSameSnapshot() {
        var c=create("Before",List.of(CARD));var delegate=new CoursePlaceProjectionService(new JdbcCoursePlaceProjectionRepository(db.runtime));
        CoursePlaceProjectionUseCase projection=request -> {
            new TransactionTemplate(new JdbcTransactionManager(db.adminDataSource)).executeWithoutResult(status -> {
                db.admin.sql("update pinpop.user_place_courses set name='After',revision=2 where id=:id").param("id",c.courseId()).update();
                db.admin.sql("update pinpop.user_place_cards set user_confirmed_name='After place' where id=:id").param("id",CARD).update();
            });
            return delegate.project(request);
        };
        var snapshotService=new SavedPlaceCourseService(new JdbcCourseStore(db.runtime),new TransactionTemplateCourseTransactions(db.runtimeManager,db.runtime),projection,UUID::randomUUID,clock);
        var result=(CourseResult.CourseFound)snapshotService.query(new CourseCommands.Query(OWNER,QueryKind.COURSE,c.courseId(),null,20,null));
        assertThat(result.course().name()).isEqualTo("Before");assertThat(result.course().stops().getFirst().place().displayName()).startsWith("Synthetic place");
        assertThat(course(c.courseId()).name()).isEqualTo("After");assertThat(course(c.courseId()).stops().getFirst().place().displayName()).isEqualTo("After place");
    }
    @Test void pastRemovedSchedulesRemainIndividuallyDeletableAndMaxRevisionRollsBack() {
        clock.set(Instant.parse("2026-09-01T00:00:00Z"));var c=create("Course",List.of(CARD));var s=schedule(c.courseId(),1,null);
        clock.set(Instant.parse("2027-01-01T00:00:00Z"));db.remove(CARD,true);
        var deletion=command(Action.DELETE_SCHEDULE,s.scheduleId(),1L,null,null,List.of(),null,null);var success=receipt(service.mutate(deletion));
        assertThat(service.mutate(deletion)).isEqualTo(success);assertThat(course(c.courseId()).linkedScheduleCount()).isZero();
        db.admin.sql("update pinpop.user_place_courses set revision=9007199254740991 where id=:id").param("id",c.courseId()).update();
        long requests=db.count("user_place_course_requests");
        rejected(service.mutate(command(Action.UPDATE_COURSE,c.courseId(),CourseCommands.MAX_INTEGER,null,"Course",List.of(CARD),null,null)),Reason.LIMIT_EXHAUSTED);
        assertThat(db.count("user_place_course_requests")).isEqualTo(requests);
        receipt(service.mutate(command(Action.DELETE_COURSE,c.courseId(),CourseCommands.MAX_INTEGER,0L,null,List.of(),null,null)));
        assertThat(db.count("user_place_courses")).isZero();
    }
    @Test void transactionBoundsAndIsolationAreInstalledOnTheActualExistingConnection() {
        var transactions=new TransactionTemplateCourseTransactions(db.runtimeManager,db.runtime);
        transactions.write(() -> {
            assertThat(db.runtime.sql("show transaction_isolation").query(String.class).single()).isEqualTo("read committed");
            assertThat(db.runtime.sql("show statement_timeout").query(String.class).single()).isEqualTo("5s");
            assertThat(db.runtime.sql("show lock_timeout").query(String.class).single()).isEqualTo("1s");return true;
        });
        transactions.read(() -> {
            assertThat(db.runtime.sql("show transaction_isolation").query(String.class).single()).isEqualTo("repeatable read");
            assertThat(db.runtime.sql("show transaction_read_only").query(String.class).single()).isEqualTo("on");
            assertThat(db.runtime.sql("show statement_timeout").query(String.class).single()).isEqualTo("2s");return true;
        });
    }
    private static HealthIndicator aggregateHealth() throws Exception {
        var constructor=Class.forName("com.pinpop.auth.bootstrap.database.PostgresqlAuthHealthIndicator").getDeclaredConstructor(DataSource.class,List.class);
        constructor.setAccessible(true);return (HealthIndicator)constructor.newInstance(db.runtimeDataSource,List.of(new SavedPlaceCourseSchemaRequirement(),new com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2RoutinePrivilegeRequirement()));
    }
    private CourseResult.Receipt create(String name,List<UUID> cards) { return receipt(service.mutate(command(Action.CREATE_COURSE,null,null,null,name,cards,null,null))); }
    private CourseResult.Receipt schedule(UUID course,long revision,LocalTime time) {return receipt(service.mutate(command(Action.CREATE_SCHEDULE,course,revision,null,null,List.of(),TODAY,time)));}
    private CourseResult.Course course(UUID id) {return ((CourseResult.CourseFound)query(QueryKind.COURSE,id,null,20,null)).course();}
    private CourseResult.Schedule scheduleDetail(UUID id) {return ((CourseResult.ScheduleFound)query(QueryKind.SCHEDULE,id,null,20,null)).schedule();}
    private CourseResult.Schedules list(LocalDate date,int limit,CourseCommands.Anchor anchor) {return (CourseResult.Schedules)query(QueryKind.SCHEDULES,null,date,limit,anchor);}
    private CourseResult query(QueryKind kind,UUID id,LocalDate date,int limit,CourseCommands.Anchor anchor) {return service.query(new CourseCommands.Query(OWNER,kind,id,date,limit,anchor));}
    private static CourseCommands.Mutation command(Action action,UUID target,Long revision,Long count,String name,List<UUID> cards,LocalDate date,LocalTime time) {
        return new CourseCommands.Mutation(OWNER,action,UUID.randomUUID(),target,revision,count,name,cards,date,time);
    }
    private static CourseResult.Receipt receipt(CourseResult value) {assertThat(value).isInstanceOf(CourseResult.Receipt.class);return (CourseResult.Receipt)value;}
    private static void rejected(CourseResult value,Reason reason) {assertThat(value).isEqualTo(new CourseResult.Rejected(reason));}
    private static List<CourseResult> parallel(Supplier<CourseResult> a,Supplier<CourseResult> b) throws Exception {
        CountDownLatch start=new CountDownLatch(1);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var one=pool.submit(() -> {await(start);return a.get();});var two=pool.submit(() -> {await(start);return b.get();});start.countDown();
            return List.of(one.get(6,TimeUnit.SECONDS),two.get(6,TimeUnit.SECONDS));
        }
    }
    private static void await(CountDownLatch latch) {try {if(!latch.await(4,TimeUnit.SECONDS))throw new AssertionError("fixture barrier timed out");}catch(InterruptedException failure){Thread.currentThread().interrupt();throw new AssertionError(failure);}}
    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now;
        MutableClock(Instant now){this.now=new AtomicReference<>(now);}void set(Instant now){this.now.set(now);}
        @Override public Instant instant(){return now.get();}@Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return Clock.fixed(instant(),zone);}
    }
}
