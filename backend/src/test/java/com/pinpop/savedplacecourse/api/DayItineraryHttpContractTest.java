package com.pinpop.savedplacecourse.api;

import static org.assertj.core.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import com.pinpop.savedplacecourse.application.port.in.CourseCommands;
import com.pinpop.savedplacecourse.application.port.in.CourseResult;
import com.pinpop.savedplacecourse.domain.CourseDigests;
import com.pinpop.savedplacecourse.domain.CourseRecords;
import com.pinpop.savedplacecourse.domain.DayTimetable;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class DayItineraryHttpContractTest {
    private static final UUID OWNER=UUID.randomUUID(), EPOCH=UUID.randomUUID(), KEY=UUID.randomUUID(), CARD=UUID.randomUUID();
    @Test void parserUsesOwnedCardsAndExplicitMinuteValuesAndReceiptKeepsItsOwnVersion() {
        var command=parse(request(body(60)));
        assertThat(command.ownerId()).isEqualTo(OWNER);
        assertThat(command.timetable().stops().getFirst().stayMinutes()).isEqualTo(60);
        var result=new CourseResult.Neutral(EPOCH,new CourseResult.Receipt(CourseCommands.Action.CREATE_DAY_ITINERARY,OWNER,CARD,1L,null),"neutral-v2");
        var response=CourseHttpResponses.success(result,OWNER);
        var json=CourseJson.read(response.getBody());
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(json.properties()).hasSize(4);
        assertThat(json.get("schemaVersion").stringValue()).isEqualTo("pinpop-day-itinerary-mutation.v1");
        assertThat(json.get("dataEpoch").stringValue()).isEqualTo(EPOCH.toString());
        assertThat(json.get("result").get("scheduleId").stringValue()).isEqualTo(CARD.toString());
    }
    @Test void boundedDecodeRejectsOverflowUnknownFieldsAndMissingUpdatePrecondition() {
        for (String json:List.of(body(60).replace("60","4294967356"),body(60).replace("60","60.5"),body(60).replace("\"name\"","\"ownerId\"")))
            assertThatThrownBy(() -> parse(request(json))).isInstanceOf(CourseRequestDecoder.Rejected.class);
        var big=request(" ".repeat(8193));
        assertThatThrownBy(() -> parse(big)).isInstanceOfSatisfying(CourseRequestDecoder.Rejected.class,
                failure -> assertThat(failure.code).isEqualTo(CourseProblemCode.COURSE_REQUEST_TOO_LARGE));
        var update=request(body(60));update.setMethod("PUT");update.setRequestURI("/api/v1/day-itineraries/"+CARD);
        assertThatThrownBy(() -> CourseRequestDecoder.dayMutation(update,CourseCommands.Action.UPDATE_DAY_ITINERARY,CARD.toString(),OWNER,EPOCH,"neutral-v2"))
                .isInstanceOfSatisfying(CourseRequestDecoder.Rejected.class,failure -> assertThat(failure.code).isEqualTo(CourseProblemCode.COURSE_PRECONDITION_REQUIRED));
    }
    @Test void changingOnlyTheTimetableChangesTheIdempotencyDigest() {
        assertThat(CourseDigests.request(domain(parse(request(body(60))))))
                .isNotEqualTo(CourseDigests.request(domain(parse(request(body(61))))));
    }
    private static CourseCommands.DayMutation parse(MockHttpServletRequest request) {
        return CourseRequestDecoder.dayMutation(request,CourseCommands.Action.CREATE_DAY_ITINERARY,null,OWNER,EPOCH,"neutral-v2");
    }
    private static MockHttpServletRequest request(String body) {
        var request=new MockHttpServletRequest("POST","/api/v1/day-itineraries");
        request.addHeader("Idempotency-Key",KEY.toString());request.addHeader("Content-Type","application/json");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));return request;
    }
    private static String body(int stay) {
        return "{\"name\":\"하루 일정\",\"plannedForDate\":\"2026-11-12\",\"stops\":[{\"cardId\":\""+CARD+"\",\"arrivalTime\":\"10:00\",\"stayMinutes\":"+stay+",\"travelMinutesToNext\":0}]}";
    }
    private static CourseRecords.Mutation domain(CourseCommands.DayMutation input) {
        var timetable=new DayTimetable(input.timetable().stops().stream().map(s -> new DayTimetable.Stop(s.cardId(),s.arrivalTime(),s.stayMinutes(),s.travelMinutesToNext())).toList());
        return new CourseRecords.Mutation(OWNER,CourseRecords.Action.CREATE_DAY_ITINERARY,KEY,null,null,null,input.name(),timetable.cardIds(),LocalDate.parse("2026-11-12"),timetable.startTime(),EPOCH,"neutral-v2",timetable);
    }
}
