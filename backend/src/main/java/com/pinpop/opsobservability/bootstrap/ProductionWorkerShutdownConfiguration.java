package com.pinpop.opsobservability.bootstrap;

import com.pinpop.runtime.bootstrap.WorkerRuntime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.Ordered;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Coordinates platform lifecycles only. Does not inspect messages or mutate feature state. */
@WorkerRuntime
public class ProductionWorkerShutdownConfiguration {
	@Bean
	Coordinator productionWorkerHealthIndicator(ConfigurableApplicationContext context) {
		return new Coordinator(context, Duration.ofSeconds(110), System::nanoTime);
	}

	static final class Coordinator implements HealthIndicator, ApplicationListener<ContextClosedEvent>, Ordered {
		private final ConfigurableApplicationContext context;
		private final long budgetNanos;
		private final LongSupplier nanos;
		private final AtomicBoolean stopping = new AtomicBoolean();
		private volatile boolean drained;

		Coordinator(ConfigurableApplicationContext context, Duration budget, LongSupplier nanos) {
			this.context = context;
			this.budgetNanos = budget.toNanos();
			this.nanos = nanos;
		}
		@Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }
		@Override public Health health() {
			if (this.stopping.get()) return Health.down().build();
			try {
				for (String id : listenerIds()) {
					var listener = listener(id);
					if (listener == null || !listener.isRunning() || listener.getActiveConsumerCount() < 1)
						return Health.down().build();
				}
				for (String id : sqsConsumerIds()) {
                    Object candidate = bean(id);
                    if (!(candidate instanceof org.springframework.context.SmartLifecycle lifecycle)
                            || !lifecycle.isRunning() || !(candidate instanceof HealthIndicator health)
                            || !org.springframework.boot.health.contributor.Status.UP.equals(health.health().getStatus()))
                        return Health.down().build();
                }
                for (String id : schedulerIds()) {
					Object bean = bean(id);
					if (bean instanceof ThreadPoolTaskScheduler scheduler) {
						if (!scheduler.isRunning() || scheduler.getScheduledThreadPoolExecutor().isShutdown())
							return Health.down().build();
					}
					else if (!(bean instanceof ScheduledThreadPoolExecutor scheduler) || scheduler.isShutdown())
						return Health.down().build();
				}
				return Health.up().build();
			}
			catch (RuntimeException ignored) { return Health.down().build(); }
		}

		@Override public void onApplicationEvent(ContextClosedEvent event) {
			if (event.getApplicationContext() != this.context || !this.stopping.compareAndSet(false, true)) return;
			long deadline = this.nanos.getAsLong() + this.budgetNanos;
			List<CompletableFuture<Void>> completions = new ArrayList<>();
			List<ExecutorService> executors = new ArrayList<>();
			boolean graphComplete = true;
			// Dispatch every stop before waiting. Broker RPC delay in one lane cannot delay others.
			for (String id : listenerIds()) {
				var listener = listener(id);
				if (listener == null) { graphComplete = false; continue; }
				var completion = new CompletableFuture<Void>();
				completions.add(completion);
				Thread.ofPlatform().daemon(true).name("pinpop-worker-drain-" + id).start(() -> {
					try {
						listener.setForceStop(true);
						listener.setShutdownTimeout(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining(deadline))));
						listener.stop(() -> completion.complete(null));
					}
					catch (RuntimeException failure) { completion.completeExceptionally(failure); }
				});
			}
            for (String id : sqsConsumerIds()) {
                Object candidate = bean(id);
                if (!(candidate instanceof org.springframework.context.SmartLifecycle lifecycle)) {
                    graphComplete = false;
                    continue;
                }
                var completion = new CompletableFuture<Void>();
                completions.add(completion);
                try { lifecycle.stop(() -> completion.complete(null)); }
                catch (RuntimeException failure) { completion.completeExceptionally(failure); }
            }
			for (String id : schedulerIds()) {
				Object bean = bean(id);
				if (bean instanceof ThreadPoolTaskScheduler scheduler) {
					scheduler.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
					scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
					scheduler.initiateShutdown();
					scheduler.stop(() -> { });
					executors.add(scheduler.getScheduledThreadPoolExecutor());
				}
				else if (bean instanceof ScheduledThreadPoolExecutor scheduler) {
					scheduler.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
					scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
					scheduler.shutdown();
					executors.add(scheduler);
				}
				else graphComplete = false;
			}
			try {
				for (ExecutorService executor : executors) {
					if (!executor.awaitTermination(remaining(deadline), TimeUnit.NANOSECONDS)) graphComplete = false;
				}
				CompletableFuture.allOf(completions.toArray(CompletableFuture[]::new))
						.get(remaining(deadline), TimeUnit.NANOSECONDS);
				this.drained = graphComplete;
			}
			catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) {
				// Unfinished work remains unacknowledged/leased/unknown under its existing contract.
			}
		}
		boolean drained() { return this.drained; }
		private long remaining(long deadline) { return Math.max(0, deadline - this.nanos.getAsLong()); }
		private Object bean(String name) { return this.context.containsBean(name) ? this.context.getBean(name) : null; }
		private SimpleMessageListenerContainer listener(String id) {
			var registry = this.context.getBeanProvider(RabbitListenerEndpointRegistry.class).getIfAvailable();
			return registry != null && registry.getListenerContainer(id) instanceof SimpleMessageListenerContainer listener
					? listener : null;
		}
		private boolean enabled(String key) { return "true".equals(this.context.getEnvironment().getProperty(key, "false")); }
		private List<String> listenerIds() {
            if ("sqs".equals(this.context.getEnvironment().getProperty("pinpop.queue.transport"))) return List.of();
			var ids = new ArrayList<String>();
			if (enabled("pinpop.auth.enabled") && enabled("pinpop.auth.operations-enabled")) ids.add("pinpopAuthUnlinkListener");
			if (enabled("pinpop.extraction-jobs.enabled") && enabled("pinpop.extraction-jobs.worker-enabled")
					&& enabled("pinpop.paid-extraction.enabled")) ids.add("pinpopExtractionJobConsumer");
			if (enabled("pinpop.place-enrichment.consumer-enabled")) ids.add("pinpopPlaceEnrichmentConsumer");
			return ids;
		}
        private List<String> sqsConsumerIds() {
            if (!"sqs".equals(this.context.getEnvironment().getProperty("pinpop.queue.transport"))) return List.of();
            var ids = new ArrayList<String>();
            if (enabled("pinpop.auth.enabled") && enabled("pinpop.auth.operations-enabled")) ids.add("authSqsConsumerHealthIndicator");
            if (enabled("pinpop.extraction-jobs.enabled") && enabled("pinpop.extraction-jobs.worker-enabled")
                    && enabled("pinpop.paid-extraction.enabled")) ids.add("extractionSqsConsumerHealthIndicator");
            if (enabled("pinpop.place-enrichment.consumer-enabled")) ids.add("placeSqsConsumerHealthIndicator");
            return ids;
        }

		private List<String> schedulerIds() {
			var ids = new ArrayList<String>();
			if (enabled("pinpop.auth.enabled") && enabled("pinpop.auth.operations-enabled")) ids.add("authOperationsTaskScheduler");
			if (enabled("pinpop.extraction-jobs.enabled")) ids.add("extractionJobMaintenanceScheduler");
			if (enabled("pinpop.place-enrichment.relay-enabled")) ids.add("placeEnrichmentRelayScheduler");
			if (enabled("pinpop.myhome.league-worker.enabled")) ids.add("myHomeLeagueWorkerScheduler");
			return ids;
		}
	}
}
