package com.pinpop.savedplacecourse.bootstrap;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class SavedPlaceCourseSettingsTest {
    @Test void dayCreationDefaultsOffAndRequiresBothRecommendationFlags() {
        var env=new MockEnvironment().withProperty("pinpop.saved-place-courses.enabled","true");
        assertThat(SavedPlaceCourseSettings.from(env).dayCreationEnabled()).isFalse();
        env.withProperty("pinpop.recommendation.day-itinerary-enabled","true");
        assertThat(SavedPlaceCourseSettings.from(env).dayCreationEnabled()).isFalse();
        env.withProperty("pinpop.recommendation.enabled","true");
        assertThat(SavedPlaceCourseSettings.from(env).dayCreationEnabled()).isTrue();
    }
    @Test void defaultOffAndExactLowercaseFlagAreTheOnlyAcceptedValues() {
        assertThat(SavedPlaceCourseSettings.from(new MockEnvironment()).enabled()).isFalse();
        assertThat(SavedPlaceCourseSettings.from(new MockEnvironment().withProperty("pinpop.saved-place-courses.enabled","true")).enabled()).isTrue();
        for(String value:new String[]{"TRUE","True","1"," true","false ",""})
            assertThatThrownBy(() -> SavedPlaceCourseSettings.from(new MockEnvironment().withProperty("pinpop.saved-place-courses.enabled",value))).isInstanceOf(IllegalArgumentException.class);
    }
}
