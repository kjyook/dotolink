package com.pinpop.savedplacecourse.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.savedplacecourse.application.port.out.CourseStore;
import com.pinpop.savedplacecourse.domain.CourseRecords.*;
import com.pinpop.savedplacecourse.domain.DayTimetable;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** V17 SQL adapter: explicit owner predicates, keyset pagination and append-only receipts. */
public final class JdbcCourseStore implements CourseStore {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcClient jdbc;
    public JdbcCourseStore(JdbcClient jdbc) { this.jdbc = Objects.requireNonNull(jdbc); }
    @Override public boolean lockNeutralOwner(UUID owner){return call(()->{
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("course transaction required");
        jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.place-runtime-state.v1',0))").query((row,i)->1).single();
        return jdbc.sql("select id from pinpop.auth_users where id=:owner and status='ACTIVE' for no key update").param("owner",owner).query(UUID.class).optional().isPresent();
    });}
    @Override public boolean ownerActive(UUID owner, boolean lock) {
        return call(() -> jdbc.sql("select u.id from pinpop.auth_users u where u.id=:owner and u.status='ACTIVE'"
                + (lock ? " for key share of u" : "")).param("owner", owner).query(UUID.class).optional().isPresent());
    }
    @Override public Optional<CommittedRequest> committed(UUID owner, byte[] key) {
        return call(() -> jdbc.sql("""
            select request.request_digest,to_jsonb(request)->>'data_epoch' receipt_epoch,to_jsonb(request)->>'neutral_rights_id' receipt_rights,
                CASE WHEN jsonb_exists(to_jsonb(request),'contract_profile') THEN to_jsonb(request)->>'contract_profile'
                    ELSE 'LEGACY_V1' END receipt_profile, result.action, result.course_id, result.schedule_id,
                result.revision, result.deleted_schedule_count
            from pinpop.user_place_course_requests request
            left join pinpop.user_place_course_request_results result on result.request_id=request.id
                and result.user_id=request.user_id and result.action=request.action
            where request.user_id=:owner and request.key_digest=:key
            """).param("owner", owner).param("key", key).query((row, n) -> {
                if (row.getString("action") == null) throw new IllegalStateException("incomplete course receipt");
                return new CommittedRequest(row.getBytes("request_digest"), new Receipt(Action.valueOf(row.getString("action")),
                    row.getObject("course_id", UUID.class), row.getObject("schedule_id", UUID.class),
                    row.getObject("revision", Long.class), row.getObject("deleted_schedule_count", Long.class)),nullableUuid(row.getString("receipt_epoch")),nullableUuid(row.getString("receipt_rights")),ReceiptProfile.valueOf(row.getString("receipt_profile")));
            }).optional());
    }
    @Override public boolean reserve(UUID id, Mutation mutation, byte[] key, byte[] digest, Instant now) {
        return call(() -> jdbc.sql("""
            insert into pinpop.user_place_course_requests
                (id,user_id,action,target_id,expected_revision,expected_linked_schedule_count,key_digest,request_digest,created_at)
            values (:id,:owner,:action,:target,:revision,:count,:key,:digest,:now)
            on conflict(user_id,key_digest) do nothing
            """).param("id", id).param("owner", mutation.ownerId()).param("action", mutation.action().name())
            .param("target", mutation.targetId(), Types.OTHER).param("revision", mutation.expectedRevision(), Types.BIGINT)
            .param("count", mutation.expectedCount(), Types.BIGINT).param("key", key).param("digest", digest)
            .param("now", utc(now)).update() == 1);
    }
    private static UUID nullableUuid(String value){return value==null?null:UUID.fromString(value);}
    @Override public boolean reserve(UUID id,Mutation mutation,byte[] key,byte[] digest,Instant now,UUID rights){
        if(mutation.dataEpoch()==null) {
            if(rights!=null)throw new IllegalArgumentException("legacy course receipt cannot retain rights");
            return reserve(id,mutation,key,digest,now);
        }
        String profile=rights==null?ReceiptProfile.NEUTRAL_NO_PROJECTION_V1.name():ReceiptProfile.NAVER_V1.name();
        return call(()->jdbc.sql("""
            insert into pinpop.user_place_course_requests(id,user_id,action,target_id,expected_revision,expected_linked_schedule_count,key_digest,request_digest,created_at,data_epoch,neutral_rights_id,contract_profile)
            values(:id,:owner,:action,:target,:revision,:count,:key,:digest,:now,:epoch,:rights,:profile) on conflict(user_id,key_digest) do nothing
            """).param("id",id).param("owner",mutation.ownerId()).param("action",mutation.action().name()).param("target",mutation.targetId(),Types.OTHER).param("revision",mutation.expectedRevision(),Types.BIGINT).param("count",mutation.expectedCount(),Types.BIGINT).param("key",key).param("digest",digest).param("now",utc(now)).param("epoch",mutation.dataEpoch()).param("rights",rights,Types.OTHER).param("profile",profile).update()==1);
    }
    @Override public Optional<Course> course(UUID owner, UUID id, boolean lock) {
        return call(() -> {
            var row = jdbc.sql("select c.*,coalesce(to_jsonb(c)->>'usage_kind','REUSABLE') day_usage_kind from pinpop.user_place_courses c where c.user_id=:owner and c.id=:id"
                    + (lock ? " for update of c" : ""))
                .param("owner", owner).param("id", id).query(JdbcCourseStore::courseRow).optional();
            return row.map(value -> metadata(owner, List.of(value)).getFirst());
        });
    }
    @Override public List<Course> courses(UUID owner, int count, Anchor anchor) {
        return call(() -> {
            var query = jdbc.sql("select c.*,coalesce(to_jsonb(c)->>'usage_kind','REUSABLE') day_usage_kind from pinpop.user_place_courses c where c.user_id=:owner and coalesce(to_jsonb(c)->>'usage_kind','REUSABLE')='REUSABLE'"
                + (anchor == null ? "" : " and (c.updated_at,c.id)<(:updated,:id)")
                + " order by c.updated_at desc,c.id desc limit :limit").param("owner", owner).param("limit", count);
            if (anchor != null) query = query.param("updated", utc(anchor.updatedAt())).param("id", anchor.id());
            return query.query(JdbcCourseStore::courseRow).list();
        });
    }
    @Override public List<Course> coursesByIds(UUID owner, List<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        if (ids.size() > 50) throw new IllegalArgumentException("course hydration bounds exceeded");
        return call(() -> metadata(owner, jdbc.sql("select c.*,coalesce(to_jsonb(c)->>'usage_kind','REUSABLE') day_usage_kind from pinpop.user_place_courses c where c.user_id=:owner and c.id in (:ids)")
                .param("owner", owner).param("ids", ids).query(JdbcCourseStore::courseRow).list()));
    }
    private List<Course> metadata(UUID owner, List<Course> rows) {
        if (rows.isEmpty()) return rows;
        List<UUID> ids = rows.stream().map(Course::id).toList();
        Map<UUID, List<UUID>> stops = new HashMap<>();
        jdbc.sql("select course_id,card_id,ordinal from pinpop.user_place_course_stops where user_id=:owner and course_id in (:ids) order by course_id,ordinal")
            .param("owner", owner).param("ids", ids).query((row, n) -> {
                var list = stops.computeIfAbsent(row.getObject("course_id", UUID.class), ignored -> new ArrayList<>());
                if (row.getInt("ordinal") != list.size() || list.size() >= 10) throw new IllegalStateException("noncanonical course stops");
                list.add(row.getObject("card_id", UUID.class));
                return 0;
            }).list();
        Map<UUID, Long> counts = new HashMap<>();
        jdbc.sql("select course_id,count(*) as total from pinpop.user_place_course_schedules where user_id=:owner and course_id in (:ids) group by course_id")
            .param("owner", owner).param("ids", ids).query((row, n) -> {
                counts.put(row.getObject("course_id", UUID.class), row.getLong("total")); return 0;
            }).list();
        return rows.stream().map(row -> new Course(row.id(), row.name(), row.revision(), row.createdAt(), row.updatedAt(),
                stops.getOrDefault(row.id(), List.of()), counts.getOrDefault(row.id(), 0L),row.dayItinerary())).toList();
    }
    @Override public Optional<UUID> scheduleParent(UUID owner, UUID id) {
        return call(() -> jdbc.sql("select course_id from pinpop.user_place_course_schedules where user_id=:owner and id=:id")
            .param("owner", owner).param("id", id).query(UUID.class).optional());
    }
    @Override public Optional<Schedule> schedule(UUID owner, UUID id, boolean lock) {
        return call(() -> jdbc.sql("select s.*,to_jsonb(s)->>'timetable' day_timetable from pinpop.user_place_course_schedules s where s.user_id=:owner and s.id=:id"
                + (lock ? " for update of s" : ""))
            .param("owner", owner).param("id", id).query(JdbcCourseStore::scheduleRow).optional());
    }
    @Override public List<Schedule> schedules(UUID owner, LocalDate date, int count, Anchor anchor) {
        return call(() -> {
            String after = anchor == null ? "" : anchor.time() == null ? " and s.start_time is null and s.id>:id"
                    : " and (s.start_time>:time or (s.start_time=:time and s.id>:id) or s.start_time is null)";
            var query = jdbc.sql("select s.*,to_jsonb(s)->>'timetable' day_timetable from pinpop.user_place_course_schedules s where s.user_id=:owner and s.planned_for_date=:date"
                    + after + " order by s.start_time asc nulls last,s.id asc limit :limit")
                .param("owner", owner).param("date", date).param("limit", count);
            if (anchor != null) {
                query = query.param("id", anchor.id());
                if (anchor.time() != null) query = query.param("time", anchor.time());
            }
            return query.query(JdbcCourseStore::scheduleRow).list();
        });
    }
    @Override public List<UUID> calendarCardIds(UUID owner,LocalDate start){
        return call(()->jdbc.sql("select distinct stops.card_id from pinpop.user_place_course_schedules schedules join pinpop.user_place_course_stops stops on stops.user_id=schedules.user_id and stops.course_id=schedules.course_id where schedules.user_id=:owner and schedules.planned_for_date between :start and :end order by stops.card_id").param("owner",owner).param("start",start).param("end",start.plusDays(6)).query(UUID.class).list());
    }
    @Override public List<Day> calendar(UUID owner, LocalDate start) {
        return call(() -> jdbc.sql("select planned_for_date,count(*) as total from pinpop.user_place_course_schedules where user_id=:owner and planned_for_date between :start and :end group by planned_for_date")
            .param("owner", owner).param("start", start).param("end", start.plusDays(6))
            .query((row, n) -> new Day(row.getObject("planned_for_date", LocalDate.class), row.getLong("total"))).list());
    }
    @Override public void createCourse(UUID owner, UUID id, String name, List<UUID> cards, Instant now) {
        call(() -> {
            one(jdbc.sql("insert into pinpop.user_place_courses(id,user_id,name,revision,created_at,updated_at) values(:id,:owner,:name,1,:now,:now)")
                .param("id", id).param("owner", owner).param("name", name).param("now", utc(now)).update());
            replace(owner, id, cards); return null;
        });
    }
    @Override public void updateCourse(UUID owner, UUID id, String name, List<UUID> cards, long revision, Instant now) {
        call(() -> {
            one(jdbc.sql("update pinpop.user_place_courses set name=:name,revision=:revision,updated_at=:now where user_id=:owner and id=:id")
                .param("owner", owner).param("id", id).param("name", name).param("revision", revision).param("now", utc(now)).update());
            jdbc.sql("delete from pinpop.user_place_course_stops where user_id=:owner and course_id=:id")
                .param("owner", owner).param("id", id).update();
            replace(owner, id, cards); return null;
        });
    }
    private void replace(UUID owner, UUID course, List<UUID> cards) {
        for (int ordinal = 0; ordinal < cards.size(); ordinal++) {
            one(jdbc.sql("insert into pinpop.user_place_course_stops(course_id,user_id,card_id,ordinal) values(:course,:owner,:card,:ordinal)")
                .param("course", course).param("owner", owner).param("card", cards.get(ordinal)).param("ordinal", ordinal).update());
        }
    }
    @Override public void deleteCourse(UUID owner, UUID id) {
        call(() -> { one(jdbc.sql("delete from pinpop.user_place_courses where user_id=:owner and id=:id")
                .param("owner", owner).param("id", id).update()); return null; });
    }
    @Override public void createSchedule(UUID owner, UUID id, UUID course, LocalDate date, LocalTime time, Instant now) {
        call(() -> { one(jdbc.sql("""
            insert into pinpop.user_place_course_schedules(id,user_id,course_id,planned_for_date,start_time,revision,created_at,updated_at)
            values(:id,:owner,:course,:date,:time,1,:now,:now)
            """).param("id", id).param("owner", owner).param("course", course).param("date", date)
            .param("time", time, Types.TIME).param("now", utc(now)).update()); return null; });
    }
    @Override public void updateSchedule(UUID owner, UUID id, LocalDate date, LocalTime time, long revision, Instant now) {
        call(() -> { one(jdbc.sql("update pinpop.user_place_course_schedules set planned_for_date=:date,start_time=:time,revision=:revision,updated_at=:now where user_id=:owner and id=:id")
                .param("owner", owner).param("id", id).param("date", date).param("time", time, Types.TIME)
                .param("revision", revision).param("now", utc(now)).update()); return null; });
    }
    @Override public void deleteSchedule(UUID owner, UUID id) {
        call(() -> { one(jdbc.sql("delete from pinpop.user_place_course_schedules where user_id=:owner and id=:id")
                .param("owner", owner).param("id", id).update()); return null; });
    }
    @Override public void record(UUID request, UUID owner, Receipt receipt, Instant now) {
        String kind = switch (receipt.action()) {
            case CREATE_COURSE, UPDATE_COURSE -> "COURSE_SAVED";
            case DELETE_COURSE -> "COURSE_DELETED";
            case CREATE_SCHEDULE, UPDATE_SCHEDULE -> "SCHEDULE_SAVED";
            case CREATE_DAY_ITINERARY, UPDATE_DAY_ITINERARY -> "DAY_ITINERARY_SAVED";
            case DELETE_SCHEDULE -> "SCHEDULE_DELETED";
        };
        int status = receipt.action() == Action.CREATE_COURSE || receipt.action() == Action.CREATE_SCHEDULE || receipt.action() == Action.CREATE_DAY_ITINERARY ? 201 : 200;
        call(() -> { one(jdbc.sql("""
            insert into pinpop.user_place_course_request_results
                (request_id,user_id,action,schema_version,result_kind,http_status,course_id,schedule_id,revision,deleted_schedule_count,recorded_at)
            values(:request,:owner,:action,:schema,:kind,:status,:course,:schedule,:revision,:count,:now)
            """).param("request", request).param("owner", owner).param("action", receipt.action().name())
            .param("schema",receipt.action()==Action.CREATE_DAY_ITINERARY||receipt.action()==Action.UPDATE_DAY_ITINERARY?"pinpop-day-itinerary-mutation.v1":"pinpop-saved-place-course-mutation.v1").param("kind", kind).param("status", status).param("course", receipt.courseId())
            .param("schedule", receipt.scheduleId(), Types.OTHER).param("revision", receipt.revision(), Types.BIGINT)
            .param("count", receipt.deletedCount(), Types.BIGINT).param("now", utc(now)).update()); return null; });
    }
    private static Course courseRow(ResultSet row, int n) throws SQLException {
        return new Course(row.getObject("id", UUID.class), row.getString("name"), row.getLong("revision"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(), row.getObject("updated_at", OffsetDateTime.class).toInstant(), List.of(), 0,"DAY_ITINERARY".equals(row.getString("day_usage_kind")));
    }
    private static Schedule scheduleRow(ResultSet row, int n) throws SQLException {
        return new Schedule(row.getObject("id", UUID.class), row.getObject("course_id", UUID.class),
                row.getObject("planned_for_date", LocalDate.class), row.getObject("start_time", LocalTime.class), row.getLong("revision"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(), row.getObject("updated_at", OffsetDateTime.class).toInstant(),readTimetable(row.getString("day_timetable")));
    }
    @Override public void markDayCourse(UUID owner, UUID course) {
        call(() -> { one(jdbc.sql("update pinpop.user_place_courses set usage_kind='DAY_ITINERARY' where user_id=:owner and id=:id")
                .param("owner",owner).param("id",course).update()); return null; });
    }
    @Override public void saveTimetable(UUID owner, UUID schedule, DayTimetable timetable) {
        var stops = timetable.stops().stream().map(stop -> java.util.Map.of("cardId",stop.cardId().toString(),
                "arrivalTime",stop.arrivalTime().toString(),"stayMinutes",stop.stayMinutes(),"travelMinutesToNext",stop.travelMinutesToNext())).toList();
        String json = JSON.writeValueAsString(java.util.Map.of("version",1,"stops",stops));
        call(() -> { one(jdbc.sql("update pinpop.user_place_course_schedules set timetable=cast(:json as jsonb) where user_id=:owner and id=:id")
                .param("owner",owner).param("id",schedule).param("json",json).update()); return null; });
    }
    private static DayTimetable readTimetable(String value) {
        if (value == null) return null;
        var json = JSON.readTree(value);
        if (json.get("version").intValue() != 1) throw new IllegalStateException("unsupported timetable");
        var stops = new ArrayList<DayTimetable.Stop>();
        for (var stop : json.get("stops")) stops.add(new DayTimetable.Stop(
                UUID.fromString(stop.get("cardId").stringValue()),LocalTime.parse(stop.get("arrivalTime").stringValue()),
                stop.get("stayMinutes").intValue(),stop.get("travelMinutesToNext").intValue()));
        return new DayTimetable(stops);
    }
    private static OffsetDateTime utc(Instant value) { return value.atOffset(ZoneOffset.UTC); }
    private static void one(int count) { if (count != 1) throw new IllegalStateException("course write identity mismatch"); }
    private static <T> T call(java.util.function.Supplier<T> operation) {
        try { return operation.get(); } catch (RuntimeException failure) { throw CourseDatabaseFailures.translate(failure); }
    }
}
