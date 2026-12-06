package com.pinpop.savedplacecourse.api;

import com.pinpop.savedplacecourse.application.port.in.CourseCommands.SourceContract;
import com.pinpop.savedplacecourse.application.port.in.HttpOutcome;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.QueryKind;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.Action;
import com.pinpop.savedplacecourse.application.port.in.CourseResult;
import org.springframework.http.ResponseEntity;

/** Exact bounded JSON and sanitized five-field problems; hydrated values never receive ETags. */
final class CourseHttpResponses {
    private static final String ZONE = "Asia/Seoul";
    private CourseHttpResponses() { }
    static ResponseEntity<byte[]> success(CourseResult result, UUID owner) {return success(result,owner,null,null,SourceContract.LEGACY);}
    private static ResponseEntity<byte[]> success(CourseResult result,UUID owner,UUID epoch,String contract,SourceContract selector){
        if(result instanceof CourseResult.Neutral neutral)return success(neutral.result(),owner,java.util.Objects.requireNonNull(neutral.dataEpoch()),neutral.placeContract(),neutral.sourceContract());
        boolean tiktok = selector.includesTikTok();
        Object body;
        boolean dayResult = result instanceof CourseResult.DayScheduleFound || result instanceof CourseResult.Receipt r && (r.action()==Action.CREATE_DAY_ITINERARY||r.action()==Action.UPDATE_DAY_ITINERARY);
        int status = 200, cap = 4 * 1024 * 1024;
        if (result instanceof CourseResult.Receipt receipt) {
            var value = object("courseId", receipt.courseId().toString());
            switch (receipt.action()) {
                case CREATE_COURSE, UPDATE_COURSE -> value.put("revision", receipt.revision());
                case DELETE_COURSE -> value.put("deletedScheduleCount", receipt.deletedScheduleCount());
                case CREATE_SCHEDULE, UPDATE_SCHEDULE, CREATE_DAY_ITINERARY, UPDATE_DAY_ITINERARY -> { value.put("scheduleId", receipt.scheduleId().toString()); value.put("revision", receipt.revision()); }
                case DELETE_SCHEDULE -> value.put("scheduleId", receipt.scheduleId().toString());
            }
            body = object("schemaVersion","pinpop-saved-place-course-mutation.v1","action",receipt.action().name(),"result",value);
            if(dayResult)body=object("schemaVersion","pinpop-day-itinerary-mutation.v1","dataEpoch",epoch,"action",receipt.action().name(),"result",value);
            status = receipt.action().name().startsWith("CREATE_") ? 201 : 200; cap = 4096;
        } else if (result instanceof CourseResult.DayScheduleFound found) {
            body=object("schemaVersion","pinpop-day-itinerary-detail.v1","kind",found.kind(),"schedule",version(schedule(found.schedule(),epoch,false),contract,false),"timetable",timetable(found.timetable()));
        } else if (result instanceof CourseResult.CourseFound found) body = course(found.course(),epoch,tiktok);
        else if (result instanceof CourseResult.ScheduleFound found) body = schedule(found.schedule(),epoch,tiktok);
        else if (result instanceof CourseResult.Courses page) {
            body = object("schemaVersion","pinpop-saved-place-courses.v1","items",page.items().stream().map(row -> previewStops(withSource(object(
                "courseId",row.courseId().toString(),"name",row.name(),"revision",row.revision(),"stopCount",row.stopCount(),
                "hasRemovedStops",row.hasRemovedStops(),"linkedScheduleCount",row.linkedScheduleCount(),
                "representativeThumbnail",thumbnail(row.representativeThumbnail()),"updatedAt",CourseCursorCodec.AUDIT.format(row.updatedAt())), tiktok, "representativeSource", row.representativeSource()), row)).toList(),
                "page",object("limit",page.limit(),"nextCursor",CourseCursorCodec.encode(QueryKind.COURSES,owner,null,page.limit(),page.nextAnchor(),epoch,contract,selector)));
        } else if (result instanceof CourseResult.Schedules page) {
            body = object("schemaVersion","pinpop-saved-place-schedules.v1","plannedForDate",page.date().toString(),"timeZone",ZONE,
                "items",java.util.stream.IntStream.range(0,page.items().size()).mapToObj(index->scheduleKind(schedule(page.items().get(index),epoch,tiktok),
                        page.listPreview()?page.kinds().get(index):null)).toList(),"page",object("limit",page.limit(),
                "nextCursor",CourseCursorCodec.encode(QueryKind.SCHEDULES,owner,page.date(),page.limit(),page.nextAnchor(),epoch,contract,selector)));
        } else if (result instanceof CourseResult.Calendar calendar) {
            body = object("schemaVersion","pinpop-saved-place-schedule-calendar.v1","timeZone",ZONE,"weekStart",calendar.weekStart().toString(),
                "days",calendar.days().stream().map(day -> object("date",day.date().toString(),"scheduleCount",day.scheduleCount())).toList());
            cap = 4096;
        } else return problem(CourseProblemCode.COURSE_INTERNAL_ERROR);
        byte[] bytes = CourseJson.MAPPER.writeValueAsBytes(dayResult?body:epoch==null?body:version(tag(body,epoch),contract,tiktok));
        if (bytes.length > cap) return problem(CourseProblemCode.COURSE_INTERNAL_ERROR);
        var response = encoded(status,"application/json",bytes,HttpOutcome.Result.GOOD);
        if (!tiktok) return response;
        var headers = new org.springframework.http.HttpHeaders();
        headers.putAll(response.getHeaders());
        headers.set(SourceContract.HEADER, selector.wire());
        if (result instanceof CourseResult.Courses courses && courses.listPreview() || result instanceof CourseResult.Schedules schedules && schedules.listPreview())
            headers.set(CourseRequestDecoder.LIST_PROJECTION, CourseRequestDecoder.LIST_PREVIEW);
        return HttpOutcomeResponse.of(new ResponseEntity<>(bytes,headers,response.getStatusCode()),HttpOutcome.Result.GOOD);
    }
    static ResponseEntity<byte[]> problem(CourseProblemCode code) {
        return encoded(code.status(),"application/problem+json",CourseJson.MAPPER.writeValueAsBytes(object(
            "type","https://pinpop.example/problems/saved-place-course","title","Saved place course request failed",
            "status",code.status(),"code",code.name(),"retryable",code.retryable())),
            code.status() >= 500 ? HttpOutcome.Result.BAD : HttpOutcome.Result.EXCLUDED);
    }
    private static Map<String,Object> course(CourseResult.Course course,UUID epoch,boolean tiktok) {
        return tag(object("schemaVersion","pinpop-saved-place-course.v1","courseId",course.courseId().toString(),"name",course.name(),
            "revision",course.revision(),"stops",course.stops().stream().map(stop -> object("ordinal",stop.ordinal(),
            "cardId",stop.cardId().toString(),"availability",stop.availability(),"place",place(stop.place(),epoch,tiktok))).toList(),
            "linkedScheduleCount",course.linkedScheduleCount(),"canSchedule",course.canSchedule(),
            "createdAt",CourseCursorCodec.AUDIT.format(course.createdAt()),"updatedAt",CourseCursorCodec.AUDIT.format(course.updatedAt())),epoch);
    }
    private static Map<String,Object> schedule(CourseResult.Schedule schedule,UUID epoch,boolean tiktok) {
        return tag(object("schemaVersion","pinpop-saved-place-schedule.v1","scheduleId",schedule.scheduleId().toString(),"revision",schedule.revision(),
            "plannedForDate",schedule.plannedForDate().toString(),"startTime",time(schedule.startTime()),"timeZone",ZONE,
            "course",course(schedule.course(),epoch,tiktok),"createdAt",CourseCursorCodec.AUDIT.format(schedule.createdAt()),
            "updatedAt",CourseCursorCodec.AUDIT.format(schedule.updatedAt())),epoch);
    }
    private static Object place(CourseResult.Place place,UUID epoch,boolean tiktok) {
        if (place == null) return null;
        if(epoch!=null&&place.neutral()!=null){if(!epoch.equals(place.neutral().dataEpoch()))throw new IllegalStateException("course place epoch mismatch");return withSource(neutralPlace(place.neutral()),tiktok,"primarySource",place.primarySource());}
        if(epoch!=null&&!"USER_CONFIRMED".equals(place.address().kind())||epoch==null&&"NAVER".equals(place.address().kind()))throw new IllegalStateException("course place contract mismatch");
        var address = object("kind",place.address().kind(),"displayLabel",place.address().displayLabel());
        if (place.address().kind().equals("KAKAO")) { address.put("road",place.address().road()); address.put("lot",place.address().lot()); }
        var value=object("displayName",place.displayName(),"address",address,"category",object(
            "displayLabel",place.category().displayLabel(),"name",place.category().name(),"groupCode",place.category().groupCode(),
            "groupName",place.category().groupName()),"thumbnail",thumbnail(place.thumbnail()));
        if(epoch!=null){value.put("origin","USER_CONFIRMED");value.put("providerCategoryRaw",null);value.put("libraryCategory","OTHER");value.put("displayCategoryLabel","기타");}return withSource(value,tiktok,"primarySource",place.primarySource());
    }
    private static Map<String,Object> tag(Object body,UUID epoch){
        if(!(body instanceof Map<?,?> raw))throw new IllegalStateException("course wrapper invalid");
        var value=new LinkedHashMap<String,Object>();if(epoch!=null){value.put("schemaVersion","saved-place-course.neutral.v1");value.put("dataEpoch",epoch.toString());}
        raw.forEach((key,item)->{if(!(key instanceof String name))throw new IllegalStateException("course wrapper invalid");if(epoch==null||!name.equals("schemaVersion")&&!name.equals("dataEpoch"))value.put(name,item);});return value;
    }
    private static Map<String,Object> neutralPlace(CourseResult.NeutralPlace p){return object(
        "cardId",p.cardId(),"placeId",p.placeId(),"identityScheme",p.identityScheme(),"dataEpoch",p.dataEpoch(),"origin",p.origin(),"identityStatus",p.identityStatus(),"rewardGroupId",p.rewardGroupId(),"visitAvailability",p.visitAvailability(),
        "name",p.name(),"roadAddress",p.roadAddress(),"lotAddress",p.lotAddress(),"providerCategoryRaw",p.providerCategoryRaw(),"category",object("name",p.category().name(),"groupCode",null,"groupName",null),
        "libraryCategory",p.libraryCategory(),"displayCategoryLabel",p.displayCategoryLabel(),"categoryPolicyVersion",p.categoryPolicyVersion(),"location",p.location()==null?null:object("longitude",p.location().longitude(),"latitude",p.location().latitude()),
        "coordinateKind",p.coordinateKind(),"mapAction",object("provider",p.mapAction().provider(),"mode",p.mapAction().mode(),"url",p.mapAction().url(),"provenance",p.mapAction().provenance()),"revision",p.revision(),"thumbnail",thumbnail(p.thumbnail()));}
    private static Map<String,Object> withSource(Map<String,Object> value, boolean tiktok, String name, CourseResult.Source source) {
        if (tiktok) value.put(name, source == null ? null : object("platform", source.platform(), "url", source.url()));
        return value;
    }
    private static Object version(Object value,String contract,boolean tiktok){
        if(value instanceof Map<?,?> map){var copy=new LinkedHashMap<String,Object>();map.forEach((key,item)->{String name=(String)key;if("neutral-v1".equals(contract)&&name.equals("identityScheme"))return;copy.put(name,name.equals("schemaVersion")&&"neutral-v2".equals(contract)&&"saved-place-course.neutral.v1".equals(item)?(tiktok?"saved-place-course.tiktok.v1":"saved-place-course.neutral.v2"):version(item,contract,tiktok));});return copy;}
        if(value instanceof java.util.List<?> list)return list.stream().map(item->version(item,contract,tiktok)).toList();return value;
    }
    private static Map<String,Object> previewStops(Map<String,Object> value, CourseResult.CourseRow row) {
        if (row.previewStops() != null) value.put("previewStops", row.previewStops().stream().map(stop -> object(
                "ordinal",stop.ordinal(),"cardId",stop.cardId().toString(),"thumbnail",thumbnail(stop.thumbnail()))).toList());
        return value;
    }
    private static Map<String,Object> scheduleKind(Map<String,Object> value, CourseResult.ScheduleKind kind) {
        if (kind != null) { value.put("kind", kind.kind()); value.put("timetable", timetable(kind.timetable())); }
        return value;
    }
    private static Object timetable(com.pinpop.savedplacecourse.application.port.in.CourseCommands.Timetable value) {
        return value == null ? null : object("version",1,"stops",value.stops().stream().map(stop -> object(
                "cardId",stop.cardId(),"arrivalTime",time(stop.arrivalTime()),"stayMinutes",stop.stayMinutes(),"travelMinutesToNext",stop.travelMinutesToNext())).toList());
    }
    private static Object thumbnail(CourseResult.Thumbnail value) { return value == null ? null : object("kind","SOURCE_PREVIEW","url",value.url()); }
    static String time(LocalTime value) { return value == null ? null : String.format(Locale.ROOT,"%02d:%02d",value.getHour(),value.getMinute()); }
    private static Map<String,Object> object(Object... pairs) {
        Map<String,Object> result = new LinkedHashMap<>();
        for (int i=0;i<pairs.length;i+=2) result.put((String)pairs[i],pairs[i+1]);
        return result;
    }
    private static ResponseEntity<byte[]> encoded(int status,String type,byte[] bytes,HttpOutcome.Result outcome) {
        return HttpOutcomeResponse.of(ResponseEntity.status(status).header("Content-Type",type).header("Cache-Control","private, no-store, max-age=0")
            .header("Pragma","no-cache").header("X-Content-Type-Options","nosniff").body(bytes), outcome);
    }
}
