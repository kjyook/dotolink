package com.pinpop.providerconcurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** PET_INTERPRETATION: two active and four waiting per instance, one Gemini exchange, and no head-of-line blocking. */
class PetInterpretationConcurrencyTest {
    static RequestAdmissionCommand pet(Duration wait) {
        long now = System.nanoTime();
        return new RequestAdmissionCommand(ProviderRoute.PET_INTERPRETATION, now + Duration.ofSeconds(12).toNanos(), () -> false,
            RequestAdmissionCommand.CallBudgetPolicy.LEGACY, now + wait.toNanos());
    }

    @Test void twoActiveFourWaitingThenQueueFullAndAWaiterIsGrantedOnRelease() throws Exception {
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> { });
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = (AdmissionResult.Granted) coordinator.acquireRequest(pet(Duration.ofSeconds(2)));
            var second = (AdmissionResult.Granted) coordinator.acquireRequest(pet(Duration.ofSeconds(2)));
            List<CompletableFuture<AdmissionResult>> waiters = new ArrayList<>();
            for (int i = 0; i < 4; i++) waiters.add(CompletableFuture.supplyAsync(() -> coordinator.acquireRequest(pet(Duration.ofSeconds(5))), executor));
            Thread.sleep(200);
            assertThat(waiters).noneMatch(CompletableFuture::isDone);
            assertThat(coordinator.acquireRequest(pet(Duration.ofSeconds(2))))
                .isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.QUEUE_FULL));
            // Another route is not blocked by the full pet route.
            var other = coordinator.acquireRequest(new RequestAdmissionCommand(ProviderRoute.RECOMMENDATION, System.nanoTime() + 5_000_000_000L, () -> false));
            assertThat(other).isInstanceOf(AdmissionResult.Granted.class);
            ((AdmissionResult.Granted) other).lease().close();
            first.lease().close();
            var granted = CompletableFuture.anyOf(waiters.toArray(CompletableFuture[]::new)).get(3, TimeUnit.SECONDS);
            assertThat(granted).isInstanceOf(AdmissionResult.Granted.class);
            second.lease().close();
            for (var waiter : waiters) {
                var result = waiter.get(10, TimeUnit.SECONDS);
                if (result instanceof AdmissionResult.Granted g) g.lease().close();
            }
        }
    }

    @Test void waitingIsBoundedByTheTwoSecondAdmissionDeadline() {
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> { })) {
            var a = (AdmissionResult.Granted) coordinator.acquireRequest(pet(Duration.ofSeconds(2)));
            var b = (AdmissionResult.Granted) coordinator.acquireRequest(pet(Duration.ofSeconds(2)));
            long started = System.nanoTime();
            assertThat(coordinator.acquireRequest(pet(Duration.ofMillis(300)))).isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.DEADLINE_EXCEEDED));
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
            a.lease().close();
            b.lease().close();
        }
        try (var failFast = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST, ignored -> { })) {
            var only = (AdmissionResult.Granted) failFast.acquireRequest(pet(Duration.ofSeconds(2)));
            assertThat(failFast.acquireRequest(pet(Duration.ofSeconds(2)))).isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.QUEUE_FULL));
            only.lease().close();
        }
    }

    @Test void oneLeaseAllowsExactlyOneGeminiExchangeAndNoOtherProvider() {
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> { })) {
            try (AdmissionLease request = ((AdmissionResult.Granted) coordinator.acquireRequest(pet(Duration.ofSeconds(2)))).lease()) {
                for (var stage : new ProviderStage[] {ProviderStage.KAKAO, ProviderStage.APIFY, ProviderStage.NAVER_LOCAL, ProviderStage.TAVILY})
                    assertThatThrownBy(() -> coordinator.acquireStage(new StageAdmissionCommand(request, stage, request.deadlineNanos(), () -> false)))
                        .isInstanceOf(IllegalStateException.class);
                var admitted = coordinator.acquireStage(new StageAdmissionCommand(request, ProviderStage.GEMINI, request.deadlineNanos(), () -> false));
                try (var permit = ((StageAdmissionResult.Granted) admitted).lease()) {
                    permit.bindExecutionOwner();
                    permit.recordDispatch(1);
                    permit.complete("SUCCEEDED", "PROVIDER_TERMINAL");
                }
                assertThatThrownBy(() -> coordinator.acquireStage(new StageAdmissionCommand(request, ProviderStage.GEMINI, request.deadlineNanos(), () -> false)))
                    .isInstanceOf(IllegalStateException.class);
            }
        }
    }
}
