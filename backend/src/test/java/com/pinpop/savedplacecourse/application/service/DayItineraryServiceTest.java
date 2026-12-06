package com.pinpop.savedplacecourse.application.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.Action;
import com.pinpop.savedplacecourse.application.port.in.CourseResult;
import com.pinpop.savedplacecourse.application.port.out.CourseStore;
import com.pinpop.savedplacecourse.application.port.out.CourseTransactions;
import com.pinpop.savedplacecourse.domain.CourseDigests;
import com.pinpop.savedplacecourse.domain.CourseRecords;
import com.pinpop.savedplacecourse.domain.DayTimetable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Application behavior only. Database atomicity and migration remain a separate integration obligation. */
class DayItineraryServiceTest {
    private static final UUID OWNER=UUID.randomUUID(), EPOCH=UUID.randomUUID(), KEY=UUID.randomUUID();
    private static final UUID CARD=UUID.randomUUID(), SECOND=UUID.randomUUID(), COURSE=UUID.randomUUID(), SCHEDULE=UUID.randomUUID();
    private static final Instant NOW=Instant.parse("2026-11-12T00:00:00Z");
    private static final LocalDate DATE=LocalDate.parse("2026-11-12");
    private final CourseStore store=mock(CourseStore.class);
    private final CoursePlaceProjectionUseCase projection=mock(CoursePlaceProjectionUseCase.class);
    private int writes;
    private final CourseTransactions transactions=new CourseTransactions() {
        public <T> T write(Supplier<T> operation) { writes++; return operation.get(); }
        public <T> T read(Supplier<T> operation) { return operation.get(); }
    };
    private final SavedPlaceCourseService service=new SavedPlaceCourseService(store,transactions,projection,UUID::randomUUID,Clock.fixed(NOW,ZoneOffset.UTC));
    @BeforeEach void setup() {
        when(store.lockNeutralOwner(OWNER)).thenReturn(true);
        when(store.ownerActive(OWNER,false)).thenReturn(true);
        when(store.committed(eq(OWNER),any())).thenReturn(Optional.empty());
        when(store.reserve(any(),any(),any(),any(),any(),isNull())).thenReturn(true);
        when(projection.dataEpoch(OWNER)).thenReturn(EPOCH);
        when(projection.project(any())).thenAnswer(call -> {
            var request=(CoursePlaceProjectionUseCase.Request)call.getArgument(0);
            return request.cardIds().stream().filter(id -> id.equals(CARD)||id.equals(SECOND))
                    .map(id -> new CoursePlaceProjectionUseCase.Card(id,true,"USER_CONFIRMED","Place","Address",null,null,null,null,null,null)).toList();
        });
    }
    @Test void createUsesOneWriteTransactionAndRecordsTheOwnedScheduleWithAllTimeValues() {
        var input=create(timetable(CARD));
        var receipt=receipt(service.mutateDay(input));
        assertThat(receipt.action()).isEqualTo(Action.CREATE_DAY_ITINERARY);
        assertThat(receipt.revision()).isEqualTo(1);
        assertThat(receipt.courseId()).isNotEqualTo(receipt.scheduleId());
        assertThat(writes).isEqualTo(1);
        verify(store).createCourse(eq(OWNER),eq(receipt.courseId()),eq("하루 일정"),eq(List.of(CARD)),eq(NOW));
        verify(store).markDayCourse(OWNER,receipt.courseId());
        verify(store).createSchedule(OWNER,receipt.scheduleId(),receipt.courseId(),DATE,LocalTime.of(10,0),NOW);
        verify(store).saveTimetable(eq(OWNER),eq(receipt.scheduleId()),eq(new DayTimetable(List.of(new DayTimetable.Stop(CARD,LocalTime.of(10,0),60,0)))));
        verify(store).record(any(),eq(OWNER),argThat(value -> value.scheduleId().equals(receipt.scheduleId())),eq(NOW));
    }
    @Test void replayAfterResourceDeletionReturnsTheReceiptWithoutRecreatingAnything() {
        var input=create(timetable(CARD));
        var command=domain(input);
        var saved=new CourseRecords.Receipt(CourseRecords.Action.CREATE_DAY_ITINERARY,COURSE,SCHEDULE,1L,null);
        when(store.committed(eq(OWNER),any())).thenReturn(Optional.of(new CourseRecords.CommittedRequest(
                CourseDigests.request(command),saved,EPOCH,null,CourseRecords.ReceiptProfile.NEUTRAL_NO_PROJECTION_V1)));
        var replay=receipt(service.mutateDay(input));
        assertThat(replay.scheduleId()).isEqualTo(SCHEDULE);
        verify(store,never()).createCourse(any(),any(),any(),any(),any());
        verify(store,never()).saveTimetable(any(),any(),any());
        var changed=new CourseCommands.DayMutation(OWNER,Action.CREATE_DAY_ITINERARY,KEY,null,null,"다른 이름",DATE,input.timetable(),EPOCH,"neutral-v2");
        assertThat(service.mutateDay(changed)).isEqualTo(new CourseResult.Rejected(CourseResult.Reason.IDEMPOTENCY_CONFLICT));
    }
    @Test void invalidTimeOrAnotherOwnersCardCannotCreateAResource() {
        var overlapping=new CourseCommands.Timetable(List.of(stop(CARD,"10:00",60,15),stop(SECOND,"11:00",30,0)));
        assertThat(service.mutateDay(create(overlapping))).isEqualTo(new CourseResult.Rejected(CourseResult.Reason.REQUEST_INVALID));
        assertThat(writes).isZero();
        assertThat(service.mutateDay(create(timetable(UUID.randomUUID())))).isEqualTo(new CourseResult.Rejected(CourseResult.Reason.NOT_FOUND));
        verify(store,never()).createCourse(any(),any(),any(),any(),any());
        verify(store,never()).record(any(),any(),any(),any());
    }
    @Test void updateUsesScheduleRevisionAndKeepsOtherSchedulesIndependent() {
        existing(true);
        var input=new CourseCommands.DayMutation(OWNER,Action.UPDATE_DAY_ITINERARY,KEY,SCHEDULE,3L,"편집한 일정",DATE,
                new CourseCommands.Timetable(List.of(stop(CARD,"12:30",40,0))),EPOCH,"neutral-v2");
        var receipt=receipt(service.mutateDay(input));
        assertThat(receipt.revision()).isEqualTo(4);
        assertThat(receipt.scheduleId()).isEqualTo(SCHEDULE);
        verify(store).updateCourse(OWNER,COURSE,"편집한 일정",List.of(CARD),8L,NOW);
        verify(store).updateSchedule(OWNER,SCHEDULE,DATE,LocalTime.of(12,30),4L,NOW);
        verify(store,never()).createCourse(any(),any(),any(),any(),any());
        var stale=new CourseCommands.DayMutation(OWNER,input.action(),UUID.randomUUID(),SCHEDULE,2L,input.name(),DATE,input.timetable(),EPOCH,"neutral-v2");
        assertThat(service.mutateDay(stale)).isEqualTo(new CourseResult.Rejected(CourseResult.Reason.REVISION_CONFLICT));
    }
    @Test void editsCanRetainAnExistingRemovedPlaceholderButCannotAddARemovedCard() {
        existing(true);
        doAnswer(call -> ((CoursePlaceProjectionUseCase.Request)call.getArgument(0)).cardIds().stream()
                .map(id -> new CoursePlaceProjectionUseCase.Card(id,false,"USER_CONFIRMED",null,null,null,null,null,null,null,null)).toList())
                .when(projection).project(any());
        var retained=new CourseCommands.DayMutation(OWNER,Action.UPDATE_DAY_ITINERARY,KEY,SCHEDULE,3L,"일정",DATE,timetable(CARD),EPOCH,"neutral-v2");
        assertThat(receipt(service.mutateDay(retained)).revision()).isEqualTo(4);
        var added=new CourseCommands.DayMutation(OWNER,Action.UPDATE_DAY_ITINERARY,UUID.randomUUID(),SCHEDULE,3L,"일정",DATE,timetable(SECOND),EPOCH,"neutral-v2");
        assertThat(service.mutateDay(added)).isEqualTo(new CourseResult.Rejected(CourseResult.Reason.REMOVED_PLACE_CONFLICT));
    }
    @Test void oldMutationsCannotShareOrDesynchronizeTheDedicatedCourseButDeleteCleansItUp() {
        existing(true);
        for (var command:List.of(
                new CourseCommands.Mutation(OWNER,Action.UPDATE_COURSE,KEY,COURSE,7L,null,"changed",List.of(CARD),null,null,EPOCH,"neutral-v2"),
                new CourseCommands.Mutation(OWNER,Action.DELETE_COURSE,KEY,COURSE,7L,1L,null,List.of(),null,null,EPOCH,"neutral-v2"),
                new CourseCommands.Mutation(OWNER,Action.CREATE_SCHEDULE,KEY,COURSE,7L,null,null,List.of(),DATE,null,EPOCH,"neutral-v2"),
                new CourseCommands.Mutation(OWNER,Action.UPDATE_SCHEDULE,KEY,SCHEDULE,3L,null,null,List.of(),DATE,null,EPOCH,"neutral-v2")))
            assertThat(service.mutate(command)).isEqualTo(new CourseResult.Rejected(CourseResult.Reason.DAY_ITINERARY_CONFLICT));
        var deleted=receipt(service.mutate(new CourseCommands.Mutation(OWNER,Action.DELETE_SCHEDULE,UUID.randomUUID(),SCHEDULE,3L,null,null,List.of(),null,null,EPOCH,"neutral-v2")));
        assertThat(deleted.action()).isEqualTo(Action.DELETE_SCHEDULE);
        verify(store).deleteSchedule(OWNER,SCHEDULE);
        verify(store).deleteCourse(OWNER,COURSE);
    }
    @Test void oldReusableScheduleDeletionRetainsItsSharedCourse() {
        existing(false);
        receipt(service.mutate(new CourseCommands.Mutation(OWNER,Action.DELETE_SCHEDULE,KEY,SCHEDULE,3L,null,null,List.of(),null,null,EPOCH,"neutral-v2")));
        verify(store).deleteSchedule(OWNER,SCHEDULE);
        verify(store,never()).deleteCourse(any(),any());
    }
    @Test void projectionIsOptInAndReopeningDoesNotCreateAWrite() {
        existing(true);
        var savedSchedule=store.schedule(OWNER,SCHEDULE,true);
        var savedCourse=store.course(OWNER,COURSE,true).orElseThrow();
        when(store.schedule(OWNER,SCHEDULE,false)).thenReturn(savedSchedule);
        when(store.coursesByIds(OWNER,List.of(COURSE))).thenReturn(List.of(savedCourse));
        var input=new CourseCommands.Query(OWNER,CourseCommands.QueryKind.DAY_SCHEDULE,SCHEDULE,null,20,null,EPOCH,"neutral-v2");
        var result=(CourseResult.DayScheduleFound)((CourseResult.Neutral)service.query(input)).result();
        assertThat(result.kind()).isEqualTo("DAY_ITINERARY");
        assertThat(result.timetable()).isEqualTo(timetable(CARD));
        assertThat(writes).isZero();
    }
    private void existing(boolean day) {
        var timetable=new DayTimetable(List.of(new DayTimetable.Stop(CARD,LocalTime.of(10,0),60,0)));
        var course=new CourseRecords.Course(COURSE,"일정",7,NOW,NOW,List.of(CARD),1,day);
        when(store.scheduleParent(OWNER,SCHEDULE)).thenReturn(Optional.of(COURSE));
        when(store.course(OWNER,COURSE,true)).thenReturn(Optional.of(course));
        when(store.course(OWNER,COURSE,false)).thenReturn(Optional.of(course));
        when(store.schedule(OWNER,SCHEDULE,true)).thenReturn(Optional.of(new CourseRecords.Schedule(SCHEDULE,COURSE,DATE,LocalTime.of(10,0),3,NOW,NOW,day?timetable:null)));
    }
    private static CourseCommands.DayMutation create(CourseCommands.Timetable value) {
        return new CourseCommands.DayMutation(OWNER,Action.CREATE_DAY_ITINERARY,KEY,null,null,"하루 일정",DATE,value,EPOCH,"neutral-v2");
    }
    private static CourseCommands.Timetable timetable(UUID card) { return new CourseCommands.Timetable(List.of(stop(card,"10:00",60,0))); }
    private static CourseCommands.TimedStop stop(UUID card,String time,int stay,int travel) { return new CourseCommands.TimedStop(card,LocalTime.parse(time),stay,travel); }
    private static CourseResult.Receipt receipt(CourseResult result) { return (CourseResult.Receipt)((CourseResult.Neutral)result).result(); }
    private static CourseRecords.Mutation domain(CourseCommands.DayMutation input) {
        var timetable=new DayTimetable(input.timetable().stops().stream().map(s -> new DayTimetable.Stop(s.cardId(),s.arrivalTime(),s.stayMinutes(),s.travelMinutesToNext())).toList());
        return new CourseRecords.Mutation(OWNER,CourseRecords.Action.valueOf(input.action().name()),KEY,null,null,null,input.name(),timetable.cardIds(),DATE,timetable.startTime(),EPOCH,"neutral-v2",timetable);
    }
}
