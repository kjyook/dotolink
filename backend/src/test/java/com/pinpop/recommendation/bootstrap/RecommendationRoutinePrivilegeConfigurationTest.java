package com.pinpop.recommendation.bootstrap;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.RoutinePrivilege;
import com.pinpop.recommendation.application.port.in.MaintainRecommendationPlacesUseCase;
import com.pinpop.recommendation.application.port.out.EmbeddingPort;
import com.pinpop.recommendation.application.port.out.RecommendationStore;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

class RecommendationRoutinePrivilegeConfigurationTest {
    @Test
    void everyRuntimeDeclaresOnlyTheExistingGrantsWithoutActivatingCapabilities() {
        for (String profile : new String[] {"", "api", "worker"}) {
            for (boolean enabled : new boolean[] {false, true}) {
                new ApplicationContextRunner()
                        .withUserConfiguration(RecommendationRoutinePrivilegeConfiguration.class)
                        .withPropertyValues("spring.profiles.active=" + profile,
                                "pinpop.recommendation.enabled=" + enabled,
                                "pinpop.auth.enabled=false")
                        .run(context -> {
                            assertThat(context).hasSingleBean(AuthSchemaRequirement.class)
                                    .doesNotHaveBean(DataSource.class).doesNotHaveBean(JdbcClient.class)
                                    .doesNotHaveBean(MaintainRecommendationPlacesUseCase.class)
                                    .doesNotHaveBean(RecommendationStore.class).doesNotHaveBean(EmbeddingPort.class);
                            var requirement = context.getBean(AuthSchemaRequirement.class);
                            assertThat(requirement.requiredRelations()).isEmpty();
                            assertThat(requirement.requiredMigrationVersions()).isEmpty();
                            assertThat(requirement.requiredRoutinePrivileges()).containsExactly(
                                    new RoutinePrivilege("public", "cosine_distance", "vector, vector", "EXECUTE", "39"),
                                    new RoutinePrivilege("public", "vector_in", "cstring, oid, integer", "EXECUTE", "39"),
                                    new RoutinePrivilege("public", "vector_out", "vector", "EXECUTE", "39"),
                                    new RoutinePrivilege("public", "vector", "vector, integer, boolean", "EXECUTE", "39"));
                        });
            }
        }
    }
}
