package com.pinpop.savedplacecourse.bootstrap.database;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

@ApiRuntime
@ConditionalOnProperty(name="pinpop.saved-place-courses.enabled",havingValue="true")
public class SavedPlaceCourseDatabaseBootstrapConfiguration {
    @Bean SavedPlaceCourseSchemaRequirement savedPlaceCourseSchemaRequirement() { return new SavedPlaceCourseSchemaRequirement(); }
}
