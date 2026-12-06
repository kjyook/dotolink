package com.pinpop.savedplacecourse.bootstrap;

import org.springframework.core.env.Environment;

record SavedPlaceCourseSettings(boolean enabled, boolean dayCreationEnabled) {
    static SavedPlaceCourseSettings from(Environment environment) {
        String value=environment.getProperty("pinpop.saved-place-courses.enabled","false");
        if (!value.equals("true") && !value.equals("false"))
            throw new IllegalArgumentException("pinpop.saved-place-courses.enabled must be exact lowercase true or false");
        boolean dayEnabled=environment.getProperty("pinpop.recommendation.day-itinerary-enabled",Boolean.class,false)
                && environment.getProperty("pinpop.recommendation.enabled",Boolean.class,false);
        return new SavedPlaceCourseSettings(value.equals("true"),dayEnabled);
    }
}
