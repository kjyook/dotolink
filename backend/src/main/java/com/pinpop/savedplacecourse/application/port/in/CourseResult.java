package com.pinpop.savedplacecourse.application.port.in;

import com.pinpop.savedplacecourse.application.port.in.CourseCommands.SourceContract;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecourse.application.port.in.CourseCommands.Action;

/** Typed application outcomes; no HTTP, provider, credential or request payload storage. */
public sealed interface CourseResult {
    enum Reason { REQUEST_INVALID, CURSOR_INVALID, SCHEDULE_DATE_INVALID, NOT_FOUND,
        REVISION_CONFLICT, LINKED_COUNT_CONFLICT, REMOVED_PLACE_CONFLICT, DAY_ITINERARY_CONFLICT,
        IDEMPOTENCY_CONFLICT, LIMIT_EXHAUSTED, OWNER_UNAVAILABLE,
        TEMPORARILY_UNAVAILABLE, INTERNAL_ERROR,PLACE_CONTRACT_REQUIRED,PLACE_DATA_EPOCH_EXPIRED,PLACE_CAPABILITY_UNAVAILABLE }
    record Neutral(UUID dataEpoch,CourseResult result,String placeContract,SourceContract sourceContract) implements CourseResult {
        public Neutral(UUID epoch, CourseResult result, String contract, boolean tiktok) {
            this(epoch, result, contract, SourceContract.tiktok(tiktok));
        }
        public boolean tiktok() { return sourceContract.includesTikTok(); }
        public Neutral(UUID epoch,CourseResult result){this(epoch,result,"neutral-v1");}
        public Neutral(UUID epoch,CourseResult result,String contract){this(epoch,result,contract,false);}
    }
    record Rejected(Reason reason) implements CourseResult { }
    record Receipt(Action action, UUID courseId, UUID scheduleId, Long revision,
            Long deletedScheduleCount) implements CourseResult { }
    record Address(String kind, String displayLabel, String road, String lot) { }
    record Category(String displayLabel, String name, String groupCode, String groupName) { }
    record Thumbnail(String url) { }
    record Source(String platform, String url) { }
    record Place(String displayName, Address address, Category category, Thumbnail thumbnail,NeutralPlace neutral,Source primarySource) {
        public Place(String name,Address address,Category category,Thumbnail thumbnail,NeutralPlace neutral){this(name,address,category,thumbnail,neutral,null);}
        public Place(String name,Address address,Category category,Thumbnail thumbnail){this(name,address,category,thumbnail,null);}
    }
    record ProviderCategory(String name,String groupCode,String groupName) { }
    record Location(String longitude,String latitude) { }
    record MapAction(String provider,String mode,String url,String provenance) { }
    record NeutralPlace(UUID cardId,UUID placeId,UUID dataEpoch,String origin,String identityStatus,UUID rewardGroupId,String visitAvailability,
            String name,String roadAddress,String lotAddress,String providerCategoryRaw,ProviderCategory category,String libraryCategory,String displayCategoryLabel,String categoryPolicyVersion,
            Location location,String coordinateKind,MapAction mapAction,long revision,Thumbnail thumbnail,String identityScheme) { }
    record Stop(int ordinal, UUID cardId, String availability, Place place) { }
    record Course(UUID courseId, String name, long revision, List<Stop> stops,
            long linkedScheduleCount, boolean canSchedule, Instant createdAt, Instant updatedAt) {
        public Course { stops = List.copyOf(stops); }
    }
    record CourseFound(Course course) implements CourseResult { }
    /** Leading ACTIVE stop of a course row; only present on the opt-in list preview projection. */
    record PreviewStop(int ordinal, UUID cardId, Thumbnail thumbnail) { }
    record CourseRow(UUID courseId, String name, long revision, int stopCount,
            boolean hasRemovedStops, long linkedScheduleCount, Thumbnail representativeThumbnail,
            Instant updatedAt,Source representativeSource,List<PreviewStop> previewStops) {
        public CourseRow(UUID courseId,String name,long revision,int stopCount,boolean hasRemovedStops,long linkedScheduleCount,
                Thumbnail thumbnail,Instant updatedAt,Source source){this(courseId,name,revision,stopCount,hasRemovedStops,linkedScheduleCount,thumbnail,updatedAt,source,null);}
        public CourseRow(UUID courseId,String name,long revision,int stopCount,boolean hasRemovedStops,long linkedScheduleCount,
                Thumbnail thumbnail,Instant updatedAt){this(courseId,name,revision,stopCount,hasRemovedStops,linkedScheduleCount,thumbnail,updatedAt,null);}
        public CourseRow { previewStops = previewStops == null ? null : List.copyOf(previewStops); }
    }
    record Courses(List<CourseRow> items, int limit, CourseCommands.Anchor nextAnchor, boolean listPreview) implements CourseResult {
        public Courses(List<CourseRow> items,int limit,CourseCommands.Anchor nextAnchor){this(items,limit,nextAnchor,false);}
        public Courses {
            items = List.copyOf(items);
            for (CourseRow row : items) if ((row.previewStops() != null) != listPreview) throw new IllegalArgumentException("course preview mismatch");
        }
    }
    record Schedule(UUID scheduleId, long revision, LocalDate plannedForDate, LocalTime startTime,
            Course course, Instant createdAt, Instant updatedAt) { }
    record ScheduleFound(Schedule schedule) implements CourseResult { }
    record DayScheduleFound(String kind, Schedule schedule, CourseCommands.Timetable timetable) implements CourseResult { }
    /** Day-itinerary facts of one schedule list item; same meaning as the day-itinerary detail projection. */
    record ScheduleKind(String kind, CourseCommands.Timetable timetable) {
        public ScheduleKind {
            if ("REUSABLE".equals(kind) ? timetable != null : !"DAY_ITINERARY".equals(kind) || timetable == null)
                throw new IllegalArgumentException("schedule kind mismatch");
        }
    }
    record Schedules(LocalDate date, List<Schedule> items, int limit,
            CourseCommands.Anchor nextAnchor, List<ScheduleKind> kinds) implements CourseResult {
        public Schedules(LocalDate date,List<Schedule> items,int limit,CourseCommands.Anchor nextAnchor){this(date,items,limit,nextAnchor,null);}
        public Schedules {
            items = List.copyOf(items);
            if (kinds != null) {
                kinds = List.copyOf(kinds);
                if (kinds.size() != items.size()) throw new IllegalArgumentException("schedule kinds mismatch");
            }
        }
        public boolean listPreview() { return kinds != null; }
    }
    record Day(LocalDate date, long scheduleCount) { }
    record Calendar(LocalDate weekStart, List<Day> days) implements CourseResult {
        public Calendar { days = List.copyOf(days); }
    }
}
