package com.pinpop.extractionjob.domain;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Optional;

/** Calendar policy for the service's single scheduling timezone. */
public final class RetentionNotificationPolicy {

    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    public static final int CLAIM_LIMIT = 12;
    public static final int IN_FLIGHT_LIMIT = 4;
    public static final int OPERATOR_LIMIT = 500;
    private static final String GENERIC_VISIT = "이번 주말에 저장한 장소 방문 어때요?";

    private RetentionNotificationPolicy() {}

    public record Window(LocalDate day, Instant opensAt, Instant expiresAt) {}

    public static LocalDate date(Instant now) {
        return now.atZone(SEOUL).toLocalDate();
    }

    public static Instant time(LocalDate day, int hour) {
        return day.atTime(hour, 0).atZone(SEOUL).toInstant();
    }

    public static Optional<LocalDate> eligibleWeeklyRun(Instant now, Instant enabledSince) {
        LocalDate day = date(now);
        LocalDate friday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.FRIDAY));
        Instant firstOpen = time(friday, 15);
        return !firstOpen.isBefore(enabledSince) && weeklyWindow(friday, now).isPresent()
            ? Optional.of(friday) : Optional.empty();
    }

    public static Optional<Window> weeklyWindow(LocalDate friday, Instant now) {
        LocalDate day = date(now);
        if (day.isBefore(friday) || day.isAfter(friday.plusDays(2))) return Optional.empty();
        var window = new Window(day, time(day, day.equals(friday) ? 15 : 11), time(day, 17));
        return !now.isBefore(window.opensAt()) && now.isBefore(window.expiresAt())
            ? Optional.of(window) : Optional.empty();
    }

    public static Window operatorWindow(Instant now) {
        LocalDate day = date(now);
        if (!now.isBefore(time(day, 17))) day = day.plusDays(1);
        return new Window(day, time(day, 11), time(day, 17));
    }

    public static String visitMessage(String publicName) {
        if (publicName == null) return GENERIC_VISIT;
        var sanitized = new StringBuilder();
        publicName.codePoints().filter(point -> !isControl(point)).limit(40).forEach(sanitized::appendCodePoint);
        String name = sanitized.toString().strip();
        return name.isEmpty() ? GENERIC_VISIT : "이번 주말에 " + name + " 방문 어때요?";
    }

    public static String operatorText(String value, int limit) {
        if (value == null || value.codePoints().anyMatch(RetentionNotificationPolicy::isControl)) {
            throw new IllegalArgumentException("invalid notification text");
        }
        String trimmed = value.replaceAll("(?U)^[\\s\uFEFF]+|[\\s\uFEFF]+$", "");
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length()) > limit) {
            throw new IllegalArgumentException("invalid notification length");
        }
        return trimmed;
    }

    private static boolean isControl(int point) {
        return Character.isISOControl(point) || Character.getType(point) == Character.SURROGATE
            || point == 0x2028 || point == 0x2029;
    }
}
