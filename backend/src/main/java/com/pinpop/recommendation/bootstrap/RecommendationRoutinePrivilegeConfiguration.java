package com.pinpop.recommendation.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

/** Inert contribution in both runtimes; creates no database or recommendation graph. */
@Component
public final class RecommendationRoutinePrivilegeConfiguration {

    @Bean
    RecommendationRoutinePrivilegeRequirement recommendationRoutinePrivilegeRequirement() {
        return new RecommendationRoutinePrivilegeRequirement();
    }
}
