package com.pinpop.providerconcurrency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.StageBypassCommand;
import com.pinpop.providerconcurrency.application.port.in.StageBypassReason;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation;
import org.junit.jupiter.api.Test;

class BoundedProviderConcurrencyCoordinatorTest {

	private static final long TEST_DEADLINE = Duration.ofSeconds(5).toNanos();

    @Test
    void sharedAdmissionWaitDoesNotShortenGrantedLifetime() {
        var clock = new AtomicLong(100);
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(
                ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {}, clock::get)) {
            try (var lease = grant(coordinator.acquireRequest(new RequestAdmissionCommand(
                    ProviderRoute.PREVIEW, 1000, () -> false,
                    RequestAdmissionCommand.CallBudgetPolicy.LEGACY, 200)))) {
                clock.set(201);
                assertThat(lease.deadlineNanos()).isEqualTo(1000);
                try (var stage = grant(coordinator.acquireStage(new StageAdmissionCommand(
                        lease, ProviderStage.APIFY, 900, () -> false)))) {
                    stage.recordDispatch(1);
                    coordinator.recordCleanupTerminal(lease, "SUCCEEDED", "PROVIDER_TERMINAL");
                }
            }
            assertThat(coordinator.acquireRequest(new RequestAdmissionCommand(
                    ProviderRoute.PREVIEW, 1000, () -> false,
                    RequestAdmissionCommand.CallBudgetPolicy.LEGACY, 200)))
                    .isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.DEADLINE_EXCEEDED));
            assertThat(new RequestAdmissionCommand(ProviderRoute.PREVIEW, 1000, () -> false).waitDeadlineNanos())
                    .isEqualTo(1000);
        }
    }

    @Test
    void balancedGeminiFourIsSharedByExtractionAndEnrichment() {
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(
                ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {},
                com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity.BALANCED)) {
            var requests = new ArrayList<AdmissionLease>();
            var stages = new ArrayList<com.pinpop.providerconcurrency.application.port.in.StageLease>();
            try {
                for (int index = 0; index < 5; index++) {
                    AdmissionLease lease;
                    if (index % 2 == 0) lease = readyForGemini(coordinator);
                    else {
                        lease = grant(coordinator.acquireRequest(request(ProviderRoute.PLACE_ENRICHMENT)));
                        try (var source = grant(coordinator.acquireStage(stage(lease, ProviderStage.TAVILY)))) {
                            source.recordDispatch(1);
                        }
                    }
                    requests.add(lease);
                    var result = coordinator.tryAcquireStage(stage(lease, ProviderStage.GEMINI));
                    if (index < 4) stages.add(grant(result));
                    else assertThat(result).isEqualTo(new StageAdmissionResult.Rejected(AdmissionOutcome.QUEUE_FULL));
                }
                stages.removeFirst().close();
                stages.add(grant(coordinator.tryAcquireStage(stage(requests.getLast(), ProviderStage.GEMINI))));
            } finally {
                stages.forEach(com.pinpop.providerconcurrency.application.port.in.StageLease::close);
                requests.forEach(AdmissionLease::close);
            }
        }
    }

    @Test void devWorkerCanHoldEightDirectNaverPermitsAndReleaseAllOfThem(){
        try(var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{},
            com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity.DEV_BALANCED)){
            var requests=new ArrayList<AdmissionLease>();var stages=new ArrayList<com.pinpop.providerconcurrency.application.port.in.StageLease>();
            try{
                for(int i=0;i<8;i++){var lease=grant(coordinator.acquireRequest(new RequestAdmissionCommand(
                    ProviderRoute.PLACE_ENRICHMENT,System.nanoTime()+TEST_DEADLINE,()->false,
                    RequestAdmissionCommand.CallBudgetPolicy.NAVER_DIRECT_ENRICHMENT_V1)));requests.add(lease);
                    stages.add(grant(coordinator.tryAcquireStage(stage(lease,ProviderStage.NAVER_DIRECT_HTTP))));}
                assertThat(stages).hasSize(8);
            }finally{stages.forEach(com.pinpop.providerconcurrency.application.port.in.StageLease::close);requests.forEach(AdmissionLease::close);}
        }
    }
    @Test
    void devWorkerSharesEightGeminiPermitsAcrossFourExtractionsAndFourEnrichments() {
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(
                ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {},
                com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity.DEV_BALANCED)) {
            var requests = new ArrayList<AdmissionLease>();
            var stages = new ArrayList<com.pinpop.providerconcurrency.application.port.in.StageLease>();
            try {
                for (int i = 0; i < 8; i++) {
                    var lease = i % 2 == 0 ? readyForGemini(coordinator)
                            : grant(coordinator.acquireRequest(request(ProviderRoute.PLACE_ENRICHMENT)));
                    requests.add(lease);
                    if (i % 2 != 0) {
                        try (var source = grant(coordinator.acquireStage(stage(lease, ProviderStage.TAVILY)))) {
                            source.recordDispatch(1);
                        }
                    }
                    var gemini = grant(coordinator.tryAcquireStage(stage(lease, ProviderStage.GEMINI)));
                    stages.add(gemini);
                    gemini.recordDispatch(1);
                }
                long now = System.nanoTime();
                assertThat(coordinator.acquireRequest(new RequestAdmissionCommand(
                        ProviderRoute.PLACE_ENRICHMENT, now + 1_000_000_000L, () -> false,
                        RequestAdmissionCommand.CallBudgetPolicy.LEGACY, now + 1_000_000L)))
                        .isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.DEADLINE_EXCEEDED));
            } finally {
                stages.forEach(com.pinpop.providerconcurrency.application.port.in.StageLease::close);
                requests.forEach(AdmissionLease::close);
            }
        }
    }

	@Test
	void nativeCallLedgerKeepsLegacyOrderAndOmitsUnrelatedEnrichmentStages() {
		var observations = new RecordingObservations();
		var coordinator = coordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, observations);
		for (ProviderRoute route : ProviderRoute.values()) {
			grant(coordinator.acquireRequest(request(route))).close();
			var stages = observations.values.stream()
					.filter(value -> value.metricName().equals("pinpop.provider.concurrency.request.calls")
							&& value.route().equals(route.name()))
					.map(ProviderConcurrencyObservation::stage).toList();
			assertThat(stages).containsExactlyElementsOf(route == ProviderRoute.PLACE_ENRICHMENT
					? List.of("GEMINI", "TAVILY") : List.of("APIFY", "GEMINI", "KAKAO"));
		}
		coordinator.close();
	}

	@Test
	void enrichmentUsesRealTavilyAndGeminiPermitsWithoutRelaxingLegacyRoutes() {
		var coordinator = coordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, new RecordingObservations());
		try (var lease = grant(coordinator.acquireRequest(request(ProviderRoute.PLACE_ENRICHMENT)))) {
			assertThatThrownBy(() -> coordinator.tryAcquireStage(stage(lease, ProviderStage.GEMINI)))
					.isInstanceOf(IllegalStateException.class);
			assertThatThrownBy(() -> coordinator.tryAcquireStage(stage(lease, ProviderStage.APIFY)))
					.isInstanceOf(IllegalStateException.class);
			for (int phase = 0; phase < 6; phase++) {
				try (var source = grant(coordinator.tryAcquireStage(stage(lease, ProviderStage.TAVILY)))) {
					source.recordDispatch(1);
				}
				for (int recovery = 0; recovery < (phase < 3 ? 3 : 0); recovery++) {
					try (var model = grant(coordinator.tryAcquireStage(stage(lease, ProviderStage.GEMINI)))) {
						model.recordDispatch(1);
					}
				}
			}
			assertThatThrownBy(() -> coordinator.tryAcquireStage(stage(lease, ProviderStage.GEMINI)))
					.isInstanceOf(IllegalStateException.class);
			assertThatThrownBy(() -> coordinator.tryAcquireStage(stage(lease, ProviderStage.TAVILY)))
					.isInstanceOf(IllegalStateException.class);
		}
		try (var legacy = grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)))) {
			assertThatThrownBy(() -> coordinator.tryAcquireStage(stage(legacy, ProviderStage.TAVILY)))
					.isInstanceOf(IllegalStateException.class);
			assertThatThrownBy(() -> coordinator.tryAcquireStage(stage(legacy, ProviderStage.GEMINI)))
					.isInstanceOf(IllegalStateException.class);
		}
		coordinator.close();
	}

	@Test
	void modeParserAcceptsOnlyTheTwoExactRuntimeValues() {
		assertThat(ProviderConcurrencyMode.parse("provider-scoped"))
				.isEqualTo(ProviderConcurrencyMode.PROVIDER_SCOPED);
		assertThat(ProviderConcurrencyMode.parse("current-global-fail-fast"))
				.isEqualTo(ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST);
		assertThatThrownBy(() -> ProviderConcurrencyMode.parse("PROVIDER-SCOPED"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> ProviderConcurrencyMode.parse(" provider-scoped"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> ProviderConcurrencyMode.parse(""))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void providerScopedAdmissionIsN8Q8FifoAndNeverBarges() throws Exception {
		RecordingObservations observations = new RecordingObservations();
		var coordinator = coordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, observations);
		List<AdmissionLease> active = new ArrayList<>();
		for (int index = 0; index < 8; index++) {
			active.add(grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW))));
		}

		List<Integer> grantOrder = Collections.synchronizedList(new ArrayList<>());
		try (ExecutorService callers = Executors.newFixedThreadPool(8)) {
			List<Future<AdmissionLease>> waiters = new ArrayList<>();
			for (int index = 0; index < 8; index++) {
				int ordinal = index;
				waiters.add(callers.submit(() -> {
					AdmissionLease lease = grant(coordinator.acquireRequest(
							request(ProviderRoute.PLACE_RESOLUTION)));
					grantOrder.add(ordinal);
					return lease;
				}));
				observations.awaitAdmissionDepth(index + 1);
			}

			AdmissionResult overflow = coordinator.acquireRequest(request(ProviderRoute.PREVIEW));
			assertThat(overflow).isEqualTo(
					new AdmissionResult.Rejected(AdmissionOutcome.QUEUE_FULL));

			List<AdmissionLease> queued = new ArrayList<>();
			for (int index = 0; index < 8; index++) {
				active.get(index).close();
				queued.add(waiters.get(index).get(1, TimeUnit.SECONDS));
			}
			assertThat(grantOrder).containsExactly(0, 1, 2, 3, 4, 5, 6, 7);
			queued.forEach(AdmissionLease::close);
		}
		coordinator.close();
	}

	@Test
	void rollbackModeIsTheExactN1Q0FailFastControl() {
		var coordinator = coordinator(
				ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST, new RecordingObservations());
		AdmissionLease first = grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)));
		assertThat(coordinator.acquireRequest(request(ProviderRoute.PLACE_RESOLUTION)))
				.isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.QUEUE_FULL));
		first.close();
		AdmissionLease next = grant(coordinator.acquireRequest(request(ProviderRoute.PLACE_RESOLUTION)));
		next.close();
		coordinator.close();
	}

	@Test
	void providerCapsAndStageOrderAreFailClosedWithoutHoldAndWait() {
		var coordinator = coordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, new RecordingObservations());
		AdmissionLease first = grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)));
		AdmissionLease second = grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)));
		AdmissionLease third = grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)));
		AdmissionLease fourth = grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)));

		var firstApify = grant(coordinator.tryAcquireStage(stage(first, ProviderStage.APIFY)));
		var secondApify = grant(coordinator.tryAcquireStage(stage(second, ProviderStage.APIFY)));
		assertThat(coordinator.tryAcquireStage(stage(third, ProviderStage.APIFY)))
				.isEqualTo(new StageAdmissionResult.Rejected(AdmissionOutcome.QUEUE_FULL));
		assertThatThrownBy(() -> coordinator.acquireStage(stage(first, ProviderStage.GEMINI)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("cannot wait");

		firstApify.recordDispatch(1);
		coordinator.recordCleanupTerminal(first, "SUCCEEDED", "PROVIDER_TERMINAL");
		firstApify.close();
		firstApify.close();
		var thirdApify = grant(coordinator.tryAcquireStage(stage(third, ProviderStage.APIFY)));
		assertThat(coordinator.tryAcquireStage(stage(fourth, ProviderStage.APIFY)))
				.isEqualTo(new StageAdmissionResult.Rejected(AdmissionOutcome.QUEUE_FULL));
		thirdApify.close();
		secondApify.close();
		try (var firstGemini = grant(coordinator.tryAcquireStage(stage(first, ProviderStage.GEMINI)))) {
			firstGemini.recordDispatch(1);
		}
		try (var firstKakao = grant(coordinator.tryAcquireStage(stage(first, ProviderStage.KAKAO)))) {
			firstKakao.recordDispatch(1);
		}
		assertThatThrownBy(() -> coordinator.tryAcquireStage(stage(fourth, ProviderStage.GEMINI)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("order");

		first.close();
		second.close();
		third.close();
		fourth.close();
		coordinator.close();
	}

	@Test
	void validatedSourceContextCacheBypassAdvancesGeminiOrderWithoutAProviderCall() {
		RecordingObservations observations = new RecordingObservations();
		var coordinator = coordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, observations);
		AdmissionLease request = readyForGemini(coordinator);

		assertThatThrownBy(() -> coordinator.tryAcquireStage(
				stage(request, ProviderStage.KAKAO)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("order");
		coordinator.recordStageBypass(new StageBypassCommand(
				request,
				ProviderStage.GEMINI,
				StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE));
		assertThatThrownBy(() -> coordinator.recordStageBypass(new StageBypassCommand(
				request,
				ProviderStage.GEMINI,
				StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("order");

		try (var kakao = grant(coordinator.tryAcquireStage(
				stage(request, ProviderStage.KAKAO)))) {
			kakao.recordDispatch(1);
		}
		request.close();

		assertThat(observations.hasValue(
				"pinpop.provider.concurrency.request.calls", "GEMINI", 0)).isTrue();
		assertThat(observations.count(
				"pinpop.provider.concurrency.stage.execution", "GEMINI")).isZero();
		coordinator.close();
	}

	@Test
	void validatedSourceContextCacheBypassRejectsWrongRouteAndActiveStage() {
		var coordinator = coordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, new RecordingObservations());
		AdmissionLease wrongOrder = grant(coordinator.acquireRequest(
				request(ProviderRoute.PLACE_RESOLUTION)));
		assertThatThrownBy(() -> coordinator.recordStageBypass(new StageBypassCommand(
				wrongOrder,
				ProviderStage.KAKAO,
				StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("unsupported");
		assertThatThrownBy(() -> coordinator.recordStageBypass(new StageBypassCommand(
				wrongOrder,
				ProviderStage.GEMINI,
				StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("order");
		wrongOrder.close();

		AdmissionLease preview = grant(coordinator.acquireRequest(
				request(ProviderRoute.PREVIEW)));
		try (var apify = grant(coordinator.tryAcquireStage(
				stage(preview, ProviderStage.APIFY)))) {
			apify.recordDispatch(1);
			coordinator.recordCleanupTerminal(preview, "SUCCEEDED", "PROVIDER_TERMINAL");
		}
		assertThatThrownBy(() -> coordinator.recordStageBypass(new StageBypassCommand(
				preview,
				ProviderStage.GEMINI,
				StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("place resolution");
		preview.close();

		AdmissionLease active = grant(coordinator.acquireRequest(
				request(ProviderRoute.PLACE_RESOLUTION)));
		var apify = grant(coordinator.tryAcquireStage(stage(active, ProviderStage.APIFY)));
		apify.recordDispatch(1);
		coordinator.recordCleanupTerminal(active, "SUCCEEDED", "PROVIDER_TERMINAL");
		assertThatThrownBy(() -> coordinator.recordStageBypass(new StageBypassCommand(
				active,
				ProviderStage.GEMINI,
				StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("no active provider stage");
		apify.close();
		active.close();
		coordinator.close();
	}

	@Test
	void stageDeadlineCannotOutliveTheOwningRequestDeadline() {
		AtomicLong clock = new AtomicLong();
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED,
				observation -> { },
				clock::get);
		AdmissionLease request = grant(coordinator.acquireRequest(
				new RequestAdmissionCommand(ProviderRoute.PREVIEW, 100, () -> false)));

		clock.set(101);
		assertThat(coordinator.acquireStage(new StageAdmissionCommand(
				request, ProviderStage.APIFY, 1_000, () -> false, 101)))
				.isEqualTo(new StageAdmissionResult.Rejected(
						AdmissionOutcome.DEADLINE_EXCEEDED));

		request.close();
		coordinator.close();
	}

	@Test
	void apifyWaitersAreFifoAndARequestCannotCloseAroundItsQueuedStage()
			throws Exception {
		var coordinator = coordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, new RecordingObservations());
		AdmissionLease first = grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)));
		AdmissionLease second = grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)));
		AdmissionLease third = grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)));
		AdmissionLease fourth = grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)));
		var firstStage = grant(coordinator.acquireStage(stage(first, ProviderStage.APIFY)));
		var secondStage = grant(coordinator.acquireStage(stage(second, ProviderStage.APIFY)));
		try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
			QueueProbe thirdProbe = new QueueProbe();
			Future<StageAdmissionResult> thirdWaiter = callers.submit(
					() -> coordinator.acquireStage(waitingStage(
							third, ProviderStage.APIFY, deadline(), thirdProbe)));
			thirdProbe.awaitQueued();
			QueueProbe fourthProbe = new QueueProbe();
			Future<StageAdmissionResult> fourthWaiter = callers.submit(
					() -> coordinator.acquireStage(waitingStage(
							fourth, ProviderStage.APIFY, deadline(), fourthProbe)));
			fourthProbe.awaitQueued();

			assertThatThrownBy(third::close)
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("provider waiter");
			firstStage.close();
			var thirdStage = grant(thirdWaiter.get(1, TimeUnit.SECONDS));
			assertThat(fourthWaiter.isDone()).isFalse();
			thirdStage.close();
			var fourthStage = grant(fourthWaiter.get(1, TimeUnit.SECONDS));
			fourthStage.close();
		}
		secondStage.close();
		first.close();
		second.close();
		third.close();
		fourth.close();
		coordinator.close();
	}

	@Test
	void cancelledGeminiWaiterIsRemovedWithCallZeroBeforeTheNextGrant()
			throws Exception {
		RecordingObservations observations = new RecordingObservations();
		var coordinator = coordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, observations);
		AdmissionLease first = readyForGemini(coordinator);
		AdmissionLease second = readyForGemini(coordinator);
		AdmissionLease waiting = readyForGemini(coordinator);
		var firstStage = grant(coordinator.acquireStage(stage(first, ProviderStage.GEMINI)));
		var secondStage = grant(coordinator.acquireStage(stage(second, ProviderStage.GEMINI)));
		QueueProbe cancelled = new QueueProbe();
		try (ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor()) {
			Future<StageAdmissionResult> result = caller.submit(() -> coordinator.acquireStage(
					waitingStage(waiting, ProviderStage.GEMINI, deadline(), cancelled)));
			cancelled.awaitQueued();
			cancelled.cancel();
			assertThat(result.get(1, TimeUnit.SECONDS))
					.isEqualTo(new StageAdmissionResult.Rejected(AdmissionOutcome.CANCELLED));
		}
		assertThat(observations.hasRemoval("GEMINI", "CANCELLED", "REQUEST_CANCELLED"))
				.isTrue();
		firstStage.close();
		secondStage.close();
		first.close();
		second.close();
		waiting.close();
		coordinator.close();
	}

	@Test
	void geminiWaitersRemainBoundedByAdmissionAndGrantInStrictFifoOrder()
			throws Exception {
		var coordinator = coordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, new RecordingObservations());
		List<AdmissionLease> requests = new ArrayList<>();
		for (int index = 0; index < 8; index++) {
			requests.add(readyForGemini(coordinator));
		}
		var first = grant(coordinator.acquireStage(stage(requests.get(0), ProviderStage.GEMINI)));
		var second = grant(coordinator.acquireStage(stage(requests.get(1), ProviderStage.GEMINI)));
		List<Integer> order = Collections.synchronizedList(new ArrayList<>());
		try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
			List<Future<com.pinpop.providerconcurrency.application.port.in.StageLease>> waiters =
					new ArrayList<>();
			for (int index = 2; index < 8; index++) {
				int ordinal = index;
				QueueProbe probe = new QueueProbe();
				Future<com.pinpop.providerconcurrency.application.port.in.StageLease> waiter =
						callers.submit(() -> {
							var lease = grant(coordinator.acquireStage(
									waitingStage(requests.get(ordinal), ProviderStage.GEMINI,
											deadline(), probe)));
							order.add(ordinal);
							return lease;
						});
				probe.awaitQueued();
				waiters.add(waiter);
			}
			first.close();
			for (Future<com.pinpop.providerconcurrency.application.port.in.StageLease> waiter
					: waiters) {
				waiter.get(1, TimeUnit.SECONDS).close();
			}
		}
		assertThat(order).containsExactly(2, 3, 4, 5, 6, 7);
		second.close();
		requests.forEach(AdmissionLease::close);
		coordinator.close();
	}

	@Test
	void geminiDeadlineAndInterruptRemoveTheExactWaiterWithoutACall()
			throws Exception {
		RecordingObservations observations = new RecordingObservations();
		var coordinator = coordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, observations);
		AdmissionLease first = readyForGemini(coordinator);
		AdmissionLease second = readyForGemini(coordinator);
		AdmissionLease deadlineRequest = readyForGemini(coordinator);
		AdmissionLease interruptedRequest = readyForGemini(coordinator);
		var firstStage = grant(coordinator.acquireStage(stage(first, ProviderStage.GEMINI)));
		var secondStage = grant(coordinator.acquireStage(stage(second, ProviderStage.GEMINI)));
		try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
			QueueProbe deadlineProbe = new QueueProbe();
			Future<StageAdmissionResult> deadlineWaiter = callers.submit(() ->
					coordinator.acquireStage(waitingStage(
							deadlineRequest,
							ProviderStage.GEMINI,
							System.nanoTime() + Duration.ofMillis(30).toNanos(),
							deadlineProbe)));
			deadlineProbe.awaitQueued();
			assertThat(deadlineWaiter.get(1, TimeUnit.SECONDS))
					.isEqualTo(new StageAdmissionResult.Rejected(
							AdmissionOutcome.DEADLINE_EXCEEDED));
			QueueProbe interruptedProbe = new QueueProbe();
			Future<StageAdmissionResult> interruptedWaiter = callers.submit(() ->
					coordinator.acquireStage(waitingStage(
							interruptedRequest, ProviderStage.GEMINI,
							deadline(), interruptedProbe)));
			interruptedProbe.awaitQueued();
			assertThat(interruptedWaiter.cancel(true)).isTrue();
			observations.awaitRemoval("GEMINI", "CANCELLED", "REQUEST_CANCELLED");
		}
		assertThat(observations.hasRemoval(
				"GEMINI", "DEADLINE_EXPIRED", "REQUEST_DEADLINE_EXCEEDED")).isTrue();
		firstStage.close();
		secondStage.close();
		first.close();
		second.close();
		deadlineRequest.close();
		interruptedRequest.close();
		coordinator.close();
	}

	@Test
	void shutdownRemovesAGeminiWaiterAndInterruptsRunningStageOwners()
			throws Exception {
		RecordingObservations observations = new RecordingObservations();
		var coordinator = coordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, observations);
		CountDownLatch holdersReady = new CountDownLatch(2);
		CountDownLatch waiterEntered = new CountDownLatch(1);
		try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
			List<Future<?>> holders = new ArrayList<>();
			for (int index = 0; index < 2; index++) {
				holders.add(callers.submit(() -> {
					AdmissionLease request = readyForGemini(coordinator);
					var stage = grant(coordinator.acquireStage(
							stage(request, ProviderStage.GEMINI)));
					try {
						stage.bindExecutionOwner();
						holdersReady.countDown();
						new CountDownLatch(1).await();
					}
					catch (InterruptedException expected) {
						Thread.currentThread().interrupt();
						stage.complete("SHUTDOWN", "EXECUTOR_SHUTDOWN");
					}
					finally {
						stage.close();
						request.close();
					}
				}));
			}
			assertThat(holdersReady.await(1, TimeUnit.SECONDS)).isTrue();
			QueueProbe shutdownProbe = new QueueProbe();
			Future<StageAdmissionResult> waiter = callers.submit(() -> {
				AdmissionLease request = readyForGemini(coordinator);
				waiterEntered.countDown();
				StageAdmissionResult result = coordinator.acquireStage(
						waitingStage(request, ProviderStage.GEMINI, deadline(), shutdownProbe));
				request.close();
				return result;
			});
			assertThat(waiterEntered.await(1, TimeUnit.SECONDS)).isTrue();
			shutdownProbe.awaitQueued();
			coordinator.close();
			assertThat(waiter.get(1, TimeUnit.SECONDS))
					.isEqualTo(new StageAdmissionResult.Rejected(
							AdmissionOutcome.SHUTTING_DOWN));
			for (Future<?> holder : holders) {
				holder.get(1, TimeUnit.SECONDS);
			}
		}
		assertThat(observations.hasRemoval(
				"GEMINI", "SHUTDOWN", "EXECUTOR_SHUTDOWN")).isTrue();
	}

	@Test
	void exactDeadlineCancellationDoubleCloseAndShutdownAllRemainTerminal() throws Exception {
		RecordingObservations observations = new RecordingObservations();
		var coordinator = coordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, observations);
		assertThat(coordinator.acquireRequest(new RequestAdmissionCommand(
				ProviderRoute.PREVIEW, System.nanoTime(), () -> false)))
				.isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.DEADLINE_EXCEEDED));
		assertThat(coordinator.acquireRequest(new RequestAdmissionCommand(
				ProviderRoute.PREVIEW, deadline(), () -> true)))
				.isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.CANCELLED));

		List<AdmissionLease> active = new ArrayList<>();
		for (int index = 0; index < 8; index++) {
			active.add(grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW))));
		}
		AtomicBoolean cancelled = new AtomicBoolean();
		try (ExecutorService caller = Executors.newVirtualThreadPerTaskExecutor()) {
			Future<AdmissionResult> waiting = caller.submit(() -> coordinator.acquireRequest(
					new RequestAdmissionCommand(
							ProviderRoute.PLACE_RESOLUTION, deadline(), cancelled::get)));
			observations.awaitAdmissionDepth(1);
			cancelled.set(true);
			assertThat(waiting.get(1, TimeUnit.SECONDS))
					.isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.CANCELLED));
		}
		active.forEach(lease -> {
			lease.close();
			lease.close();
		});
		coordinator.close();
		assertThat(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)))
				.isEqualTo(new AdmissionResult.Rejected(AdmissionOutcome.SHUTTING_DOWN));
	}

	@Test
	void apifyCleanupMustBeRecordedExactlyOnceBeforePermitRelease() {
		var coordinator = coordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, new RecordingObservations());
		AdmissionLease request = grant(coordinator.acquireRequest(request(ProviderRoute.PREVIEW)));
		var apify = grant(coordinator.acquireStage(stage(request, ProviderStage.APIFY)));
		apify.recordDispatch(1);

		assertThatThrownBy(apify::close)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("cleanup terminal");
		coordinator.recordCleanupTerminal(request, "SUCCEEDED", "PROVIDER_TERMINAL");
		assertThatThrownBy(() -> coordinator.recordCleanupTerminal(
				request, "SUCCEEDED", "PROVIDER_TERMINAL"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("exactly once");
		apify.close();
		request.close();
		coordinator.close();
	}

	@Test
	void perRequestProviderCallCapsAreEnforcedBeforeAnotherDispatch() {
		var coordinator = coordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, new RecordingObservations());
		AdmissionLease request = grant(coordinator.acquireRequest(
				request(ProviderRoute.PLACE_RESOLUTION)));
		try (var apify = grant(coordinator.acquireStage(stage(request, ProviderStage.APIFY)))) {
			apify.recordDispatch(1);
			assertThatThrownBy(() -> apify.recordDispatch(2))
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("exactly once");
			coordinator.recordCleanupTerminal(request, "SUCCEEDED", "PROVIDER_TERMINAL");
		}
		try (var gemini = grant(coordinator.acquireStage(stage(request, ProviderStage.GEMINI)))) {
			gemini.recordDispatch(1);
			assertThatThrownBy(() -> gemini.recordDispatch(2))
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("exactly once");
		}
		for (int ordinal = 1; ordinal <= 10; ordinal++) {
			try (var kakao = grant(coordinator.acquireStage(stage(request, ProviderStage.KAKAO)))) {
				kakao.recordDispatch(ordinal);
			}
		}
		try (var kakao = grant(coordinator.acquireStage(stage(request, ProviderStage.KAKAO)))) {
			assertThatThrownBy(() -> kakao.recordDispatch(11))
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("call cap");
		}
		request.close();
		coordinator.close();
	}

	@Test
	void shutdownInterruptsAnActiveProviderOwnerAndWaitsForCleanupAndRequestDrain()
			throws Exception {
		RecordingObservations observations = new RecordingObservations();
		var coordinator = coordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, observations);
		CountDownLatch dispatched = new CountDownLatch(1);
		CountDownLatch drained = new CountDownLatch(1);
		Thread owner = Thread.ofVirtual().start(() -> {
			AdmissionLease request = grant(coordinator.acquireRequest(
					request(ProviderRoute.PREVIEW)));
			var apify = grant(coordinator.acquireStage(stage(request, ProviderStage.APIFY)));
			try {
				apify.recordDispatch(1);
				dispatched.countDown();
				new CountDownLatch(1).await();
			}
			catch (InterruptedException expected) {
				Thread.currentThread().interrupt();
				coordinator.recordCleanupTerminal(
						request, "SUCCEEDED", "PROVIDER_TERMINAL");
				apify.complete("CANCELLED", "REQUEST_CANCELLED");
			}
			finally {
				apify.close();
				request.close();
				drained.countDown();
			}
		});
		assertThat(dispatched.await(1, TimeUnit.SECONDS)).isTrue();
		coordinator.close();
		assertThat(drained.await(1, TimeUnit.SECONDS)).isTrue();
		owner.join(Duration.ofSeconds(1));
		assertThat(owner.isAlive()).isFalse();
	}

	@Test
	void shutdownSignalsAnAdmittedRequestBetweenStagesAndDerivedResidualsRejectUndercount()
			throws Exception {
		var coordinator = coordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, new RecordingObservations());
		CountDownLatch admitted = new CountDownLatch(1);
		CountDownLatch drained = new CountDownLatch(1);
		Thread owner = Thread.ofVirtual().start(() -> {
			AdmissionLease request = grant(coordinator.acquireRequest(
					request(ProviderRoute.PLACE_RESOLUTION)));
			coordinator.recordRequestTaskSnapshot(request, 0, 1, 1);
			assertThatThrownBy(() -> coordinator.recordCancellationResidual(request))
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("did not drain");
			coordinator.recordRequestTaskSnapshot(request, 0, 0, 0);
			admitted.countDown();
			while (!request.isCancellationRequested()) {
				Thread.onSpinWait();
			}
			coordinator.recordCancellationResidual(request);
			request.close();
			drained.countDown();
		});
		assertThat(admitted.await(1, TimeUnit.SECONDS)).isTrue();
		coordinator.close();
		assertThat(drained.await(1, TimeUnit.SECONDS)).isTrue();
		owner.join(Duration.ofSeconds(1));
		assertThat(owner.isAlive()).isFalse();
	}

	private static BoundedProviderConcurrencyCoordinator coordinator(
			ProviderConcurrencyMode mode, RecordingObservations observations) {
		return new BoundedProviderConcurrencyCoordinator(mode, observations::add);
	}

	private static RequestAdmissionCommand request(ProviderRoute route) {
		return new RequestAdmissionCommand(route, deadline(), () -> false);
	}

	private static StageAdmissionCommand stage(
			AdmissionLease lease, ProviderStage stage) {
		return new StageAdmissionCommand(lease, stage, deadline(), () -> false);
	}

	private static AdmissionLease readyForGemini(
			BoundedProviderConcurrencyCoordinator coordinator) {
		AdmissionLease request = grant(coordinator.acquireRequest(
				request(ProviderRoute.PLACE_RESOLUTION)));
		try (var apify = grant(coordinator.acquireStage(stage(request, ProviderStage.APIFY)))) {
			apify.recordDispatch(1);
			coordinator.recordCleanupTerminal(request, "SUCCEEDED", "PROVIDER_TERMINAL");
		}
		return request;
	}

	private static StageAdmissionCommand waitingStage(
			AdmissionLease lease,
			ProviderStage stage,
			long deadline,
			QueueProbe probe) {
		return new StageAdmissionCommand(lease, stage, deadline, probe::isCancelled);
	}

	private static long deadline() {
		return System.nanoTime() + TEST_DEADLINE;
	}

	private static AdmissionLease grant(AdmissionResult result) {
		return ((AdmissionResult.Granted) result).lease();
	}

	private static com.pinpop.providerconcurrency.application.port.in.StageLease grant(
			StageAdmissionResult result) {
		return ((StageAdmissionResult.Granted) result).lease();
	}

	private static final class RecordingObservations {

		private final List<ProviderConcurrencyObservation> values =
				Collections.synchronizedList(new ArrayList<>());

		private void add(ProviderConcurrencyObservation observation) {
			this.values.add(observation);
		}

		private void awaitAdmissionDepth(long expected) throws InterruptedException {
			long limit = System.nanoTime() + Duration.ofSeconds(1).toNanos();
			while (System.nanoTime() < limit) {
				synchronized (this.values) {
					if (this.values.stream().anyMatch(value ->
							value.metricName().equals(
									"pinpop.provider.concurrency.admission.depth")
									&& value.value() == expected)) {
						return;
					}
				}
				Thread.sleep(1);
			}
			throw new AssertionError("admission waiter depth was not observed");
		}

		private boolean hasRemoval(String stage, String outcome, String reason) {
			synchronized (this.values) {
				return this.values.stream().anyMatch(value ->
						value.metricName().equals(
								"pinpop.provider.concurrency.cancellation.removed")
								&& value.stage().equals(stage)
								&& value.outcome().equals(outcome)
								&& value.reason().equals(reason)
								&& value.value() == 1);
			}
		}

		private boolean hasValue(String metric, String stage, long expected) {
			synchronized (this.values) {
				return this.values.stream().anyMatch(value ->
						value.metricName().equals(metric)
								&& value.stage().equals(stage)
								&& value.value() == expected);
			}
		}

		private long count(String metric, String stage) {
			synchronized (this.values) {
				return this.values.stream()
						.filter(value -> value.metricName().equals(metric))
						.filter(value -> value.stage().equals(stage))
						.count();
			}
		}

		private void awaitRemoval(String stage, String outcome, String reason)
				throws InterruptedException {
			long limit = System.nanoTime() + Duration.ofSeconds(1).toNanos();
			while (System.nanoTime() < limit) {
				if (hasRemoval(stage, outcome, reason)) {
					return;
				}
				Thread.sleep(1);
			}
			throw new AssertionError("provider waiter removal was not observed");
		}
	}

	private static final class QueueProbe {

		private final AtomicInteger polls = new AtomicInteger();
		private final CountDownLatch queued = new CountDownLatch(1);
		private final AtomicBoolean cancelled = new AtomicBoolean();

		private boolean isCancelled() {
			if (this.polls.incrementAndGet() >= 2) {
				this.queued.countDown();
			}
			return this.cancelled.get();
		}

		private void cancel() {
			this.cancelled.set(true);
		}

		private void awaitQueued() throws InterruptedException {
			if (!this.queued.await(1, TimeUnit.SECONDS)) {
				throw new AssertionError("provider waiter never entered the coordinator queue");
			}
		}
	}
}
