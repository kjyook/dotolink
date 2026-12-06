package com.pinpop.savedplacecourse.application.port.out;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.savedplacecourse.domain.CourseRecords.*;
import com.pinpop.savedplacecourse.domain.DayTimetable;

/** Same-transaction persistence. Locks are requested explicitly by the application. */
public interface CourseStore {
    default boolean lockNeutralOwner(UUID owner){throw new UnsupportedOperationException("neutral course authority unavailable");}
    boolean ownerActive(UUID owner, boolean lock);
    Optional<CommittedRequest> committed(UUID owner, byte[] keyDigest);
    boolean reserve(UUID id, Mutation mutation, byte[] keyDigest, byte[] requestDigest, Instant now);
    default boolean reserve(UUID id,Mutation mutation,byte[] key,byte[] digest,Instant now,UUID rights){if(mutation.dataEpoch()!=null||rights!=null)throw new IllegalStateException("neutral course receipt unavailable");return reserve(id,mutation,key,digest,now);}
    Optional<Course> course(UUID owner, UUID id, boolean lock);
    List<Course> courses(UUID owner, int count, Anchor anchor);
    List<Course> coursesByIds(UUID owner, List<UUID> ids);
    Optional<UUID> scheduleParent(UUID owner, UUID id);
    Optional<Schedule> schedule(UUID owner, UUID id, boolean lock);
    List<Schedule> schedules(UUID owner, LocalDate date, int count, Anchor anchor);
    List<Day> calendar(UUID owner, LocalDate start);
    default List<UUID> calendarCardIds(UUID owner,LocalDate start){throw new UnsupportedOperationException("calendar membership authority unavailable");}
    void createCourse(UUID owner, UUID id, String name, List<UUID> cards, Instant now);
    void updateCourse(UUID owner, UUID id, String name, List<UUID> cards, long revision, Instant now);
    void deleteCourse(UUID owner, UUID id);
    void createSchedule(UUID owner, UUID id, UUID course, LocalDate date, LocalTime time, Instant now);
    void updateSchedule(UUID owner, UUID id, LocalDate date, LocalTime time, long revision, Instant now);
    void deleteSchedule(UUID owner, UUID id);
    default void markDayCourse(UUID owner, UUID course) { throw new UnsupportedOperationException("day schema unavailable"); }
    default void saveTimetable(UUID owner, UUID schedule, DayTimetable timetable) { throw new UnsupportedOperationException("day schema unavailable"); }
    void record(UUID requestId, UUID owner, Receipt receipt, Instant now);
}
