package com.pinpop.savedplacecourse.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import javax.sql.DataSource;
import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase;
import com.pinpop.savedplacecourse.application.port.in.SavedPlaceCourseUseCase;
import com.pinpop.savedplacecourse.bootstrap.database.SavedPlaceCourseSchemaRequirement;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

final class CourseRuntimeBoundaryAssertions {
    private CourseRuntimeBoundaryAssertions() { }
    static void assertWorker(ConfigurableApplicationContext context,RequestMappingHandlerMapping mappings,boolean authOperations) {
        assertThat(mappings.getHandlerMethods().keySet().stream().flatMap(mapping -> mapping.getPatternValues().stream()))
            .noneMatch(path -> path.startsWith("/api/v1/saved-place-courses")||path.startsWith("/api/v1/saved-place-schedules"));
        assertThat(context.getBeansOfType(SavedPlaceCourseUseCase.class)).isEmpty();
        assertThat(context.getBeansOfType(CoursePlaceProjectionUseCase.class)).isEmpty();
        assertThat(context.getBeansOfType(SavedPlaceCourseSchemaRequirement.class)).isEmpty();
        for(String name:context.getBeanDefinitionNames()) {
            Class<?> type=context.getType(name,false);
            if(type!=null&&!type.getName().contains("IsolationTest"))assertThat(type.getName()).doesNotStartWith("com.pinpop.savedplacecourse.")
                .doesNotContain("com.pinpop.savedplacecard.bootstrap.courseprojection.");
        }
        assertThat(context.getBeansOfType(DataSource.class)).hasSize(authOperations?1:0);
    }
}
