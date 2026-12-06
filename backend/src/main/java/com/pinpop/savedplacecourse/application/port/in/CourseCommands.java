package com.pinpop.savedplacecourse.application.port.in;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Framework-free public inputs; ownership comes only from the authenticated adapter. */
public final class CourseCommands {
    public static final long MAX_INTEGER = 9_007_199_254_740_991L;
    private CourseCommands() { }
    public enum Action { CREATE_COURSE, UPDATE_COURSE, DELETE_COURSE,
        CREATE_SCHEDULE, UPDATE_SCHEDULE, DELETE_SCHEDULE, CREATE_DAY_ITINERARY, UPDATE_DAY_ITINERARY }
    public enum QueryKind { COURSES, COURSE, SCHEDULES, SCHEDULE, DAY_SCHEDULE, CALENDAR }

    public record Mutation(UUID ownerId, Action action, UUID key, UUID targetId,
            Long expectedRevision, Long expectedLinkedScheduleCount, String name,
            List<UUID> cardIds, LocalDate plannedForDate, LocalTime startTime,UUID dataEpoch,String placeContract) {
        public Mutation(UUID owner,Action action,UUID key,UUID target,Long revision,Long count,String name,List<UUID> cards,LocalDate date,LocalTime time){this(owner,action,key,target,revision,count,name,cards,date,time,null);}
        public Mutation(UUID owner,Action action,UUID key,UUID target,Long revision,Long count,String name,List<UUID> cards,LocalDate date,LocalTime time,UUID epoch){this(owner,action,key,target,revision,count,name,cards,date,time,epoch,epoch==null?null:"neutral-v1");}
        public Mutation {
            contract(dataEpoch,placeContract);
            Objects.requireNonNull(ownerId); Objects.requireNonNull(action);
            Objects.requireNonNull(key);
            if (action == Action.CREATE_DAY_ITINERARY || action == Action.UPDATE_DAY_ITINERARY) invalid();
            if (key.version() != 4 || key.variant() != 2) invalid();
            cardIds = cardIds == null ? List.of() : List.copyOf(cardIds);
            boolean courseInput = action == Action.CREATE_COURSE || action == Action.UPDATE_COURSE;
            boolean scheduleInput = action == Action.CREATE_SCHEDULE || action == Action.UPDATE_SCHEDULE;
            if (courseInput) {
                name = normalizeName(name);
                if (cardIds.isEmpty() || cardIds.size() > 10
                        || new HashSet<>(cardIds).size() != cardIds.size()) invalid();
            } else if (name != null || !cardIds.isEmpty()) invalid();
            if (action == Action.CREATE_COURSE) {
                if (targetId != null || expectedRevision != null) invalid();
            } else if (targetId == null || !safe(expectedRevision, 1)) invalid();
            if (action == Action.DELETE_COURSE) {
                if (!safe(expectedLinkedScheduleCount, 0)) invalid();
            } else if (expectedLinkedScheduleCount != null) invalid();
            if (scheduleInput) {
                if (!validDate(plannedForDate) || (startTime != null
                        && (startTime.getSecond() != 0 || startTime.getNano() != 0))) invalid();
            } else if (plannedForDate != null || startTime != null) invalid();
        }
    }
    public record TimedStop(UUID cardId, LocalTime arrivalTime, int stayMinutes, int travelMinutesToNext) { }
    public record Timetable(List<TimedStop> stops) {
        public Timetable { stops = List.copyOf(stops); }
    }
    public record DayMutation(UUID ownerId, Action action, UUID key, UUID scheduleId, Long expectedRevision,
            String name, LocalDate plannedForDate, Timetable timetable,
            UUID dataEpoch, String placeContract) {
        public DayMutation {
            Objects.requireNonNull(ownerId); Objects.requireNonNull(key); Objects.requireNonNull(timetable);
            if (key.version() != 4 || key.variant() != 2 || dataEpoch == null || !"neutral-v2".equals(placeContract)
                    || !validDate(plannedForDate)) invalid();
            name = normalizeName(name);
            if (action == Action.CREATE_DAY_ITINERARY) {
                if (scheduleId != null || expectedRevision != null) invalid();
            } else if (action != Action.UPDATE_DAY_ITINERARY || scheduleId == null || !safe(expectedRevision,1)) invalid();
        }
    }
    public enum SourceContract {
        LEGACY(null), TIKTOK_V1("tiktok-v1"), SOCIAL_V2("social-v2");

        public static final String HEADER = "X-PinPop-Source-Contract";
        private final String wire;

        SourceContract(String wire) { this.wire = wire; }
        public String wire() { return wire; }
        public boolean includesTikTok() { return this != LEGACY; }
        public static SourceContract tiktok(boolean enabled) { return enabled ? TIKTOK_V1 : LEGACY; }
    }

