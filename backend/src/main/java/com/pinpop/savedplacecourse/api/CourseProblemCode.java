package com.pinpop.savedplacecourse.api;

import com.pinpop.savedplacecourse.application.port.in.CourseResult.Reason;

public enum CourseProblemCode {
    COURSE_REQUEST_INVALID(400), COURSE_CURSOR_INVALID(400), COURSE_REQUEST_TOO_LARGE(413),
    COURSE_UNSUPPORTED_MEDIA_TYPE(415), COURSE_SCHEDULE_DATE_INVALID(422), COURSE_NOT_FOUND(404),
    COURSE_PRECONDITION_REQUIRED(428), COURSE_DAY_ITINERARY_CONFLICT(409), COURSE_REVISION_CONFLICT(409), COURSE_LINKED_COUNT_CONFLICT(409),
    COURSE_REMOVED_PLACE_CONFLICT(409), COURSE_IDEMPOTENCY_CONFLICT(409), COURSE_LIMIT_EXHAUSTED(409),
    COURSE_TEMPORARILY_UNAVAILABLE(503), COURSE_INTERNAL_ERROR(500),
    PLACE_CONTRACT_REQUIRED(409),PLACE_DATA_EPOCH_EXPIRED(410),PLACE_CAPABILITY_UNAVAILABLE(503);
    private final int status;
    CourseProblemCode(int status) { this.status = status; }
    public int status() { return status; }
    public boolean retryable() { return this == COURSE_TEMPORARILY_UNAVAILABLE; }
    static CourseProblemCode from(Reason reason) { return valueOf(reason.name().startsWith("PLACE_")?reason.name():"COURSE_" + reason.name()); }
}
