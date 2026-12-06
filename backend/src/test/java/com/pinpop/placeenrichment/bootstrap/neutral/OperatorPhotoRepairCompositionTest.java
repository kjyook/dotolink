package com.pinpop.placeenrichment.bootstrap.neutral;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.placeenrichment.api.OperatorPhotoRepairController;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentAdmissionPort;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.auth.bootstrap.security.AuthSecurityBootstrapConfiguration;
import com.pinpop.placeenrichment.application.port.in.photorepair.OperatorPhotoRepairUseCase;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcOperatorPhotoRepairStore;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcSharedEnrichmentStore;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.env.MockEnvironment;

class OperatorPhotoRepairCompositionTest {
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"false", "true"})
    void apiCompositionRegistersControllerOnlyWhenPhotoRepairIsEnabled(String flag) {
        var environment = new MockEnvironment();
        if (flag != null) environment.setProperty("pinpop.place-photo-repair-ops.enabled", flag);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.setEnvironment(environment);
            context.register(NaverDirectEnrichmentApiConfiguration.class);
            context.refresh();
            assertThat(context.getBeansOfType(OperatorPhotoRepairController.class))
                    .hasSize("true".equals(flag) ? 1 : 0);
        }
    }

    @Test void photoOnlyCompositionDoesNotNeedTheLegacyOperatorBeanAndRejectsInvalidAllowlist() {
        UUID actor = UUID.randomUUID();
        var settings = new MockEnvironment()
                .withProperty("pinpop.place-photo-repair-ops.enabled", "true")
                .withProperty("pinpop.place-photo-repair-ops.allowed-user-ids", actor + ",malformed");
        try (var context = new AnnotationConfigApplicationContext()) {
            context.setEnvironment(settings.withProperty("pinpop.auth.enabled", "true")
                    .withProperty("pinpop.auth.serving-enabled", "true"));
            context.registerBean(JdbcClient.class, () -> mock(JdbcClient.class));
            context.register(AuthSecurityBootstrapConfiguration.PhotoOnlyAuthorityConfiguration.class);
            context.refresh();
            var service = new NaverDirectEnrichmentApiConfiguration.Composition().operatorPhotoRepair(
                    mock(JdbcOperatorPhotoRepairStore.class), mock(JdbcSharedEnrichmentStore.class),
                    mock(SharedEnrichmentConfiguration.class), mock(ReadSharedPlaceInputUseCase.class),
                    mock(NeutralEnrichmentAdmissionPort.class), mock(NeutralEnrichmentTransactions.class),
                    mock(JdbcTransactionManager.class), context.getBean(OperatorAuthority.class), settings);

            assertThat(NaverDirectEnrichmentApiConfiguration.Composition.photoOperators(actor.toString())).containsExactly(actor);
            assertThatThrownBy(() -> service.list(actor, null))
                    .isInstanceOfSatisfying(OperatorPhotoRepairUseCase.Rejected.class,
                            failure -> assertThat(failure.failure()).isEqualTo(OperatorPhotoRepairUseCase.Failure.FORBIDDEN));
        }
    }

    @Test void workerDoesNotComposePhotoOnlyAuthorityEvenIfTheFlagsAreSet() {
        try (var context = new AnnotationConfigApplicationContext()) {
            var environment = new MockEnvironment().withProperty("pinpop.auth.enabled", "true")
                    .withProperty("pinpop.auth.serving-enabled", "true")
                    .withProperty("pinpop.place-photo-repair-ops.enabled", "true");
            environment.setActiveProfiles("worker");
            context.setEnvironment(environment);
            context.register(AuthSecurityBootstrapConfiguration.PhotoOnlyAuthorityConfiguration.class);
            context.refresh();
            assertThat(context.getBeansOfType(OperatorAuthority.class)).isEmpty();
        }
    }

    @Test void disabledWebAuthDoesNotRequireAPhotoOperatorDatabaseBinding() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.setEnvironment(new MockEnvironment().withProperty("pinpop.auth.enabled", "true")
                    .withProperty("pinpop.auth.serving-enabled", "false")
                    .withProperty("pinpop.place-photo-repair-ops.enabled", "true"));
            context.register(AuthSecurityBootstrapConfiguration.PhotoOnlyAuthorityConfiguration.class);
            context.refresh();
            assertThat(context.getBeansOfType(OperatorAuthority.class)).isEmpty();
        }
    }

}
