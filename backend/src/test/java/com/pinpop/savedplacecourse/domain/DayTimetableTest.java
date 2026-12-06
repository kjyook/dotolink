package com.pinpop.savedplacecourse.domain;

import static org.assertj.core.api.Assertions.*;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class DayTimetableTest {
    private static final UUID A=UUID.randomUUID(), B=UUID.randomUUID();
    @Test void acceptsEditedValuesIncludingLongOrDefaultEstimatedTravelWithoutOriginalPromptConstraints() {
        var value=new DayTimetable(List.of(stop(A,"10:00",45,40),stop(B,"12:00",60,0)));
        assertThat(value.cardIds()).containsExactly(A,B);
        assertThat(value.startTime()).isEqualTo(LocalTime.of(10,0));
        assertThat(new DayTimetable(List.of(stop(A,"09:00",30,15),stop(B,"09:45",60,0))).stops()).hasSize(2);
    }
    static Stream<List<DayTimetable.Stop>> invalidTimetables() {
        return Stream.of(List.of(),List.of(stop(A,"10:00",0,0)),List.of(stop(A,"10:00",60,1)),
                List.of(stop(A,"23:00",60,0)),List.of(stop(A,"10:00",60,15),stop(B,"11:00",30,0)),
                List.of(stop(A,"10:00",30,0),stop(A,"11:00",30,0)));
    }
    @ParameterizedTest @MethodSource("invalidTimetables") void rejectsOnlyInvalidMembershipAndSameDayTimeValues(List<DayTimetable.Stop> stops) {
        assertThatThrownBy(() -> new DayTimetable(stops)).isInstanceOf(IllegalArgumentException.class);
    }
    private static DayTimetable.Stop stop(UUID card,String time,int stay,int travel) { return new DayTimetable.Stop(card,LocalTime.parse(time),stay,travel); }
}
