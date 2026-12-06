package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.pinpop.auth.infrastructure.observability.AuthOperationsSnapshot;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class AuthOperationsMetricsBinderTest {
	@Test
	void validityIsNotReadinessAndFailurePreservesLastSuccessAndOldSnapshot() {
		var failed = new AtomicBoolean();
		var clock = Clock.fixed(Instant.ofEpochSecond(123456), ZoneOffset.UTC);
		var state = new AuthOperationsState(() -> {
			if (failed.get()) throw new IllegalStateException("private-message-must-not-be-logged");
			return AuthOperationsSnapshot.EMPTY;
		}, clock);
		var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
		try {
			new AuthOperationsMetricsBinder(state, mock(AuthOperationsRuntimeReadiness.class)).bindTo(registry);
			assertThat(state.snapshotValid()).isFalse();
			assertThat(state.snapshotLastSuccessTimestamp()).isEqualTo(-1);
			assertThat(state.cleanupSuccessAgeSeconds()).isEqualTo(-1);
			state.refreshForReadiness();
			assertThat(state.snapshotValid()).isTrue();
			assertThat(state.status()).isEqualTo(AuthOperationsState.Status.BLOCKED);
			failed.set(true);
			state.refreshForReadiness();
			assertThat(state.snapshotValid()).isFalse();
			assertThat(state.snapshotLastSuccessTimestamp()).isEqualTo(123456);
			assertThat(state.snapshot()).isSameAs(AuthOperationsSnapshot.EMPTY);
			assertThat(registry.scrape()).contains("pinpop_auth_operations_snapshot_valid 0.0",
					"pinpop_auth_operations_snapshot_last_success_timestamp 123456.0").doesNotContain("private-message");
		}
		finally { registry.close(); }
	}
}
