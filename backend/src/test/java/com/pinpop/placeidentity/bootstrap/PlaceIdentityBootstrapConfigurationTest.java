package com.pinpop.placeidentity.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import static org.assertj.core.api.Assertions.*;

class PlaceIdentityBootstrapConfigurationTest {
    @Test void apiWorkerAndDefaultEachExposeOnePureRequirementWithoutJdbcOrProducer() {
        for (String profile : new String[]{"api", "worker", ""}) {
            try (var context = new AnnotationConfigApplicationContext()) {
                if (!profile.isEmpty()) context.getEnvironment().setActiveProfiles(profile);
                context.register(PlaceIdentityDatabaseBootstrapConfiguration.class, PlaceIdentityWorkerDatabaseBootstrapConfiguration.class);
                context.refresh();
                assertThat(context.getBeansOfType(PlaceIdentitySchemaRequirement.class)).hasSize(1);
                assertThat(context.getBeansOfType(javax.sql.DataSource.class)).isEmpty();
            }
        }
    }
}
