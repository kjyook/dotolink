package com.pinpop.savedplacecourse.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecourse.domain.CourseRecords.Mutation;

/** The approved compact UTF-8 JSON tuple, independent of a transport serializer. */
public final class CourseDigests {
    private CourseDigests() { }
    public static byte[] key(UUID key) { return sha("pinpop-course-key.v1\n" + key); }
    public static byte[] request(Mutation value) { return sha(canonical(value)); }
    public static String canonical(Mutation value) {
        List<?> payload = switch (value.action()) {
            case CREATE_COURSE, UPDATE_COURSE -> List.of(value.name(), value.cards());
            case CREATE_SCHEDULE -> Arrays.asList(value.targetId(), value.expectedRevision(),
                    value.date().toString(), time(value));
            case UPDATE_SCHEDULE -> Arrays.asList(value.date().toString(), time(value));
            case DELETE_COURSE, DELETE_SCHEDULE -> List.of();
            case CREATE_DAY_ITINERARY, UPDATE_DAY_ITINERARY -> List.of(value.name(), value.date().toString(),
                    value.timetable().stops().stream().map(stop -> List.of(stop.cardId(),stop.arrivalTime().toString(),
                            stop.stayMinutes(),stop.travelMinutesToNext())).toList());
        };
        String legacy=json(Arrays.asList("pinpop-course-request.v1", value.ownerId(), value.action().name(),
                value.targetId(), value.expectedRevision(), value.expectedCount(), payload));
        return value.dataEpoch()==null?legacy:json(List.of(("neutral-v2".equals(value.placeContract())?"pinpop-course-request.neutral.v2":"pinpop-course-request.neutral.v1"),value.dataEpoch(),"saved-place-library-category.v2",legacy));
    }
    private static String time(Mutation value) {
        return value.time() == null ? null : String.format(java.util.Locale.ROOT, "%02d:%02d",
                value.time().getHour(), value.time().getMinute());
    }
    private static String json(Object value) {
        if (value == null) return "null";
        if (value instanceof Number) return value.toString();
        if (value instanceof List<?> list) {
            List<String> items = new ArrayList<>();
            for (Object item : list) items.add(json(item));
            return "[" + String.join(",", items) + "]";
        }
        String text = value.toString();
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\\' || ch == '"') result.append('\\').append(ch);
            else if (ch <= 0x1f) result.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) ch));
            else result.append(ch);
        }
        return result.append('"').toString();
    }
    private static byte[] sha(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
