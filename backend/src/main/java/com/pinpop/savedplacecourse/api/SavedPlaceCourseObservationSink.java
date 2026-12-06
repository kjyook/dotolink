package com.pinpop.savedplacecourse.api;

public interface SavedPlaceCourseObservationSink {
    enum Operation { CREATE_COURSE, UPDATE_COURSE, DELETE_COURSE, CREATE_SCHEDULE, UPDATE_SCHEDULE, DELETE_SCHEDULE,
        CREATE_DAY_ITINERARY, UPDATE_DAY_ITINERARY, LIST_COURSES, GET_COURSE, LIST_SCHEDULES, GET_SCHEDULE, CALENDAR }
    void record(Operation operation, String reason, long durationNanos);
}
