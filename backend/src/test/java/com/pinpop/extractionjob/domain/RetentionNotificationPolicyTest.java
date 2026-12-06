package com.pinpop.extractionjob.domain;

import static com.pinpop.extractionjob.domain.RetentionNotificationPolicy.*;
import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class RetentionNotificationPolicyTest {
    private final LocalDate friday = LocalDate.parse("2026-11-20");

    @Test
    void fridayAndWeekendWindowsAreHalfOpenAndDoNotCatchUpAfterEnable() {
        var opens = time(this.friday, 15);
        for (int offset = 0; offset < 3; offset++) {
            var day = this.friday.plusDays(offset);
            Instant start = time(day, offset == 0 ? 15 : 11);
            Instant end = time(day, 17);
            assertThat(eligibleWeeklyRun(start.minusNanos(1), opens)).isEmpty();
            assertThat(eligibleWeeklyRun(start, opens)).contains(this.friday);
            assertThat(eligibleWeeklyRun(end.minusNanos(1), opens)).contains(this.friday);
            assertThat(eligibleWeeklyRun(end, opens)).isEmpty();
            assertThat(eligibleWeeklyRun(start, opens.plusNanos(1))).isEmpty();
        }
        assertThat(eligibleWeeklyRun(time(this.friday.plusDays(3), 11), opens)).isEmpty();
    }

    @Test
    void operatorWindowAndBoundedUnicodeText() {
        var today = this.friday;
        assertThat(operatorWindow(time(today, 11).minusNanos(1)).day()).isEqualTo(today);
        assertThat(operatorWindow(time(today, 17).minusNanos(1)).day()).isEqualTo(today);
        assertThat(operatorWindow(time(today, 17)).day()).isEqualTo(today.plusDays(1));
        assertThat(visitMessage("\t\n")).isEqualTo("이번 주말에 저장한 장소 방문 어때요?");
        assertThat(visitMessage("🌰".repeat(42))).isEqualTo("이번 주말에 " + "🌰".repeat(40) + " 방문 어때요?");
        assertThat(operatorText("　\uFEFF 장소 방문　 ", 40)).isEqualTo("장소 방문");
        assertThatThrownBy(() -> operatorText("운영\n공지", 40)).isInstanceOf(IllegalArgumentException.class);
    }
}
