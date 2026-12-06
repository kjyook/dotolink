package com.pinpop.placeenrichment.bootstrap.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class PlaceEnrichmentRelayLifecycleTest {
	@Test
	void productionSchedulerDropsDelayedAndPeriodicWorkOnShutdown() throws Exception {
		var scheduler = (ScheduledThreadPoolExecutor) new PlaceEnrichmentRelayBootstrapConfiguration().placeEnrichmentRelayScheduler();
		assertThat(scheduler.getExecuteExistingDelayedTasksAfterShutdownPolicy()).isFalse();
		assertThat(scheduler.getContinueExistingPeriodicTasksAfterShutdownPolicy()).isFalse();
		scheduler.schedule(() -> { throw new AssertionError("must not run"); }, 1, TimeUnit.HOURS);
		scheduler.shutdown();
		assertThat(scheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
		assertThat(scheduler.getQueue()).isEmpty();
	}
}
