package com.pinpop.savedplacecourse.api;

import com.pinpop.savedplacecourse.application.port.in.CourseCommands.SourceContract;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.Action;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.QueryKind;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.JsonNode;

/** Runs only after Auth and, when disabled, is never invoked by the route shell. */
final class CourseRequestDecoder {
    static final int BODY_CAP = 4096;
    private static final String COURSES = "/api/v1/saved-place-courses", SCHEDULES = "/api/v1/saved-place-schedules";
    static final String LIST_PROJECTION = "X-PinPop-Course-List-Projection", LIST_PREVIEW = "list-preview-v1";
    private static final String KEY = "Idempotency-Key", REV = "X-PinPop-Expected-Revision", COUNT = "X-PinPop-Expected-Linked-Schedule-Count";
    private CourseRequestDecoder() { }
    static CourseCommands.Mutation mutation(HttpServletRequest request, Action action, String target, UUID owner) {return mutation(request,action,target,owner,null);}
    static CourseCommands.Mutation mutation(HttpServletRequest request,Action action,String target,UUID owner,UUID epoch){return mutation(request,action,target,owner,epoch,epoch==null?null:"neutral-v1");}
    static CourseCommands.Mutation mutation(HttpServletRequest request,Action action,String target,UUID owner,UUID epoch,String contract){
        boolean create = action.name().startsWith("CREATE_"), course = action.name().endsWith("_COURSE");
        String method = create ? "POST" : action.name().startsWith("UPDATE_") ? "PUT" : "DELETE";
        route(request, (course ? COURSES : SCHEDULES) + (create ? "" : "/" + target), method);
        if (request.getQueryString() != null) reject();
        UUID targetId = create ? null : uuid(target, false);
        for (String header : List.of(KEY, REV, COUNT, "If-Match")) {
            List<String> values = headers(request, header);
            boolean allowed = !header.equals("If-Match") && (header.equals(KEY) || !create && header.equals(REV)
                    || action == Action.DELETE_COURSE && header.equals(COUNT));
            if (!allowed && !values.isEmpty() || values.size() > 1
                    || values.size() == 1 && (values.getFirst().isEmpty() || !values.getFirst().equals(values.getFirst().trim()) || values.getFirst().contains(","))) reject();
        }
        UUID key = uuid(single(request, KEY, false), true);
        Long revision = create ? null : decimal(single(request, REV, true), 1);
        Long count = action == Action.DELETE_COURSE ? decimal(single(request, COUNT, true), 0) : null;
        if (method.equals("DELETE")) {
            noBody(request);
            return new CourseCommands.Mutation(owner, action, key, targetId, revision, count, null, List.of(), null, null,epoch,contract);
        }
        JsonNode body = body(request);
        String name = null;
        List<UUID> cards = List.of();
        LocalDate date = null; LocalTime time = null;
        if (course) {
            exact(body, "name", "cardIds");
            name = string(body.get("name"));
            JsonNode array = body.get("cardIds");
            if (!array.isArray() || array.size() < 1 || array.size() > 10) reject();
            List<UUID> ids = new ArrayList<>();
            for (JsonNode id : array) ids.add(uuid(string(id), false));
            cards = ids;
        } else {
            exactOptional(body, create ? Set.of("courseId", "expectedCourseRevision", "plannedForDate") : Set.of("plannedForDate"), Set.of("startTime"));
            if (create) {
                targetId = uuid(string(body.get("courseId")), false);
                revision = number(body.get("expectedCourseRevision"), 1);
            }
            date = date(string(body.get("plannedForDate")));
            time = body.has("startTime") ? time(body.get("startTime")) : null;
        }
        try { return new CourseCommands.Mutation(owner, action, key, targetId, revision, count, name, cards, date, time,epoch,contract); }
        catch (IllegalArgumentException failure) { throw new Rejected(CourseProblemCode.COURSE_REQUEST_INVALID); }
    }
    static CourseCommands.Query query(HttpServletRequest request, QueryKind kind, String resource, UUID owner) {return query(request,kind,resource,owner,null);}
    static CourseCommands.Query query(HttpServletRequest request,QueryKind kind,String resource,UUID owner,UUID epoch){return query(request,kind,resource,owner,epoch,epoch==null?null:"neutral-v1");}
    static CourseCommands.Query query(HttpServletRequest request,QueryKind kind,String resource,UUID owner,UUID epoch,String contract){
        String path = switch (kind) {
            case COURSES -> COURSES; case COURSE -> COURSES + "/" + resource;
            case SCHEDULES -> SCHEDULES; case SCHEDULE, DAY_SCHEDULE -> SCHEDULES + "/" + resource;
            case CALENDAR -> SCHEDULES + "/calendar";
        };
        route(request, path, "GET");
        for (String header : List.of(KEY, REV, COUNT, "If-Match")) if (!headers(request, header).isEmpty()) reject();
        noBody(request);
        boolean collection = kind == QueryKind.COURSES || kind == QueryKind.SCHEDULES;
        if (!collection && kind != QueryKind.CALENDAR && kind != QueryKind.DAY_SCHEDULE && request.getQueryString() != null) reject();
        Map<String,String> query = rawQuery(request.getQueryString());
        Set<String> allowed = switch (kind) {
            case COURSES -> Set.of("cursor", "limit");
            case SCHEDULES -> Set.of("plannedForDate", "cursor", "limit");
            case CALENDAR -> Set.of("weekStart"); case DAY_SCHEDULE -> Set.of("projection"); default -> Set.of();
        };
        if (!allowed.containsAll(query.keySet())) reject();
        if (kind == QueryKind.DAY_SCHEDULE && !"day-itinerary-v1".equals(query.get("projection"))) reject();
        long requestedLimit = collection && query.containsKey("limit") ? decimal(query.get("limit"), 1) : 20;
        if (requestedLimit > 50) reject();
        int limit = (int) requestedLimit;
        LocalDate date = kind == QueryKind.SCHEDULES ? date(required(query,"plannedForDate"))
                : kind == QueryKind.CALENDAR ? date(required(query,"weekStart")) : null;
        UUID id = kind == QueryKind.COURSE || kind == QueryKind.SCHEDULE || kind == QueryKind.DAY_SCHEDULE ? uuid(resource,false) : null;
        var sourceHeaders = headers(request, "X-PinPop-Source-Contract");
        var selector = SourceContract.LEGACY;
        if (!sourceHeaders.isEmpty()) {
            if (sourceHeaders.equals(List.of(SourceContract.TIKTOK_V1.wire()))) selector = SourceContract.TIKTOK_V1;
            else if (sourceHeaders.equals(List.of(SourceContract.SOCIAL_V2.wire()))) selector = SourceContract.SOCIAL_V2;
            else reject();
        }
        boolean tiktok = selector.includesTikTok();
        // A malformed or misplaced list projection is a request error before any contract negotiation.
        var projectionHeaders = headers(request, LIST_PROJECTION);
        boolean listPreview = !projectionHeaders.isEmpty();
        if (listPreview && (!collection || !projectionHeaders.equals(List.of(LIST_PREVIEW)))) reject();
        if (tiktok && !"neutral-v2".equals(contract)) throw new Rejected(CourseProblemCode.PLACE_CONTRACT_REQUIRED);
        if (listPreview && !tiktok) throw new Rejected(CourseProblemCode.PLACE_CONTRACT_REQUIRED);
        if (kind == QueryKind.CALENDAR || kind == QueryKind.DAY_SCHEDULE) selector = SourceContract.LEGACY;
        var anchor = collection && query.containsKey("cursor") ? CourseCursorCodec.decode(query.get("cursor"), kind, owner, date, limit,epoch,contract,selector) : null;
        try { return new CourseCommands.Query(owner, kind, id, date, limit, anchor,epoch,contract,selector,listPreview); }
        catch (IllegalArgumentException failure) { throw new Rejected(CourseProblemCode.COURSE_REQUEST_INVALID); }
    }
    static CourseCommands.DayMutation dayMutation(HttpServletRequest request,Action action,String target,UUID owner,UUID epoch,String contract) {
        boolean create = action == Action.CREATE_DAY_ITINERARY;
        route(request,"/api/v1/day-itineraries"+(create?"":"/"+target),create?"POST":"PUT");
        if (request.getQueryString()!=null) reject();
        for (String header : List.of(KEY,REV,COUNT,"If-Match")) {
            var values = headers(request,header);
            if (values.size()>1 || (header.equals(COUNT)||header.equals("If-Match")||create&&header.equals(REV))&&!values.isEmpty()) reject();
        }
        UUID key = uuid(single(request,KEY,false),true);
        Long revision = create?null:decimal(single(request,REV,true),1);
        var json = body(request,8192); exact(json,"name","plannedForDate","stops");
        var array = json.get("stops");
        if (!array.isArray()||array.size()<1||array.size()>10) reject();
        var stops = new ArrayList<CourseCommands.TimedStop>();
        for (var stop : array) {
            exact(stop,"cardId","arrivalTime","stayMinutes","travelMinutesToNext");
            stops.add(new CourseCommands.TimedStop(uuid(string(stop.get("cardId")),false),
                    time(stop.get("arrivalTime")),minutes(stop.get("stayMinutes"),1),minutes(stop.get("travelMinutesToNext"),0)));
        }
        try { return new CourseCommands.DayMutation(owner,action,key,create?null:uuid(target,false),revision,
                string(json.get("name")),date(string(json.get("plannedForDate"))),new CourseCommands.Timetable(stops),epoch,contract); }
        catch (IllegalArgumentException failure) { throw new Rejected(CourseProblemCode.COURSE_REQUEST_INVALID); }
    }
    private static int minutes(JsonNode value, int minimum) {
        long result = number(value,minimum);
        if (result > 1440) reject();
        return (int)result;
    }
    static boolean neutral(HttpServletRequest request){return placeContract(request)!=null;}
    static String placeContract(HttpServletRequest request){
        var values=Collections.list(request.getHeaders("X-PinPop-Place-Contract"));
        if(values.isEmpty())return null;
        for(String value:values)if(value==null||value.isEmpty()||!value.matches("[A-Za-z0-9-]+(?:[ \t]*,[ \t]*[A-Za-z0-9-]+)*"))reject();
        if(values.size()!=1||!Set.of("neutral-v1","neutral-v2").contains(values.getFirst()))throw new com.pinpop.savedplacecourse.application.port.in.SavedPlaceCourseUseCase.PlaceAccessFailure(com.pinpop.savedplacecourse.application.port.in.CourseResult.Reason.PLACE_CONTRACT_REQUIRED);
        return values.getFirst();
    }
    private static void route(HttpServletRequest request, String path, String method) {
        if (!path.equals(request.getRequestURI()) || !method.equals(request.getMethod())) reject();
    }
    private static void noBody(HttpServletRequest request) {
        if (!headers(request,"Content-Type").isEmpty() || !headers(request,"Content-Encoding").isEmpty() || request.getContentLengthLong() > 0) reject();
        try { if (request.getInputStream().read() != -1) reject(); }
        catch (IOException failure) { reject(); }
    }
    private static JsonNode body(HttpServletRequest request) { return body(request,BODY_CAP); }
    private static JsonNode body(HttpServletRequest request,int cap) {
        List<String> types = headers(request, "Content-Type");
        if (types.size() != 1 || !types.getFirst().matches("(?i)application/json(?:;charset=utf-8)?")
                || !headers(request,"Content-Encoding").isEmpty()) throw new Rejected(CourseProblemCode.COURSE_UNSUPPORTED_MEDIA_TYPE);
        if (request.getContentLengthLong() > cap) throw new Rejected(CourseProblemCode.COURSE_REQUEST_TOO_LARGE);
        try {
            byte[] bytes = request.getInputStream().readNBytes(cap + 1);
            if (bytes.length > cap) throw new Rejected(CourseProblemCode.COURSE_REQUEST_TOO_LARGE);
            JsonNode result = CourseJson.read(bytes);
            if (!result.isObject()) reject();
            return result;
        } catch (Rejected failure) { throw failure; }
        catch (RuntimeException | IOException failure) { throw new Rejected(CourseProblemCode.COURSE_REQUEST_INVALID); }
    }
    static void exact(JsonNode node, String... fields) { exactOptional(node, Set.of(fields), Set.of()); }
    private static void exactOptional(JsonNode node, Set<String> required, Set<String> optional) {
        if (node == null || !node.isObject()) reject();
        for (String field : required) if (!node.has(field)) reject();
        for (var entry : node.properties()) if (!required.contains(entry.getKey()) && !optional.contains(entry.getKey())) reject();
    }
    static String string(JsonNode node) { if (node == null || !node.isString()) reject(); return node.stringValue(); }
    static UUID uuid(String value, boolean v4) {
        if (value == null || !value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) reject();
        UUID id = UUID.fromString(value);
        if (v4 && (id.version()!=4 || id.variant()!=2)) reject();
        return id;
    }
    static long number(JsonNode node, long minimum) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToLong()) reject();
        long value = node.longValue();
        if (value < minimum || value > CourseCommands.MAX_INTEGER) reject();
        return value;
    }
    private static long decimal(String value, long minimum) {
        if (value == null || !value.matches("0|[1-9][0-9]*") || value.length()>16) reject();
        try { long parsed = Long.parseLong(value); if (parsed < minimum || parsed > CourseCommands.MAX_INTEGER) reject(); return parsed; }
        catch (NumberFormatException failure) { throw new Rejected(CourseProblemCode.COURSE_REQUEST_INVALID); }
    }
    static LocalDate date(String raw) {
        try {
            if (raw == null || !raw.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new IllegalArgumentException();
            LocalDate value = LocalDate.parse(raw);
            if (!CourseCommands.validDate(value)) throw new IllegalArgumentException();
            return value;
        } catch (RuntimeException failure) { throw new Rejected(CourseProblemCode.COURSE_REQUEST_INVALID); }
    }
    static LocalTime time(JsonNode node) {
        if (node != null && node.isNull()) return null;
        String raw = string(node);
        if (!raw.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) reject();
        return LocalTime.parse(raw);
    }
    private static List<String> headers(HttpServletRequest request, String name) {
        var values = request.getHeaders(name); return values == null ? List.of() : Collections.list(values);
    }
    private static String single(HttpServletRequest request, String name, boolean precondition) {
        var values = headers(request,name);
        if (values.isEmpty() && precondition) throw new Rejected(CourseProblemCode.COURSE_PRECONDITION_REQUIRED);
        if (values.size()!=1) reject();
        return values.getFirst();
    }
    private static Map<String,String> rawQuery(String raw) {
        Map<String,String> result = new HashMap<>();
        if (raw == null || raw.isEmpty()) return result;
        if (raw.getBytes(StandardCharsets.UTF_8).length>2048) reject();
        for (String pair : raw.split("&",-1)) {
            int equal = pair.indexOf('='); if (equal<=0) reject();
            String key = percent(pair.substring(0,equal)), value = percent(pair.substring(equal+1));
            if (key.isEmpty() || value.isEmpty() || result.put(key,value)!=null) reject();
        }
        return result;
    }
    private static String percent(String raw) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i=0;i<raw.length();) {
            char ch = raw.charAt(i++);
            if (ch=='%') {
                if (i+1>=raw.length()) reject();
                int a=hex(raw.charAt(i++)),b=hex(raw.charAt(i++));
                if (a<0 || b<0) reject(); bytes.write(a*16+b);
            } else if (ch=='+') bytes.write(' ');
            else {
                if (Character.isSurrogate(ch)) {
                    if (!Character.isHighSurrogate(ch) || i>=raw.length() || !Character.isLowSurrogate(raw.charAt(i))) reject();
                    bytes.writeBytes((""+ch+raw.charAt(i++)).getBytes(StandardCharsets.UTF_8));
                } else bytes.writeBytes(String.valueOf(ch).getBytes(StandardCharsets.UTF_8));
            }
        }
        try { return CourseJson.utf8(bytes.toByteArray()); }
        catch (RuntimeException failure) { throw new Rejected(CourseProblemCode.COURSE_REQUEST_INVALID); }
    }
    private static int hex(char ch) {
        if (ch >= '0' && ch <= '9') return ch - '0';
        if (ch >= 'a' && ch <= 'f') return ch - 'a' + 10;
        if (ch >= 'A' && ch <= 'F') return ch - 'A' + 10;
        return -1;
    }
    private static String required(Map<String,String> map, String key) { String value=map.get(key); if (value==null) reject(); return value; }
    private static void reject() { throw new Rejected(CourseProblemCode.COURSE_REQUEST_INVALID); }
    static final class Rejected extends RuntimeException {
        final CourseProblemCode code;
        Rejected(CourseProblemCode code) { super("course carrier rejected"); this.code=code; }
    }
}
