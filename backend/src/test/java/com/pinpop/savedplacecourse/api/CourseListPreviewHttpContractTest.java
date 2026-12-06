package com.pinpop.savedplacecourse.api;

import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.QueryKind;
import com.pinpop.savedplacecourse.application.port.in.CourseResult;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class CourseListPreviewHttpContractTest {
    private static final UUID OWNER = UUID.randomUUID(), EPOCH = UUID.randomUUID(), CARD = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-20T00:00:00Z");
    private static final LocalDate DATE = LocalDate.parse("2026-11-20");
    private static final String HEADER = "X-PinPop-Course-List-Projection";

    @Test void listReadsAcceptOnlyTheExactOptInWithTheTikTokContract() {
        var courses = CourseRequestDecoder.query(list("/api/v1/saved-place-courses", null, "list-preview-v1"), QueryKind.COURSES, null, OWNER, EPOCH, "neutral-v2");
        assertThat(courses.listPreview()).isTrue();
        var schedules = CourseRequestDecoder.query(list("/api/v1/saved-place-schedules", "plannedForDate=2026-11-20", "list-preview-v1"), QueryKind.SCHEDULES, null, OWNER, EPOCH, "neutral-v2");
        assertThat(schedules.listPreview()).isTrue();
        assertThat(CourseRequestDecoder.query(list("/api/v1/saved-place-courses", null), QueryKind.COURSES, null, OWNER, EPOCH, "neutral-v2").listPreview()).isFalse();
        for (var values : List.of(List.of("list-preview-v2"), List.of(""), List.of("list-preview-v1", "list-preview-v1"), List.of("list-preview-v1,list-preview-v1")))
            assertCode(() -> CourseRequestDecoder.query(list("/api/v1/saved-place-courses", null, values.toArray(String[]::new)), QueryKind.COURSES, null, OWNER, EPOCH, "neutral-v2"), CourseProblemCode.COURSE_REQUEST_INVALID);
        var detail = new MockHttpServletRequest("GET", "/api/v1/saved-place-courses/" + CARD);
        detail.addHeader("X-PinPop-Source-Contract", "tiktok-v1"); detail.addHeader(HEADER, "list-preview-v1");
        assertCode(() -> CourseRequestDecoder.query(detail, QueryKind.COURSE, CARD.toString(), OWNER, EPOCH, "neutral-v2"), CourseProblemCode.COURSE_REQUEST_INVALID);
        var withoutSource = new MockHttpServletRequest("GET", "/api/v1/saved-place-courses");
        withoutSource.addHeader(HEADER, "list-preview-v1");
        assertCode(() -> CourseRequestDecoder.query(withoutSource, QueryKind.COURSES, null, OWNER, EPOCH, "neutral-v2"), CourseProblemCode.PLACE_CONTRACT_REQUIRED);
        assertCode(() -> CourseRequestDecoder.query(list("/api/v1/saved-place-courses", null, "list-preview-v1"), QueryKind.COURSES, null, OWNER, EPOCH, "neutral-v1"), CourseProblemCode.PLACE_CONTRACT_REQUIRED);
        assertCode(() -> CourseRequestDecoder.query(list("/api/v1/saved-place-courses", null, "list-preview-v2"), QueryKind.COURSES, null, OWNER, EPOCH, "neutral-v1"), CourseProblemCode.COURSE_REQUEST_INVALID);
    }

    @Test void optedCoursePageAddsPreviewStopsAndEchoesTheProjection() {
        var preview = List.of(new CourseResult.PreviewStop(1, CARD, new CourseResult.Thumbnail("https://preview.example/a.jpg")));
        var row = new CourseResult.CourseRow(UUID.randomUUID(), "코스", 1, 2, true, 0, null, NOW, null, preview);
        var response = CourseHttpResponses.success(new CourseResult.Neutral(EPOCH, new CourseResult.Courses(List.of(row), 20, null, true), "neutral-v2", true), OWNER);
        assertThat(response.getHeaders().get(HEADER)).containsExactly("list-preview-v1");
        assertThat(response.getHeaders().get("X-PinPop-Source-Contract")).containsExactly("tiktok-v1");
        var item = CourseJson.read(response.getBody()).get("items").get(0);
        var stop = item.get("previewStops").get(0);
        assertThat(stop.properties()).hasSize(3);
        assertThat(stop.get("ordinal").intValue()).isEqualTo(1);
        assertThat(stop.get("cardId").stringValue()).isEqualTo(CARD.toString());
        assertThat(stop.get("thumbnail").get("kind").stringValue()).isEqualTo("SOURCE_PREVIEW");
        var plainRow = new CourseResult.CourseRow(row.courseId(), "코스", 1, 2, true, 0, null, NOW, null);
        var plain = CourseHttpResponses.success(new CourseResult.Neutral(EPOCH, new CourseResult.Courses(List.of(plainRow), 20, null), "neutral-v2", true), OWNER);
        assertThat(plain.getHeaders().get(HEADER)).isNull();
        assertThat(CourseJson.read(plain.getBody()).get("items").get(0).has("previewStops")).isFalse();
    }

    @Test void optedSchedulePageAddsKindAndTimetablePerItem() {
        var course = new CourseResult.Course(UUID.randomUUID(), "하루", 1,
                List.of(new CourseResult.Stop(0, CARD, "REMOVED", null)), 1, false, NOW, NOW);
        var schedule = new CourseResult.Schedule(UUID.randomUUID(), 1, DATE, LocalTime.of(10, 0), course, NOW, NOW);
        var timetable = new CourseCommands.Timetable(List.of(new CourseCommands.TimedStop(CARD, LocalTime.of(10, 0), 60, 0)));
        var page = new CourseResult.Schedules(DATE, List.of(schedule, schedule), 20, null,
                List.of(new CourseResult.ScheduleKind("DAY_ITINERARY", timetable), new CourseResult.ScheduleKind("REUSABLE", null)));
        var response = CourseHttpResponses.success(new CourseResult.Neutral(EPOCH, page, "neutral-v2", true), OWNER);
        assertThat(response.getHeaders().get(HEADER)).containsExactly("list-preview-v1");
        var items = CourseJson.read(response.getBody()).get("items");
        assertThat(items.get(0).get("kind").stringValue()).isEqualTo("DAY_ITINERARY");
        var stop = items.get(0).get("timetable").get("stops").get(0);
        assertThat(items.get(0).get("timetable").get("version").intValue()).isEqualTo(1);
        assertThat(stop.get("arrivalTime").stringValue()).isEqualTo("10:00");
        assertThat(stop.get("stayMinutes").intValue()).isEqualTo(60);
        assertThat(items.get(1).get("kind").stringValue()).isEqualTo("REUSABLE");
        assertThat(items.get(1).get("timetable").isNull()).isTrue();
        var plain = CourseHttpResponses.success(new CourseResult.Neutral(EPOCH, new CourseResult.Schedules(DATE, List.of(schedule), 20, null), "neutral-v2", true), OWNER);
        var plainItem = CourseJson.read(plain.getBody()).get("items").get(0);
        assertThat(plainItem.has("kind")).isFalse(); assertThat(plainItem.has("timetable")).isFalse();
        assertThat(plain.getHeaders().get(HEADER)).isNull();
    }

    /** Shared parser tests read the same bytes, so both owners agree on the opt-in wire. */
    @Test void sharedListPreviewFixtureMatchesTheEncodedWire() throws Exception {
        var epoch = UUID.fromString("26799764-4f78-45b0-bad7-e8251a2df291");
        UUID removed = UUID.fromString("11111111-1111-4111-8111-111111111111"), first = UUID.fromString("22222222-2222-4222-8222-222222222222"),
                second = UUID.fromString("33333333-3333-4333-8333-333333333333"), third = UUID.fromString("44444444-4444-4444-8444-444444444444");
        var tiktok = new CourseResult.Thumbnail("https://p16-common-sign.tiktokcdn.com/preview?signature=1");
        var meta = new CourseResult.Thumbnail("https://scontent.cdninstagram.com/v/t51.2885-15/preview.jpg");
        var source = new CourseResult.Source("TIKTOK", "https://www.tiktok.com/@pinpop/video/12345");
        var time = Instant.parse("2026-11-20T01:00:00Z");
        var rows = List.of(
                new CourseResult.CourseRow(UUID.fromString("dead2751-c7a6-41f9-9e4c-64bd6e329372"), "미리보기 코스", 2, 4, true, 1, tiktok, time, source,
                        List.of(new CourseResult.PreviewStop(1, first, tiktok), new CourseResult.PreviewStop(2, second, meta), new CourseResult.PreviewStop(3, third, null))),
                new CourseResult.CourseRow(UUID.fromString("dead2751-c7a6-41f9-9e4c-64bd6e329371"), "삭제된 코스", 1, 1, true, 0, null, time, null, List.of()));
        var courses = CourseHttpResponses.success(new CourseResult.Neutral(epoch, new CourseResult.Courses(rows, 20, null, true), "neutral-v2", true), OWNER);
        var removedCourse = new CourseResult.Course(UUID.fromString("5a34d462-bee7-4d83-99d1-78146761f271"), "하루 일정", 1,
                List.of(new CourseResult.Stop(0, removed, "REMOVED", null)), 1, false, time, time);
        var day = new CourseResult.Schedule(UUID.fromString("4a34d462-bee7-4d83-99d1-78146761f271"), 1, DATE, LocalTime.of(10, 0), removedCourse, time, time);
        var reusable = new CourseResult.Schedule(UUID.fromString("4a34d462-bee7-4d83-99d1-78146761f272"), 1, DATE, LocalTime.of(12, 0), removedCourse, time, time);
        var timetable = new CourseCommands.Timetable(List.of(new CourseCommands.TimedStop(removed, LocalTime.of(10, 0), 60, 0)));
        var schedules = CourseHttpResponses.success(new CourseResult.Neutral(epoch, new CourseResult.Schedules(DATE, List.of(day, reusable), 20, null,
                List.of(new CourseResult.ScheduleKind("DAY_ITINERARY", timetable), new CourseResult.ScheduleKind("REUSABLE", null))), "neutral-v2", true), OWNER);
        var fixture = CourseJson.read(java.nio.file.Files.readAllBytes(java.nio.file.Path.of("..", "frontend", "packages", "shared", "src",
                "saved-place-course", "fixtures", "list-preview-wire.json")));
        assertThat(CourseJson.read(courses.getBody())).isEqualTo(fixture.get("courses"));
        assertThat(CourseJson.read(schedules.getBody())).isEqualTo(fixture.get("schedules"));
    }

    @Test void scheduleKindRejectsAMismatchedTimetable() {
        var timetable = new CourseCommands.Timetable(List.of(new CourseCommands.TimedStop(CARD, LocalTime.of(10, 0), 60, 0)));
        assertThatThrownBy(() -> new CourseResult.ScheduleKind("REUSABLE", timetable)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CourseResult.ScheduleKind("DAY_ITINERARY", null)).isInstanceOf(IllegalArgumentException.class);
    }

    private static MockHttpServletRequest list(String path, String query, String... projection) {
        var request = new MockHttpServletRequest("GET", path);
        if (query != null) request.setQueryString(query);
        request.addHeader("X-PinPop-Source-Contract", "tiktok-v1");
        for (String value : projection) request.addHeader(HEADER, value);
        return request;
    }
    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, CourseProblemCode code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CourseRequestDecoder.Rejected.class, failure -> assertThat(failure.code).isEqualTo(code));
    }
}
