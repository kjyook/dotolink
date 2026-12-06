package com.pinpop.apifycapacity.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import javax.sql.DataSource;

import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;

class CapacityRoutinePrivilegeConfigurationTest {
    @ParameterizedTest
    @ValueSource(strings = { "none", "api", "worker" })
    void contributionIsInertAndFlagIndependentInEveryRole(String profile) {
        for (int flags = 0; flags < 32; flags++) {
            new ApplicationContextRunner()
                    .withInitializer(context -> {
                        context.getEnvironment().setActiveProfiles(
                                profile.equals("none") ? new String[0] : new String[] { profile });
                        // Use Spring's production stereotype/profile discovery without creating
                        // unrelated capacity graphs or registering the abstract parent directly.
                        var scanner = new ClassPathBeanDefinitionScanner(
                                (BeanDefinitionRegistry) context.getBeanFactory(), true,
                                context.getEnvironment(), context);
                        scanner.setResourcePattern("CapacityRoutinePrivilegeConfiguration$*.class");
                        scanner.scan("com.pinpop.apifycapacity.bootstrap");
                    })
                    .withPropertyValues(
                            "pinpop.apify-capacity.enabled=" + ((flags & 1) != 0),
                            "pinpop.paid-extraction.enabled=" + ((flags & 2) != 0),
                            "pinpop.extraction-jobs.enabled=" + ((flags & 4) != 0),
                            "pinpop.extraction-jobs.worker-enabled=" + ((flags & 8) != 0),
                            "pinpop.auth.enabled=" + ((flags & 16) != 0),
                            "pinpop.auth.serving-enabled=" + (!profile.equals("worker") && !profile.equals("none") && (flags & 16) != 0),
                            "pinpop.auth.kakao.unlink-ingress-enabled=false",
                            "pinpop.auth.operations-enabled=" + (profile.equals("worker") && (flags & 16) != 0))
                    .run(context -> {
                        assertThat(context).hasNotFailed().hasSingleBean(AuthSchemaRequirement.class)
                                .doesNotHaveBean(DataSource.class).doesNotHaveBean(SharedRunCapacity.class)
                                .doesNotHaveBean(ProviderConcurrencyCoordinator.class);
                        assertThat(context).hasSingleBean(CapacityRoutinePrivilegeConfiguration.class);
                        assertThat(context.getBean(CapacityRoutinePrivilegeConfiguration.class))
                                .isExactlyInstanceOf(profile.equals("worker")
                                        ? CapacityRoutinePrivilegeConfiguration.Worker.class
                                        : CapacityRoutinePrivilegeConfiguration.Api.class);
                        var requirement = context.getBean(AuthSchemaRequirement.class);
                        assertThat(requirement.requiredRelations()).isEmpty();
                        assertThat(requirement.requiredMigrationVersions()).isEmpty();
                        assertThat(requirement.requiredRoutinePrivileges()).containsExactly(
                                new AuthSchemaRequirement.RoutinePrivilege(
                                        "pinpop", "prune_released_apify_run_permits", "", "EXECUTE", "23"));
                    });
        }
    }
}
