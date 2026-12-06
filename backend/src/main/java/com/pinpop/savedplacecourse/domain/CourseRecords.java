package com.pinpop.savedplacecourse.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

public final class CourseRecords {
    private CourseRecords() { }
    public enum Action { CREATE_COURSE, UPDATE_COURSE, DELETE_COURSE,
        CREATE_SCHEDULE, UPDATE_SCHEDULE, DELETE_SCHEDULE, CREATE_DAY_ITINERARY, UPDATE_DAY_ITINERARY }
    public record Mutation(UUID ownerId, Action action, UUID key, UUID targetId,
            Long expectedRevision, Long expectedCount, String name, List<UUID> cards,
            LocalDate date, LocalTime time,UUID dataEpoch,String placeContract, DayTimetable timetable) {
        public Mutation(UUID owner,Action action,UUID key,UUID target,Long revision,Long count,String name,List<UUID> cards,LocalDate date,LocalTime time,UUID epoch,String contract){this(owner,action,key,target,revision,count,name,cards,date,time,epoch,contract,null);}
        public Mutation(UUID owner,Action action,UUID key,UUID target,Long revision,Long count,String name,List<UUID> cards,LocalDate date,LocalTime time){this(owner,action,key,target,revision,count,name,cards,date,time,null);}
        public Mutation(UUID owner,Action action,UUID key,UUID target,Long revision,Long count,String name,List<UUID> cards,LocalDate date,LocalTime time,UUID epoch){this(owner,action,key,target,revision,count,name,cards,date,time,epoch,epoch==null?null:"neutral-v1");}
        public Mutation { if(dataEpoch==null?placeContract!=null:!java.util.Set.of("neutral-v1","neutral-v2").contains(placeContract))throw new IllegalArgumentException("invalid course contract"); cards = List.copyOf(cards); }
    }
    public record Course(UUID id, String name, long revision, Instant createdAt, Instant updatedAt,
            List<UUID> cards, long linkedCount, boolean dayItinerary) {
        public Course(UUID id,String name,long revision,Instant created,Instant updated,List<UUID> cards,long count){this(id,name,revision,created,updated,cards,count,false);}
        public Course { cards = List.copyOf(cards); }
    }
    public record Schedule(UUID id, UUID courseId, LocalDate date, LocalTime time,
            long revision, Instant createdAt, Instant updatedAt, DayTimetable timetable) {
        public Schedule(UUID id,UUID course,LocalDate date,LocalTime time,long revision,Instant created,Instant updated){this(id,course,date,time,revision,created,updated,null);}
    }
    public record Receipt(Action action, UUID courseId, UUID scheduleId, Long revision, Long deletedCount) { }
    public enum ReceiptProfile { LEGACY_V1, NAVER_V1, NEUTRAL_NO_PROJECTION_V1 }
    public record CommittedRequest(byte[] digest, Receipt receipt, UUID dataEpoch, UUID rightsId,
            ReceiptProfile profile) {
        public CommittedRequest(byte[] digest, Receipt receipt) {
            this(digest, receipt, null, null, ReceiptProfile.LEGACY_V1);
        }
        public CommittedRequest {
            boolean valid = profile != null && switch (profile) {
                case LEGACY_V1 -> dataEpoch == null && rightsId == null;
                case NAVER_V1 -> dataEpoch != null && rightsId != null;
                case NEUTRAL_NO_PROJECTION_V1 -> dataEpoch != null && rightsId == null;
            };
            if (!valid) throw new IllegalArgumentException("invalid course receipt authority");
            digest = digest.clone();
        }
        @Override public byte[] digest() { return digest.clone(); }
    }
    public record Anchor(UUID id, Instant updatedAt, LocalTime time) { }
    public record Day(LocalDate date, long count) { }
}
