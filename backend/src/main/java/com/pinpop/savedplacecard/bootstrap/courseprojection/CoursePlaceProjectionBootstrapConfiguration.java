package com.pinpop.savedplacecard.bootstrap.courseprojection;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.application.port.in.courseprojection.CoursePlaceProjectionUseCase;
import com.pinpop.savedplacecard.application.service.courseprojection.CoursePlaceProjectionService;
import com.pinpop.savedplacecard.infrastructure.courseprojection.JdbcCoursePlaceProjectionRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;

@ApiRuntime
@ConditionalOnProperty(name="pinpop.saved-place-courses.enabled", havingValue="true")
public class CoursePlaceProjectionBootstrapConfiguration {
    CoursePlaceProjectionUseCase coursePlaceProjectionUseCase(ObjectProvider<JdbcClient> clients) {return configuredCoursePlaceProjectionUseCase(clients,null);}
    @Bean(name="coursePlaceProjectionUseCase") @Lazy
    CoursePlaceProjectionUseCase configuredCoursePlaceProjectionUseCase(ObjectProvider<JdbcClient> clients,ObjectProvider<com.pinpop.savedplacecard.application.service.neutral.NeutralCourseProjectionSupport> neutral) {
        JdbcClient jdbc = clients.getIfUnique();
        if (jdbc == null) throw new IllegalStateException("course projection database unavailable");
        return new CoursePlaceProjectionService(new JdbcCoursePlaceProjectionRepository(jdbc),neutral==null?null:neutral.getIfAvailable());
    }
}
