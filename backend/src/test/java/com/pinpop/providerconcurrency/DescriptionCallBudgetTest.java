package com.pinpop.providerconcurrency;

import static org.assertj.core.api.Assertions.*;
import java.time.Duration;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.*;
import org.junit.jupiter.api.Test;

class DescriptionCallBudgetTest {
    @Test void legacyConstructorKeepsFifteenAndDescriptionUsesTheSameRouteWithSixteen() {
        var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {});
        for (boolean description : new boolean[] {false, true}) {
            long deadline = System.nanoTime() + Duration.ofMinutes(1).toNanos();
            var command = description ? new RequestAdmissionCommand(ProviderRoute.PLACE_ENRICHMENT, deadline, () -> false,
                    RequestAdmissionCommand.CallBudgetPolicy.MAP_FIRST_DESCRIPTION_V1)
                    : new RequestAdmissionCommand(ProviderRoute.PLACE_ENRICHMENT, deadline, () -> false);
            var granted = (AdmissionResult.Granted) coordinator.acquireRequest(command);
            try (var lease = granted.lease()) {
                assertThat(lease.route()).isEqualTo(ProviderRoute.PLACE_ENRICHMENT);
                for (int i = 0; i < 6; i++) dispatch(coordinator, lease, ProviderStage.TAVILY, deadline);
                for (int i = 0; i < (description ? 10 : 9); i++) dispatch(coordinator, lease, ProviderStage.GEMINI, deadline);
                assertThatThrownBy(() -> coordinator.acquireStage(new StageAdmissionCommand(lease, ProviderStage.GEMINI, deadline, () -> false)))
                        .isInstanceOf(IllegalStateException.class);
            }
        }
    }
    @Test void otherRoutesCannotBorrowTheDescriptionBudget() {
        for (var route : ProviderRoute.values()) if (route != ProviderRoute.PLACE_ENRICHMENT)
            assertThatThrownBy(() -> new RequestAdmissionCommand(route, Long.MAX_VALUE, () -> false,
                    RequestAdmissionCommand.CallBudgetPolicy.MAP_FIRST_DESCRIPTION_V1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new RequestAdmissionCommand(ProviderRoute.PLACE_ENRICHMENT, Long.MAX_VALUE, () -> false).callBudgetPolicy())
                .isEqualTo(RequestAdmissionCommand.CallBudgetPolicy.LEGACY);
    }
    private static void dispatch(ProviderConcurrencyCoordinator coordinator, AdmissionLease request, ProviderStage stage, long deadline) {
        try (var granted = ((StageAdmissionResult.Granted) coordinator.acquireStage(new StageAdmissionCommand(request, stage, deadline, () -> false))).lease()) {
            granted.bindExecutionOwner(); granted.recordDispatch(1); granted.complete("SUCCEEDED", "NONE");
        }
    }
}
