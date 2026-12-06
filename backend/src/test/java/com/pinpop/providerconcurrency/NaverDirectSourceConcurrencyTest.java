package com.pinpop.providerconcurrency;

import static org.assertj.core.api.Assertions.*;

import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation;
import com.pinpop.providerconcurrency.application.service.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;

class NaverDirectSourceConcurrencyTest {
    @Test void explicitSourceRecoveryAllowsExactlyTwoGeminiPostsBeforeUnchangedDiscoveryCaps() {
        try(var coordinator=coordinator();var request=((AdmissionResult.Granted)coordinator.acquireRequest(
                new RequestAdmissionCommand(ProviderRoute.PLACE_RESOLUTION,deadline(),()->false,
                        RequestAdmissionCommand.CallBudgetPolicy.NAVER_SOURCE_RECOVERY_V1,
                        RequestAdmissionCommand.SourceAcquisitionPolicy.NAVER_SOURCE_DIRECT_FIRST))).lease()) {
            approve(coordinator,request);
            try(var gemini=stage(coordinator,request,ProviderStage.GEMINI)) {
                gemini.recordDispatch(1);
                assertThatThrownBy(()->gemini.recordDispatch(1)).isInstanceOf(IllegalStateException.class);
                gemini.recordDispatch(2);
                assertThatThrownBy(()->gemini.recordDispatch(3)).isInstanceOf(IllegalStateException.class);
            }
            coordinator.activateNaverDiscovery(request,NaverDiscoveryMode.SOURCE);
            for(int i=0;i<10;i++)try(var serp=stage(coordinator,request,ProviderStage.NAVER_SERP_DISCOVERY)){serp.recordDispatch(1);}
            for(int i=0;i<30;i++)try(var local=stage(coordinator,request,ProviderStage.NAVER_LOCAL)){local.recordDispatch(1);}
            assertThatThrownBy(()->{try(var local=stage(coordinator,request,ProviderStage.NAVER_LOCAL)){local.recordDispatch(1);}}).isInstanceOf(IllegalStateException.class);
        }
    }
    @Test void directColdAndWarmPathsReachNaverWithActualZeroApifyCalls() {
        for (boolean cacheHit : List.of(false, true)) {
            var observations = new ArrayList<ProviderConcurrencyObservation>();
            try (var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, observations::add)) {
                try (var request = direct(coordinator)) {
                    approve(coordinator, request);
                    assertThatThrownBy(() -> stage(coordinator, request, ProviderStage.APIFY)).isInstanceOf(IllegalStateException.class);
                    assertThatThrownBy(() -> stage(coordinator, request, ProviderStage.KAKAO)).isInstanceOf(IllegalStateException.class);
                    if (cacheHit) cache(coordinator, request);
                    else try (var gemini = stage(coordinator, request, ProviderStage.GEMINI)) { gemini.recordDispatch(1); }
                    coordinator.activateNaverDiscovery(request, NaverDiscoveryMode.SOURCE);
                    try (var local = stage(coordinator, request, ProviderStage.NAVER_LOCAL)) { local.recordDispatch(1); }
                    assertThatThrownBy(() -> stage(coordinator, request, ProviderStage.APIFY)).isInstanceOf(IllegalStateException.class);
                    assertThatThrownBy(() -> stage(coordinator, request, ProviderStage.GEMINI)).isInstanceOf(IllegalStateException.class);
                }
            }
            assertThat(calls(observations, "APIFY")).isEqualTo(0);
            assertThat(calls(observations, "GEMINI")).isEqualTo(cacheHit ? 0 : 1);
            assertThat(calls(observations, "NAVER_LOCAL")).isEqualTo(1);
            assertThat(observations).noneMatch(o -> o.metricName().equals("pinpop.provider.concurrency.cleanup.terminal"));
            assertThat(observations).noneMatch(o -> o.stage().equals("APIFY") && o.state().equals("ACQUIRED"));
        }
    }

    @Test void ocrPhaseConsumesOnlyOnePhysicalCallAcrossAllCaptionPaths() {
        for (int captionCalls : List.of(0, 1, 2)) try (var coordinator = coordinator();
                var request = ocrRequest(coordinator)) {
            approve(coordinator, request);
            if (captionCalls > 0) {
                try (var caption = stage(coordinator, request, ProviderStage.GEMINI)) {
                    for (int ordinal = 1; ordinal <= captionCalls; ordinal++) caption.recordDispatch(ordinal);
                }
            }
            var trigger = captionCalls == 0 ? ProviderConcurrencyCoordinator.SourceOcrTrigger.VERIFIED_EMPTY
                    : ProviderConcurrencyCoordinator.SourceOcrTrigger.NO_SUPPORTED_PLACE;
            assertThat(coordinator.openSourceOcrPhase(request, trigger)).isEqualTo(captionCalls < 2);
            if (captionCalls < 2) {
                assertThat(coordinator.openSourceOcrPhase(request, trigger)).isFalse();
                try (var supplement = stage(coordinator, request, ProviderStage.GEMINI)) {
                    supplement.recordDispatch(1);
                    assertThatThrownBy(() -> supplement.recordDispatch(2)).isInstanceOf(IllegalStateException.class);
                }
                assertThatThrownBy(() -> stage(coordinator, request, ProviderStage.GEMINI))
                        .isInstanceOf(IllegalStateException.class);
            }
            coordinator.activateNaverDiscovery(request, NaverDiscoveryMode.SOURCE);
            try (var local = stage(coordinator, request, ProviderStage.NAVER_LOCAL)) { local.recordDispatch(1); }
        }
    }

    @Test void validatedCaptionCacheCanOpenOcrWithoutReenteringCaptionGemini() {
        try (var coordinator = coordinator(); var request = ocrRequest(coordinator)) {
            approve(coordinator, request);
            cache(coordinator, request);
            assertThat(coordinator.openSourceOcrPhase(request,
                    ProviderConcurrencyCoordinator.SourceOcrTrigger.DECLARED_COUNT_SHORTFALL)).isTrue();
            try (var supplement = stage(coordinator, request, ProviderStage.GEMINI)) { supplement.recordDispatch(1); }
            coordinator.activateNaverDiscovery(request, NaverDiscoveryMode.SOURCE);
        }
    }

    @Test void tikTokShortfallRequiresCompletedCaptionLookupAndUsesTheLastGeminiSlot() {
        var trigger = ProviderConcurrencyCoordinator.SourceOcrTrigger.TIKTOK_VERIFIED_COUNT_SHORTFALL;
        for (int captionCalls : List.of(1, 2)) try (var coordinator = coordinator();
                var request = ocrRequest(coordinator)) {
            approve(coordinator, request);
            try (var caption = stage(coordinator, request, ProviderStage.GEMINI)) {
                for (int ordinal = 1; ordinal <= captionCalls; ordinal++) caption.recordDispatch(ordinal);
            }
            assertThat(coordinator.openSourceOcrPhase(request, trigger)).isFalse();
            coordinator.activateNaverDiscovery(request, NaverDiscoveryMode.SOURCE);
            assertThat(coordinator.openSourceOcrPhase(request, trigger)).isFalse();
            try (var local = stage(coordinator, request, ProviderStage.NAVER_LOCAL)) {
                local.recordDispatch(1);
                assertThat(coordinator.openSourceOcrPhase(request, trigger)).isFalse();
            }
            assertThat(coordinator.openSourceOcrPhase(request, trigger)).isEqualTo(captionCalls == 1);
            if (captionCalls == 1) {
                try (var supplement = stage(coordinator, request, ProviderStage.GEMINI)) {
                    supplement.recordDispatch(1);
                    assertThatThrownBy(() -> supplement.recordDispatch(2)).isInstanceOf(IllegalStateException.class);
                    assertThatThrownBy(() -> stage(coordinator, request, ProviderStage.NAVER_LOCAL))
                            .isInstanceOf(IllegalStateException.class);
                }
                assertThatThrownBy(() -> stage(coordinator, request, ProviderStage.GEMINI)).isInstanceOf(IllegalStateException.class);
                try (var local = stage(coordinator, request, ProviderStage.NAVER_LOCAL)) { local.recordDispatch(1); }
            }
        }
    }

    @Test void emptyInstagramSupplementDoesNotAllowGeminiAfterDiscovery() {
        try (var coordinator = coordinator(); var request = ocrRequest(coordinator)) {
            approve(coordinator, request);
            try (var caption = stage(coordinator, request, ProviderStage.GEMINI)) { caption.recordDispatch(1); }
            assertThat(coordinator.openSourceOcrPhase(request,
                    ProviderConcurrencyCoordinator.SourceOcrTrigger.DECLARED_COUNT_SHORTFALL)).isTrue();
            coordinator.activateNaverDiscovery(request, NaverDiscoveryMode.SOURCE);
            try (var local = stage(coordinator, request, ProviderStage.NAVER_LOCAL)) { local.recordDispatch(1); }
            assertThatThrownBy(() -> stage(coordinator, request, ProviderStage.GEMINI)).isInstanceOf(IllegalStateException.class);
        }
    }

    private static AdmissionLease ocrRequest(ProviderConcurrencyCoordinator coordinator) {
        return ((AdmissionResult.Granted) coordinator.acquireRequest(new RequestAdmissionCommand(
                ProviderRoute.PLACE_RESOLUTION, deadline(), () -> false,
                RequestAdmissionCommand.CallBudgetPolicy.NAVER_SOURCE_RECOVERY_V1,
                RequestAdmissionCommand.SourceAcquisitionPolicy.NAVER_SOURCE_DIRECT_FIRST))).lease();
    }

    @Test void fallbackKeepsRealApifyDispatchAndCleanupBeforeCacheAndNaver() {
        try (var coordinator = coordinator(); var request = direct(coordinator)) {
            try (var apify = stage(coordinator, request, ProviderStage.APIFY)) {
                assertThatThrownBy(() -> approve(coordinator, request)).isInstanceOf(IllegalStateException.class);
                apify.recordDispatch(1);
                assertThatThrownBy(() -> cache(coordinator, request)).isInstanceOf(IllegalStateException.class);
                coordinator.recordCleanupTerminal(request, "SUCCEEDED", "NONE");
            }
            assertThatThrownBy(() -> approve(coordinator, request)).isInstanceOf(IllegalStateException.class);
            cache(coordinator, request);
            coordinator.activateNaverDiscovery(request, NaverDiscoveryMode.SOURCE);
            try (var local = stage(coordinator, request, ProviderStage.NAVER_LOCAL)) { local.recordDispatch(1); }
        }
    }

    @Test void sourceApprovalIsNotAvailableToOtherPoliciesOrRoutes() {
        try (var coordinator = coordinator()) {
            for (ProviderRoute route : ProviderRoute.values()) {
                try (var request = ((AdmissionResult.Granted) coordinator.acquireRequest(
                        new RequestAdmissionCommand(route, deadline(), () -> false))).lease()) {
                    assertThatThrownBy(() -> approve(coordinator, request)).isInstanceOf(IllegalStateException.class);
                }
                if (route != ProviderRoute.PLACE_RESOLUTION)
                    assertThatThrownBy(() -> new RequestAdmissionCommand(route, deadline(), () -> false,
                            RequestAdmissionCommand.CallBudgetPolicy.LEGACY,
                            RequestAdmissionCommand.SourceAcquisitionPolicy.NAVER_SOURCE_DIRECT_FIRST))
                            .isInstanceOf(IllegalArgumentException.class);
            }
        }
    }

    @Test void rejectsPrematureDuplicateForeignAndClosedApprovals() {
        try (var first = coordinator(); var second = coordinator()) {
            var request = direct(first);
            try (request) {
                assertThatThrownBy(() -> stage(first, request, ProviderStage.GEMINI)).isInstanceOf(IllegalStateException.class);
                assertThatThrownBy(() -> cache(first, request)).isInstanceOf(IllegalStateException.class);
                assertThatThrownBy(() -> first.activateNaverDiscovery(request, NaverDiscoveryMode.SOURCE)).isInstanceOf(IllegalStateException.class);
                assertThatThrownBy(() -> approve(second, request)).isInstanceOf(IllegalArgumentException.class);
                approve(first, request);
                assertThatThrownBy(() -> approve(first, request)).isInstanceOf(IllegalStateException.class);
            }
            assertThatThrownBy(() -> approve(first, request)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void cancelledExpiredAndTaskResidualRequestsCannotApproveSource() {
        var time = new AtomicLong(1);
        var cancelled = new AtomicBoolean();
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {}, time::get)) {
            try (var request = ((AdmissionResult.Granted) coordinator.acquireRequest(new RequestAdmissionCommand(
                    ProviderRoute.PLACE_RESOLUTION, 100, cancelled::get, RequestAdmissionCommand.CallBudgetPolicy.LEGACY,
                    RequestAdmissionCommand.SourceAcquisitionPolicy.NAVER_SOURCE_DIRECT_FIRST))).lease()) {
                coordinator.recordRequestTaskSnapshot(request, 1, 1, 1);
                assertThatThrownBy(() -> approve(coordinator, request)).isInstanceOf(IllegalStateException.class);
                coordinator.recordRequestTaskSnapshot(request, 0, 0, 0);
                cancelled.set(true);
                assertThatThrownBy(() -> approve(coordinator, request)).isInstanceOf(CancellationException.class);
                cancelled.set(false); time.set(100);
                assertThatThrownBy(() -> approve(coordinator, request)).isInstanceOf(CancellationException.class);
            }
        }
    }

    @Test void emptyGeminiLeaseDoesNotPretendToBeACompletedModelOrCacheHit() {
        try (var coordinator = coordinator(); var request = direct(coordinator)) {
            approve(coordinator, request);
            try (var ignored = stage(coordinator, request, ProviderStage.GEMINI)) { }
            assertThatThrownBy(() -> coordinator.activateNaverDiscovery(request, NaverDiscoveryMode.SOURCE))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test void queuedApifyWaiterMustLeaveBeforeApprovalAndCannotStartAfterIt() throws Exception {
        var queued = new CountDownLatch(1);
        var checks = new AtomicInteger();
        var cancelWaiter = new AtomicBoolean();
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {}, 1);
             var blocker = direct(coordinator); var request = direct(coordinator);
             var executor = Executors.newSingleThreadExecutor()) {
            try (var held = stage(coordinator, blocker, ProviderStage.APIFY)) {
                Future<StageAdmissionResult> waiting = executor.submit(() -> coordinator.acquireStage(new StageAdmissionCommand(
                        request, ProviderStage.APIFY, deadline(), () -> {
                            if (checks.incrementAndGet() >= 2) queued.countDown();
                            return cancelWaiter.get();
                        })));
                assertThat(queued.await(2, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> approve(coordinator, request)).isInstanceOf(IllegalStateException.class);
                cancelWaiter.set(true);
                assertThat(waiting.get(2, TimeUnit.SECONDS)).isInstanceOf(StageAdmissionResult.Rejected.class);
                approve(coordinator, request);
                assertThatThrownBy(() -> stage(coordinator, request, ProviderStage.APIFY)).isInstanceOf(IllegalStateException.class);
            }
            assertThatThrownBy(() -> stage(coordinator, request, ProviderStage.APIFY)).isInstanceOf(IllegalStateException.class);
            cache(coordinator, request);
            coordinator.activateNaverDiscovery(request, NaverDiscoveryMode.SOURCE);
        }
    }

    private static long calls(List<ProviderConcurrencyObservation> observations, String stage) {
        return observations.stream().filter(o -> o.metricName().equals("pinpop.provider.concurrency.request.calls") && o.stage().equals(stage))
                .mapToLong(ProviderConcurrencyObservation::value).sum();
    }
    private static long deadline() { return System.nanoTime() + TimeUnit.SECONDS.toNanos(5); }
    private static BoundedProviderConcurrencyCoordinator coordinator() {
        return new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {});
    }
    private static AdmissionLease direct(ProviderConcurrencyCoordinator coordinator) {
        return ((AdmissionResult.Granted) coordinator.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PLACE_RESOLUTION,
                deadline(), () -> false, RequestAdmissionCommand.CallBudgetPolicy.LEGACY,
                RequestAdmissionCommand.SourceAcquisitionPolicy.NAVER_SOURCE_DIRECT_FIRST))).lease();
    }
    private static void approve(ProviderConcurrencyCoordinator coordinator, AdmissionLease request) {
        coordinator.recordVerifiedDirectSource(new VerifiedDirectSourceAdmission(request));
    }
    private static void cache(ProviderConcurrencyCoordinator coordinator, AdmissionLease request) {
        coordinator.recordStageBypass(new StageBypassCommand(request, ProviderStage.GEMINI, StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE));
    }
    private static StageLease stage(ProviderConcurrencyCoordinator coordinator, AdmissionLease request, ProviderStage stage) {
        return ((StageAdmissionResult.Granted) coordinator.tryAcquireStage(new StageAdmissionCommand(request, stage, deadline(), () -> false))).lease();
    }
}