    public record Anchor(UUID id, Instant updatedAt, LocalTime startTime) { }
    public record Query(UUID ownerId, QueryKind kind, UUID resourceId, LocalDate date,
            int limit, Anchor anchor,UUID dataEpoch,String placeContract, SourceContract sourceContract, boolean listPreview) {
        public Query(UUID owner, QueryKind kind, UUID resource, LocalDate date, int limit, Anchor anchor, UUID epoch,
                String contract, boolean tiktok, boolean listPreview) {
            this(owner, kind, resource, date, limit, anchor, epoch, contract, SourceContract.tiktok(tiktok), listPreview);
        }
        public boolean tiktok() { return sourceContract.includesTikTok(); }
        public Query(UUID owner,QueryKind kind,UUID resource,LocalDate date,int limit,Anchor anchor,UUID epoch,String contract,boolean tiktok){this(owner,kind,resource,date,limit,anchor,epoch,contract,tiktok,false);}
        public Query(UUID owner,QueryKind kind,UUID resource,LocalDate date,int limit,Anchor anchor,UUID epoch,String contract){this(owner,kind,resource,date,limit,anchor,epoch,contract,false);}
        public Query(UUID owner,QueryKind kind,UUID resource,LocalDate date,int limit,Anchor anchor){this(owner,kind,resource,date,limit,anchor,null);}
        public Query(UUID owner,QueryKind kind,UUID resource,LocalDate date,int limit,Anchor anchor,UUID epoch){this(owner,kind,resource,date,limit,anchor,epoch,epoch==null?null:"neutral-v1");}
        public Query {
            contract(dataEpoch,placeContract);
            if (sourceContract.includesTikTok() && (!"neutral-v2".equals(placeContract) || kind == QueryKind.CALENDAR || kind == QueryKind.DAY_SCHEDULE)) invalid();
            if (listPreview && (!sourceContract.includesTikTok() || kind != QueryKind.COURSES && kind != QueryKind.SCHEDULES)) invalid();
            Objects.requireNonNull(ownerId); Objects.requireNonNull(kind);
            if (limit < 1 || limit > 50) invalid();
            if ((kind == QueryKind.COURSE || kind == QueryKind.SCHEDULE || kind == QueryKind.DAY_SCHEDULE) != (resourceId != null)) invalid();
            if ((kind == QueryKind.SCHEDULES || kind == QueryKind.CALENDAR) != (date != null)) invalid();
            if (date != null && !validDate(date)) invalid();
            if (kind == QueryKind.CALENDAR && (date.getDayOfWeek().getValue() != 1
                    || date.plusDays(6).getYear() > 9999)) invalid();
            if (kind == QueryKind.DAY_SCHEDULE && (dataEpoch == null || !"neutral-v2".equals(placeContract))) invalid();
            if (anchor != null && kind != QueryKind.COURSES && kind != QueryKind.SCHEDULES) invalid();
        }
    }
    public static boolean safe(Long value, long minimum) {
        return value != null && value >= minimum && value <= MAX_INTEGER;
    }
    public static boolean validDate(LocalDate value) {
        return value != null && value.getYear() >= 1 && value.getYear() <= 9999;
    }
    public static String normalizeName(String value) {
        if (value == null) invalid();
        int begin = 0, end = value.length();
        while (begin < end && trim(value.charAt(begin))) begin++;
        while (end > begin && trim(value.charAt(end - 1))) end--;
        String result = value.substring(begin, end);
        int count = 0;
        for (int i = 0; i < result.length();) {
            char ch = result.charAt(i++);
            if (ch <= 0x1f || ch == 0x7f || Character.isLowSurrogate(ch)) invalid();
            if (Character.isHighSurrogate(ch)) {
                if (i >= result.length() || !Character.isLowSurrogate(result.charAt(i++))) invalid();
            }
            count++;
        }
        if (count < 1 || count > 80 || result.getBytes(StandardCharsets.UTF_8).length > 320) invalid();
        return result;
    }
    private static boolean trim(char ch) {
        return ch == 0x09 || ch == 0x0a || ch == 0x0b || ch == 0x0c || ch == 0x0d
                || ch == 0x20 || ch == 0xa0 || ch == 0x1680 || ch >= 0x2000 && ch <= 0x200a
                || ch == 0x2028 || ch == 0x2029 || ch == 0x202f || ch == 0x205f
                || ch == 0x3000 || ch == 0xfeff;
    }
    private static void contract(UUID epoch,String contract){if(epoch==null?contract!=null:!java.util.Set.of("neutral-v1","neutral-v2").contains(contract))invalid();}
    private static void invalid() { throw new IllegalArgumentException("invalid course input"); }
}
