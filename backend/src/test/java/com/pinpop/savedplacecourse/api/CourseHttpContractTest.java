package com.pinpop.savedplacecourse.api;

import static org.assertj.core.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.Action;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.QueryKind;
import com.pinpop.savedplacecourse.application.port.in.CourseResult;
import com.pinpop.savedplacecourse.domain.CourseDigests;
import com.pinpop.savedplacecourse.domain.CourseRecords;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.JsonNode;

class CourseHttpContractTest {
    static final UUID OWNER=UUID.fromString("10000000-0000-4000-8000-000000000001");
    static final String KEY="40000000-0000-4000-8000-000000000001";
    @Test void neutralCursorAndFingerprintBindTheExplicitVersionWithoutChangingLegacyBytes() {
        UUID epoch=UUID.randomUUID();var anchor=new CourseCommands.Anchor(UUID.randomUUID(),Instant.parse("2026-10-01T00:00:00Z"),null);
        String old=CourseCursorCodec.encode(QueryKind.COURSES,OWNER,null,20,anchor,epoch);
        assertThat(old).isEqualTo(CourseCursorCodec.encode(QueryKind.COURSES,OWNER,null,20,anchor,epoch,"neutral-v1"));
        String current=CourseCursorCodec.encode(QueryKind.COURSES,OWNER,null,20,anchor,epoch,"neutral-v2");
        var payload=CourseJson.read(java.util.Base64.getUrlDecoder().decode(current));assertThat(payload.path("v").intValue()).isEqualTo(3);assertThat(payload.path("placeContract").asString()).isEqualTo("neutral-v2");
        assertThat(CourseCursorCodec.decode(current,QueryKind.COURSES,OWNER,null,20,epoch,"neutral-v2")).isEqualTo(anchor);
        assertThatThrownBy(()->CourseCursorCodec.decode(current,QueryKind.COURSES,OWNER,null,20,epoch,"neutral-v1")).isInstanceOf(CourseRequestDecoder.Rejected.class);
        assertThatThrownBy(()->CourseCursorCodec.decode(old,QueryKind.COURSES,OWNER,null,20,epoch,"neutral-v2")).isInstanceOf(CourseRequestDecoder.Rejected.class);
        assertThatThrownBy(()->CourseCursorCodec.decode(current,QueryKind.COURSES,OWNER,null,20,UUID.randomUUID(),"neutral-v2")).isInstanceOf(CourseRequestDecoder.Rejected.class);
        var one=new CourseRecords.Mutation(OWNER,CourseRecords.Action.CREATE_COURSE,UUID.fromString(KEY),null,null,null,"코스",List.of(OWNER),null,null,epoch,"neutral-v1");
        var two=new CourseRecords.Mutation(OWNER,one.action(),one.key(),null,null,null,one.name(),one.cards(),null,null,epoch,"neutral-v2");
        assertThat(CourseDigests.request(one)).isNotEqualTo(CourseDigests.request(two));assertThat(CourseDigests.canonical(two)).contains("pinpop-course-request.neutral.v2");
    }
    static Stream<JsonNode> mutations() { List<JsonNode> cases=new ArrayList<>(); goldens().get("mutations").forEach(cases::add);return cases.stream(); }
    @ParameterizedTest @MethodSource("mutations")
    void sixActionHttpParserAndDigestMatchMergedSharedGolden(JsonNode golden) {
        JsonNode input=golden.get("input"),meta=input.get("metadata"),body=input.get("body");
        Action action=Action.valueOf(input.get("action").stringValue());
        boolean create=action.name().startsWith("CREATE_"),course=action.name().endsWith("_COURSE");
        String id=create ? null : input.get("targetId").stringValue();
        String path="/api/v1/saved-place-"+(course?"courses":"schedules")+(create?"":"/"+id);
        var request=new MockHttpServletRequest(create?"POST":action.name().startsWith("UPDATE_")?"PUT":"DELETE",path);
        request.addHeader("Idempotency-Key",meta.get("key").stringValue());
        if (!meta.get("expectedRevision").isNull()) request.addHeader("X-PinPop-Expected-Revision",meta.get("expectedRevision").asText());
        if (!meta.get("expectedLinkedScheduleCount").isNull()) request.addHeader("X-PinPop-Expected-Linked-Schedule-Count",meta.get("expectedLinkedScheduleCount").asText());
        if (!body.isNull()) { request.addHeader("Content-Type","application/json");request.setContent(CourseJson.MAPPER.writeValueAsBytes(body)); }
        var parsed=CourseRequestDecoder.mutation(request,action,id,OWNER);
        var domain=new CourseRecords.Mutation(parsed.ownerId(),CourseRecords.Action.valueOf(action.name()),parsed.key(),parsed.targetId(),
                parsed.expectedRevision(),parsed.expectedLinkedScheduleCount(),parsed.name(),parsed.cardIds(),parsed.plannedForDate(),parsed.startTime());
        assertThat(CourseDigests.canonical(domain)).isEqualTo(golden.get("canonicalJson").stringValue());
        assertThat(HexFormat.of().formatHex(CourseDigests.request(domain))).isEqualTo(golden.get("sha256").stringValue());
        JsonNode saved=golden.get("receipt").get("result");
        var receipt=new CourseResult.Receipt(action,UUID.fromString(saved.get("courseId").stringValue()),
                saved.has("scheduleId")?UUID.fromString(saved.get("scheduleId").stringValue()):null,
                saved.has("revision")?saved.get("revision").longValue():null,
                saved.has("deletedScheduleCount")?saved.get("deletedScheduleCount").longValue():null);
        var response=CourseHttpResponses.success(receipt,OWNER);
        assertThat(response.getStatusCode().value()).isEqualTo(golden.get("status").intValue());
        assertThat(CourseJson.read(response.getBody())).isEqualTo(golden.get("receipt"));
        assertThat(response.getHeaders().getFirst("Cache-Control")).isEqualTo("private, no-store, max-age=0");
        assertThat(response.getHeaders().getFirst("ETag")).isNull();
    }
    @Test void fixtureBytesAndHashBindingsMatchTheSharedOwner() throws Exception {
        for (String name:List.of("digest-golden-v1.json","contract-v1.json")) {
            try (var stream=getClass().getResourceAsStream("/savedplacecourse/"+name)) {
                assertThat(stream.readAllBytes()).isEqualTo(Files.readAllBytes(Path.of("..","frontend","packages","shared","src","saved-place-course","fixtures",name)));
            }
        }
        JsonNode key=goldens().get("keyDigest"),binding=goldens().get("ownerBinding");
        assertThat(HexFormat.of().formatHex(CourseDigests.key(UUID.fromString(KEY)))).isEqualTo(key.get("sha256").stringValue());
        assertThat(CourseCursorCodec.binding(OWNER)).isEqualTo(binding.get("sha256").stringValue());
    }
    @Test void cursorGoldenUsesCanonicalBytesAndBindsOwnerLimitKindAndDate() {
        for (JsonNode item:goldens().get("cursors")) {
            JsonNode payload=item.get("payload");
            QueryKind kind=QueryKind.valueOf(payload.get("kind").stringValue());
            LocalDate date=kind==QueryKind.SCHEDULES?LocalDate.parse(payload.get("plannedForDate").stringValue()):null;
            String encoded=item.get("encoded").stringValue();int limit=payload.get("limit").intValue();
            var anchor=CourseCursorCodec.decode(encoded,kind,OWNER,date,limit);
            assertThat(CourseCursorCodec.encode(kind,OWNER,date,limit,anchor)).isEqualTo(encoded);
            assertThatThrownBy(() -> CourseCursorCodec.decode(encoded,kind,UUID.randomUUID(),date,limit)).isInstanceOf(CourseRequestDecoder.Rejected.class);
            assertThatThrownBy(() -> CourseCursorCodec.decode(encoded,kind,OWNER,date,limit+1)).isInstanceOf(CourseRequestDecoder.Rejected.class);
            if (date!=null) assertThatThrownBy(() -> CourseCursorCodec.decode(encoded,kind,OWNER,date.plusDays(1),limit)).isInstanceOf(CourseRequestDecoder.Rejected.class);
        }
        for (JsonNode item:goldens().get("invalidCursors")) {
            String encoded=item.stringValue();
            assertThatThrownBy(() -> CourseCursorCodec.decode(encoded,QueryKind.COURSES,OWNER,null,20)).isInstanceOf(CourseRequestDecoder.Rejected.class);
        }
    }
    static Stream<String> invalidJson() { return Stream.of("{\"name\":\"a\",\"name\":\"b\",\"cardIds\":[]}",
        "{\"name\":\"a\",\"\\u006eame\":\"b\",\"cardIds\":[]}","{}{}","[]","null","{\"name\":\"a\",\"cardIds\":[],\"userId\":\"other\"}",
        "{\"name\":\"\\ud800\",\"cardIds\":[\"10000000-0000-4000-8000-000000000101\"]}"); }
    @ParameterizedTest @MethodSource("invalidJson") void hostileJsonCannotReachBusinessState(String body) { reject(create(body),Action.CREATE_COURSE,null,CourseProblemCode.COURSE_REQUEST_INVALID); }
    @Test void byteCapsEncodingMediaAndMetadataAreClosed() {
        var big=create(" ".repeat(4097));reject(big,Action.CREATE_COURSE,null,CourseProblemCode.COURSE_REQUEST_TOO_LARGE);
        var invalidUtf=create("{}");invalidUtf.setContent(new byte[]{(byte)0xc0,(byte)0xaf});reject(invalidUtf,Action.CREATE_COURSE,null,CourseProblemCode.COURSE_REQUEST_INVALID);
        var bom=create("\ufeff{}");reject(bom,Action.CREATE_COURSE,null,CourseProblemCode.COURSE_REQUEST_INVALID);
        var compressed=create("{}");compressed.addHeader("Content-Encoding","gzip");reject(compressed,Action.CREATE_COURSE,null,CourseProblemCode.COURSE_UNSUPPORTED_MEDIA_TYPE);
        for (String key:List.of(" "+KEY,KEY+" ",KEY+","+KEY,"ABCDEF00-0000-4000-8000-000000000001","bad")) {
            var request=create("{}");request.removeHeader("Idempotency-Key");request.addHeader("Idempotency-Key",key);
            reject(request,Action.CREATE_COURSE,null,CourseProblemCode.COURSE_REQUEST_INVALID);
        }
        var repeated=create("{}");repeated.addHeader("Idempotency-Key",KEY);reject(repeated,Action.CREATE_COURSE,null,CourseProblemCode.COURSE_REQUEST_INVALID);
        var nonApplicable=create("{}");nonApplicable.addHeader("X-PinPop-Expected-Revision","1");reject(nonApplicable,Action.CREATE_COURSE,null,CourseProblemCode.COURSE_REQUEST_INVALID);
        var ifMatch=create("{}");ifMatch.addHeader("If-Match","\"1\"");reject(ifMatch,Action.CREATE_COURSE,null,CourseProblemCode.COURSE_REQUEST_INVALID);
        String id="20000000-0000-4000-8000-000000000001";
        var deletion=new MockHttpServletRequest("DELETE","/api/v1/saved-place-courses/"+id);deletion.addHeader("Idempotency-Key",KEY);
        reject(deletion,Action.DELETE_COURSE,id,CourseProblemCode.COURSE_PRECONDITION_REQUIRED);
        deletion.addHeader("X-PinPop-Expected-Revision","1");reject(deletion,Action.DELETE_COURSE,id,CourseProblemCode.COURSE_PRECONDITION_REQUIRED);
        deletion.addHeader("X-PinPop-Expected-Linked-Schedule-Count","0");deletion.setContent("{}".getBytes(StandardCharsets.UTF_8));
        reject(deletion,Action.DELETE_COURSE,id,CourseProblemCode.COURSE_REQUEST_INVALID);
    }
    @Test void nullableTimeAndDateGrammarStayDistinctFromBusinessClock() {
        String course="20000000-0000-4000-8000-000000000001";
        String prefix="{\"courseId\":\""+course+"\",\"expectedCourseRevision\":1,\"plannedForDate\":\"0001-01-01\"";
        var missing=schedule(prefix+"}");var explicit=schedule(prefix+",\"startTime\":null}");
        var a=CourseRequestDecoder.mutation(missing,Action.CREATE_SCHEDULE,null,OWNER);
        var b=CourseRequestDecoder.mutation(explicit,Action.CREATE_SCHEDULE,null,OWNER);assertThat(a).isEqualTo(b);assertThat(a.startTime()).isNull();
        var midnight=CourseRequestDecoder.mutation(schedule(prefix+",\"startTime\":\"00:00\"}"),Action.CREATE_SCHEDULE,null,OWNER);
        assertThat(midnight.startTime()).isEqualTo(LocalTime.MIDNIGHT);
        for (String time:List.of("","24:00","9:00","12:00:00","12:00 ")) reject(schedule(prefix+",\"startTime\":\""+time+"\"}"),Action.CREATE_SCHEDULE,null,CourseProblemCode.COURSE_REQUEST_INVALID);
        for (String revision:List.of("-0","1.0","1e0","true","\"1\"","9007199254740992")) reject(schedule(prefix.replace(":1,",":"+revision+",")+"}"),Action.CREATE_SCHEDULE,null,CourseProblemCode.COURSE_REQUEST_INVALID);
        reject(schedule(prefix.replace("0001-01-01","2026-02-30")+"}"),Action.CREATE_SCHEDULE,null,CourseProblemCode.COURSE_REQUEST_INVALID);
    }
    @Test void queryCarrierRejectsUnknownDuplicateMalformedPercentAndExtremeLimit() {
        for (String raw:List.of("userId=x","limit=","limit=01","limit=51","limit=9007199254740991","limit=20&limit=20","%6cimit=20&limit=20","limit=%c0%af","limit=%gg","limit=%２０","limit=20&","x="+"a".repeat(2048))) {
            var request=new MockHttpServletRequest("GET","/api/v1/saved-place-courses");request.setQueryString(raw);
            assertThatThrownBy(() -> CourseRequestDecoder.query(request,QueryKind.COURSES,null,OWNER)).isInstanceOf(CourseRequestDecoder.Rejected.class);
        }
        var calendar=new MockHttpServletRequest("GET","/api/v1/saved-place-schedules/calendar");calendar.setQueryString("weekStart=2026-10-04");
        assertThatThrownBy(() -> CourseRequestDecoder.query(calendar,QueryKind.CALENDAR,null,OWNER)).isInstanceOf(CourseRequestDecoder.Rejected.class);
    }
    @Test void problemsHaveOnlyFiveFieldsAndBoundedPrivateBodies() {
        for (CourseProblemCode code:CourseProblemCode.values()) {
            var response=CourseHttpResponses.problem(code);JsonNode problem=CourseJson.read(response.getBody());
            assertThat(((com.pinpop.savedplacecourse.application.port.in.HttpOutcome) response).httpOutcome())
                .isEqualTo(code.status() >= 500 ? com.pinpop.savedplacecourse.application.port.in.HttpOutcome.Result.BAD
                    : com.pinpop.savedplacecourse.application.port.in.HttpOutcome.Result.EXCLUDED);
            assertThat(problem.size()).isEqualTo(5);assertThat(problem.get("code").stringValue()).isEqualTo(code.name());
            assertThat(response.getStatusCode().value()).isEqualTo(code.status());
            assertThat(problem.get("retryable").booleanValue()).isEqualTo(code==CourseProblemCode.COURSE_TEMPORARILY_UNAVAILABLE);
            assertThat(response.getBody().length).isLessThanOrEqualTo(4096);
            assertThat(response.getHeaders().getFirst("Pragma")).isEqualTo("no-cache");assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        }
    }
    @Test void unicodeNameNormalizationUsesEcmaWhitespaceAndScalarBounds() {
        assertThat(CourseCommands.normalizeName("\ufeff\u00a0 성수 / 카페 ☕ \u3000")).isEqualTo("성수 / 카페 ☕");
        assertThat(CourseCommands.normalizeName("😀".repeat(80))).hasSize(160);
        for (String value:List.of("", " \ufeff", "a\u0000b", "a\u007fb", "\ud800", "\udc00", "😀".repeat(81)))
            assertThatThrownBy(() -> CourseCommands.normalizeName(value)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void fullHydratedEnvelopesMatchTheSharedFixtureIncludingRemovedAndNullableTimes() throws Exception {
        JsonNode fixture;
        try(var stream=getClass().getResourceAsStream("/savedplacecourse/contract-v1.json")){fixture=CourseJson.read(stream.readAllBytes());}
        var course=fixtureCourse(fixture.get("course"));
        assertThat(CourseJson.read(CourseHttpResponses.success(new CourseResult.CourseFound(course),OWNER).getBody())).isEqualTo(fixture.get("course"));
        JsonNode row=fixture.get("courses").get("items").get(0);
        var courses=new CourseResult.Courses(List.of(new CourseResult.CourseRow(course.courseId(),course.name(),course.revision(),3,true,4,
                course.stops().getFirst().place().thumbnail(),course.updatedAt())),20,null);
        assertThat(CourseJson.read(CourseHttpResponses.success(courses,OWNER).getBody())).isEqualTo(fixture.get("courses"));
        List<CourseResult.Schedule> schedules=new ArrayList<>();
        for(JsonNode item:fixture.get("schedules").get("items")) schedules.add(new CourseResult.Schedule(
                UUID.fromString(item.get("scheduleId").stringValue()),item.get("revision").longValue(),LocalDate.parse(item.get("plannedForDate").stringValue()),
                item.get("startTime").isNull()?null:LocalTime.parse(item.get("startTime").stringValue()),course,
                Instant.parse(item.get("createdAt").stringValue()),Instant.parse(item.get("updatedAt").stringValue())));
        var date=LocalDate.parse(fixture.get("schedules").get("plannedForDate").stringValue());
        assertThat(CourseJson.read(CourseHttpResponses.success(new CourseResult.Schedules(date,schedules,20,null),OWNER).getBody())).isEqualTo(fixture.get("schedules"));
        List<CourseResult.Day> days=new ArrayList<>();for(JsonNode day:fixture.get("calendar").get("days"))days.add(new CourseResult.Day(LocalDate.parse(day.get("date").stringValue()),day.get("scheduleCount").longValue()));
        var calendar=new CourseResult.Calendar(LocalDate.parse(fixture.get("calendar").get("weekStart").stringValue()),days);
        assertThat(CourseJson.read(CourseHttpResponses.success(calendar,OWNER).getBody())).isEqualTo(fixture.get("calendar"));
        assertThat(row.get("representativeThumbnail").get("url").stringValue()).isEqualTo(course.stops().getFirst().place().thumbnail().url());
    }
    @Test void oversizedHydratedResponseIsAClosed500RatherThanTruncatedPrivateData() {
        var course=new CourseResult.Course(UUID.randomUUID(),"a".repeat(4*1024*1024),1,List.of(),0,true,Instant.EPOCH,Instant.EPOCH);
        var response=CourseHttpResponses.success(new CourseResult.CourseFound(course),OWNER);
        assertThat(response.getStatusCode().value()).isEqualTo(500);assertThat(response.getBody().length).isLessThanOrEqualTo(4096);
        assertThat(CourseJson.read(response.getBody()).get("code").stringValue()).isEqualTo("COURSE_INTERNAL_ERROR");
    }
    private static CourseResult.Course fixtureCourse(JsonNode node) {
        List<CourseResult.Stop> stops=new ArrayList<>();
        for(JsonNode stop:node.get("stops")) {
            CourseResult.Place place=null;JsonNode value=stop.get("place");
            if(!value.isNull()) {
                JsonNode address=value.get("address"),category=value.get("category"),thumbnail=value.get("thumbnail");
                place=new CourseResult.Place(value.get("displayName").stringValue(),new CourseResult.Address(address.get("kind").stringValue(),nullable(address,"displayLabel"),nullable(address,"road"),nullable(address,"lot")),
                    new CourseResult.Category(nullable(category,"displayLabel"),nullable(category,"name"),nullable(category,"groupCode"),nullable(category,"groupName")),
                    thumbnail.isNull()?null:new CourseResult.Thumbnail(thumbnail.get("url").stringValue()));
            }
            stops.add(new CourseResult.Stop(stop.get("ordinal").intValue(),UUID.fromString(stop.get("cardId").stringValue()),stop.get("availability").stringValue(),place));
        }
        return new CourseResult.Course(UUID.fromString(node.get("courseId").stringValue()),node.get("name").stringValue(),node.get("revision").longValue(),stops,
            node.get("linkedScheduleCount").longValue(),node.get("canSchedule").booleanValue(),Instant.parse(node.get("createdAt").stringValue()),Instant.parse(node.get("updatedAt").stringValue()));
    }
    private static String nullable(JsonNode node,String key){var value=node.get(key);return value==null||value.isNull()?null:value.stringValue();}
    private static MockHttpServletRequest create(String body) {
        var r=new MockHttpServletRequest("POST","/api/v1/saved-place-courses");r.addHeader("Content-Type","application/json");r.addHeader("Idempotency-Key",KEY);r.setContent(body.getBytes(StandardCharsets.UTF_8));return r;
    }
    private static MockHttpServletRequest schedule(String body) { var r=create(body);r.setRequestURI("/api/v1/saved-place-schedules");return r; }
    private static void reject(MockHttpServletRequest request,Action action,String id,CourseProblemCode code) {
        assertThatThrownBy(() -> CourseRequestDecoder.mutation(request,action,id,OWNER)).isInstanceOfSatisfying(CourseRequestDecoder.Rejected.class,failure -> assertThat(failure.code).isEqualTo(code));
    }
    private static JsonNode goldens() {
        try (var stream=CourseHttpContractTest.class.getResourceAsStream("/savedplacecourse/digest-golden-v1.json")) { return CourseJson.read(stream.readAllBytes()); }
        catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
    }
}
