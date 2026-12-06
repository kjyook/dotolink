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
import java.util.UUID;
import java.util.function.Supplier;

import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands.QueryKind;
import com.pinpop.savedplacecourse.application.port.in.CourseResult;
import com.pinpop.savedplacecourse.application.port.out.CourseStore;
import com.pinpop.savedplacecourse.application.port.out.CourseTransactions;
import com.pinpop.savedplacecourse.domain.CourseRecords;
import com.pinpop.savedplacecourse.domain.DayTimetable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** List preview projection is computed from the existing hydration and stored timetable only. */
class CourseListPreviewServiceTest {
    private static final UUID OWNER = UUID.randomUUID(), EPOCH = UUID.randomUUID();
    private static final UUID REMOVED = UUID.randomUUID(), FIRST = UUID.randomUUID(), SECOND = UUID.randomUUID(),
            THIRD = UUID.randomUUID(), FOURTH = UUID.randomUUID();
    private static final UUID COURSE = UUID.randomUUID(), DAY_COURSE = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-20T00:00:00Z");
    private static final LocalDate DATE = LocalDate.parse("2026-11-20");
    private final CourseStore store = mock(CourseStore.class);
    private final CoursePlaceProjectionUseCase projection = mock(CoursePlaceProjectionUseCase.class);
    private final CourseTransactions transactions = new CourseTransactions() {
        public <T> T write(Supplier<T> operation) { throw new AssertionError("list reads never write"); }
        public <T> T read(Supplier<T> operation) { return operation.get(); }
    };
    private final SavedPlaceCourseService service = new SavedPlaceCourseService(store, transactions, projection, UUID::randomUUID, Clock.fixed(NOW, ZoneOffset.UTC));
    private final CourseRecords.Course course = new CourseRecords.Course(COURSE, "코스", 2, NOW, NOW,
            List.of(REMOVED, FIRST, SECOND, THIRD, FOURTH), 1, false);
    private final CourseRecords.Course dayCourse = new CourseRecords.Course(DAY_COURSE, "하루", 1, NOW, NOW, List.of(FIRST), 1, true);

    @BeforeEach void setup() {
        when(store.ownerActive(OWNER, false)).thenReturn(true);
        when(projection.dataEpoch(OWNER)).thenReturn(EPOCH);
        when(projection.project(any())).thenAnswer(call -> {
            var request = (CoursePlaceProjectionUseCase.Request) call.getArgument(0);
            return request.cardIds().stream().map(id -> new CoursePlaceProjectionUseCase.Card(id, !id.equals(REMOVED), "USER_CONFIRMED",
                    "Place", "Address", null, null, null, null, null, id.equals(SECOND) ? "https://preview.example/second.jpg" : null)).toList();
        });
        when(store.courses(eq(OWNER), anyInt(), any())).thenReturn(List.of(course));
        when(store.coursesByIds(OWNER, List.of(COURSE))).thenReturn(List.of(course));
    }

    @Test void coursePreviewTakesTheLeadingThreeActiveStopsRegardlessOfPhoto() {
        var page = (CourseResult.Courses) result(new CourseCommands.Query(OWNER, QueryKind.COURSES, null, null, 20, null, EPOCH, "neutral-v2", true, true));
        assertThat(page.listPreview()).isTrue();
        var row = page.items().getFirst();
        assertThat(row.previewStops()).extracting(CourseResult.PreviewStop::ordinal).containsExactly(1, 2, 3);
        assertThat(row.previewStops()).extracting(CourseResult.PreviewStop::cardId).containsExactly(FIRST, SECOND, THIRD);
        assertThat(row.previewStops().get(0).thumbnail()).isNull();
        assertThat(row.previewStops().get(1).thumbnail()).isEqualTo(new CourseResult.Thumbnail("https://preview.example/second.jpg"));
        assertThat(row.representativeThumbnail()).isEqualTo(row.previewStops().get(1).thumbnail());
    }

    @Test void withoutOptInRowsKeepTheExistingShape() {
        var page = (CourseResult.Courses) result(new CourseCommands.Query(OWNER, QueryKind.COURSES, null, null, 20, null, EPOCH, "neutral-v2", true));
        assertThat(page.listPreview()).isFalse();
        assertThat(page.items().getFirst().previewStops()).isNull();
    }

    @Test void scheduleListCarriesKindAndStoredTimetableInPageOrder() {
        var timetable = new DayTimetable(List.of(new DayTimetable.Stop(FIRST, LocalTime.of(9, 30), 45, 0)));
        var day = new CourseRecords.Schedule(UUID.randomUUID(), DAY_COURSE, DATE, LocalTime.of(9, 30), 1, NOW, NOW, timetable);
        var reusable = new CourseRecords.Schedule(UUID.randomUUID(), COURSE, DATE, LocalTime.of(12, 0), 1, NOW, NOW, null);
        when(store.schedules(eq(OWNER), eq(DATE), anyInt(), any())).thenReturn(List.of(day, reusable));
        when(store.coursesByIds(OWNER, List.of(DAY_COURSE, COURSE))).thenReturn(List.of(dayCourse, course));
        var page = (CourseResult.Schedules) result(new CourseCommands.Query(OWNER, QueryKind.SCHEDULES, null, DATE, 20, null, EPOCH, "neutral-v2", true, true));
        assertThat(page.kinds()).extracting(CourseResult.ScheduleKind::kind).containsExactly("DAY_ITINERARY", "REUSABLE");
        assertThat(page.kinds().get(0).timetable().stops()).containsExactly(
                new CourseCommands.TimedStop(FIRST, LocalTime.of(9, 30), 45, 0));
        assertThat(page.kinds().get(1).timetable()).isNull();
        var plain = (CourseResult.Schedules) result(new CourseCommands.Query(OWNER, QueryKind.SCHEDULES, null, DATE, 20, null, EPOCH, "neutral-v2", true));
        assertThat(plain.listPreview()).isFalse();
    }

    @Test void optInRequiresTheTikTokListContract() {
        assertThatThrownBy(() -> new CourseCommands.Query(OWNER, QueryKind.COURSES, null, null, 20, null, EPOCH, "neutral-v2", false, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CourseCommands.Query(OWNER, QueryKind.COURSE, COURSE, null, 20, null, EPOCH, "neutral-v2", true, true))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private CourseResult result(CourseCommands.Query query) {
        return ((CourseResult.Neutral) service.query(query)).result();
    }
}
