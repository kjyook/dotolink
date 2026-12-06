package com.pinpop.opsobservability.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

class ProductionWorkerShutdownConfigurationTest {
	@Test
	void onlyWorkerOwnsCoordinatorAndOffGraphDoesNotTouchRabbit() {
		for (String role : List.of("api", "worker", "api,worker", "")) {
			new ApplicationContextRunner().withUserConfiguration(ProductionWorkerShutdownConfiguration.class)
					.withPropertyValues("spring.profiles.active=" + role).run(context -> {
						assertThat(context.containsBean("productionWorkerHealthIndicator")).isEqualTo(role.equals("worker"));
						if (role.equals("worker")) assertThat(context.getBean(ProductionWorkerShutdownConfiguration.Coordinator.class)
								.health().getStatus()).isEqualTo(Status.UP);
					});
		}
	}
	@Test
	void enabledMissingStoppedAndZeroConsumerGraphFailsClosedButPaidOffKeepsMaintenance() {
		try (var context = context(Map.of("pinpop.extraction-jobs.enabled", "true",
				"pinpop.extraction-jobs.worker-enabled", "true", "pinpop.paid-extraction.enabled", "false"))) {
			var coordinator = new ProductionWorkerShutdownConfiguration.Coordinator(context, Duration.ofSeconds(110), System::nanoTime);
			assertThat(coordinator.health().getStatus()).isEqualTo(Status.DOWN);
			var scheduler = new ScheduledThreadPoolExecutor(1);
			context.getBeanFactory().registerSingleton("extractionJobMaintenanceScheduler", scheduler);
			assertThat(coordinator.health().getStatus()).isEqualTo(Status.UP);
			context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("paid", Map.of("pinpop.paid-extraction.enabled", "true")));
			var registry = mock(RabbitListenerEndpointRegistry.class);
			context.getBeanFactory().registerSingleton("registry", registry);
			assertThat(coordinator.health().getStatus()).isEqualTo(Status.DOWN);
			var listener = mock(SimpleMessageListenerContainer.class);
			when(registry.getListenerContainer("pinpopExtractionJobConsumer")).thenReturn(listener);
			when(listener.isRunning()).thenReturn(true);
			assertThat(coordinator.health().getStatus()).isEqualTo(Status.DOWN);
			when(listener.getActiveConsumerCount()).thenReturn(1);
			assertThat(coordinator.health().getStatus()).isEqualTo(Status.UP);
			scheduler.shutdown();
			assertThat(coordinator.health().getStatus()).isEqualTo(Status.DOWN);
		}
	}
	@Test
	void leagueWorkerSchedulerIsRequiredForHealthAndStoppedOnShutdown() throws Exception {
		try (var context = context(Map.of("pinpop.myhome.league-worker.enabled", "true"))) {
			var coordinator = new ProductionWorkerShutdownConfiguration.Coordinator(context, Duration.ofSeconds(110), System::nanoTime);
			assertThat(coordinator.health().getStatus()).isEqualTo(Status.DOWN);
			var scheduler = new ScheduledThreadPoolExecutor(1);
			context.getBeanFactory().registerSingleton("myHomeLeagueWorkerScheduler", scheduler);
			assertThat(coordinator.health().getStatus()).isEqualTo(Status.UP);
			coordinator.onApplicationEvent(new ContextClosedEvent(context));
			assertThat(scheduler.isShutdown()).isTrue();
			assertThat(coordinator.health().getStatus()).isEqualTo(Status.DOWN);
		}
		try (var context = context(Map.of())) {
			assertThat(new ProductionWorkerShutdownConfiguration.Coordinator(context, Duration.ofSeconds(110), System::nanoTime)
				.health().getStatus()).isEqualTo(Status.UP);
		}
	}
	@Test
	void allStopsStartBeforeWaitingAndEveryLaneSpendsOneMonotonicBudget() throws Exception {
		try (var context = context(Map.of("pinpop.auth.enabled", "true", "pinpop.auth.operations-enabled", "true",
				"pinpop.extraction-jobs.enabled", "true", "pinpop.extraction-jobs.worker-enabled", "true",
				"pinpop.paid-extraction.enabled", "true", "pinpop.place-enrichment.consumer-enabled", "true",
				"pinpop.place-enrichment.relay-enabled", "true"))) {
			var stops = new CountDownLatch(3);
			var registry = mock(RabbitListenerEndpointRegistry.class);
			context.getBeanFactory().registerSingleton("registry", registry);
			for (String id : List.of("pinpopAuthUnlinkListener", "pinpopExtractionJobConsumer", "pinpopPlaceEnrichmentConsumer")) {
				var listener = mock(SimpleMessageListenerContainer.class);
				when(registry.getListenerContainer(id)).thenReturn(listener);
				doAnswer(invocation -> { stops.countDown(); ((Runnable) invocation.getArgument(0)).run(); return null; })
						.when(listener).stop(any(Runnable.class));
			}
			var nanos = new AtomicLong();
			var waits = new ArrayList<Long>();
			var first = new BudgetExecutor(nanos, waits, stops, 75);
			var second = new BudgetExecutor(nanos, waits, stops, 35);
			var auth = mock(ThreadPoolTaskScheduler.class);
			when(auth.getScheduledThreadPoolExecutor()).thenReturn(first);
			context.getBeanFactory().registerSingleton("authOperationsTaskScheduler", auth);
			context.getBeanFactory().registerSingleton("extractionJobMaintenanceScheduler", second);
			var third = new BudgetExecutor(nanos, waits, stops, 0);
			context.getBeanFactory().registerSingleton("placeEnrichmentRelayScheduler", third);
			var coordinator = new ProductionWorkerShutdownConfiguration.Coordinator(context, Duration.ofSeconds(110), nanos::get);
			coordinator.onApplicationEvent(new ContextClosedEvent(context));
			assertThat(waits).containsExactly(110L, 35L, 0L);
			assertThat(coordinator.drained()).isFalse();
			assertThat(coordinator.health().getStatus()).isEqualTo(Status.DOWN);
			verify(auth).initiateShutdown();
			verify(auth).stop(any(Runnable.class));
			first.shutdown(); second.shutdown(); third.shutdown();
		}
	}
	@Test
	void authRunningTaskIsNotInterruptedAndIsPausedBeforeLaterLifecyclePhases() throws Exception {
		try (var context = context(Map.of("pinpop.auth.enabled", "true", "pinpop.auth.operations-enabled", "true"))) {
			var scheduler = new ThreadPoolTaskScheduler();
			scheduler.initialize();
			context.getBeanFactory().registerSingleton("authOperationsTaskScheduler", scheduler);
			var entered = new CountDownLatch(1);
			var release = new CountDownLatch(1);
			var interrupted = new java.util.concurrent.atomic.AtomicBoolean();
			scheduler.execute(() -> {
				entered.countDown();
				try { release.await(5, TimeUnit.SECONDS); }
				catch (InterruptedException failure) { interrupted.set(true); }
			});
			assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
			var coordinator = new ProductionWorkerShutdownConfiguration.Coordinator(context, Duration.ofSeconds(5), System::nanoTime);
			Thread drain = Thread.ofPlatform().start(() -> coordinator.onApplicationEvent(new ContextClosedEvent(context)));
			try {
				long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
				while (scheduler.isRunning() && System.nanoTime() < deadline) Thread.sleep(5);
				assertThat(scheduler.isRunning()).isFalse();
				assertThat(interrupted).isFalse();
				release.countDown();
				drain.join(5000);
				assertThat(drain.isAlive()).isFalse();
				assertThat(interrupted).isFalse();
			}
			finally { release.countDown(); scheduler.shutdown(); }
		}
	}
    @Test
    void sqsCoordinatorUsesSelectedConsumerHealthAndDrainWithoutRabbitRegistry() {
        try (var context = context(Map.of("pinpop.queue.transport", "sqs",
                "pinpop.place-enrichment.consumer-enabled", "true"))) {
            var lifecycle = mock(org.springframework.context.SmartLifecycle.class,
                    withSettings().extraInterfaces(org.springframework.boot.health.contributor.HealthIndicator.class));
            var health = (org.springframework.boot.health.contributor.HealthIndicator) lifecycle;
            when(lifecycle.isRunning()).thenReturn(true);
            when(health.health()).thenReturn(org.springframework.boot.health.contributor.Health.up().build());
            doAnswer(invocation -> { ((Runnable) invocation.getArgument(0)).run(); return null; })
                    .when(lifecycle).stop(any(Runnable.class));
            context.getBeanFactory().registerSingleton("placeSqsConsumerHealthIndicator", lifecycle);
            var coordinator = new ProductionWorkerShutdownConfiguration.Coordinator(context, Duration.ofSeconds(110), System::nanoTime);
            assertThat(coordinator.health().getStatus()).isEqualTo(Status.UP);
            coordinator.onApplicationEvent(new ContextClosedEvent(context));
            verify(lifecycle).stop(any(Runnable.class));
            assertThat(coordinator.drained()).isTrue();
            assertThat(coordinator.health().getStatus()).isEqualTo(Status.DOWN);
        }
    }

	static GenericApplicationContext context(Map<String, Object> flags) {
		var context = new GenericApplicationContext();
		context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("flags", flags));
		context.refresh();
		return context;
	}
	static class BudgetExecutor extends ScheduledThreadPoolExecutor {
		private final AtomicLong nanos;
		private final List<Long> waits;
		private final CountDownLatch stops;
		private final long spend;
		BudgetExecutor(AtomicLong nanos, List<Long> waits, CountDownLatch stops, long spend) {
			super(1); this.nanos = nanos; this.waits = waits; this.stops = stops; this.spend = spend;
		}
		@Override public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
			assertThat(stops.await(5, TimeUnit.SECONDS)).isTrue();
			waits.add(unit.toSeconds(timeout));
			nanos.addAndGet(TimeUnit.SECONDS.toNanos(spend));
			return spend < unit.toSeconds(timeout);
		}
	}
}
