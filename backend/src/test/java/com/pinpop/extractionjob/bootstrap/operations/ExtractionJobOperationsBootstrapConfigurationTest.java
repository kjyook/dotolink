package com.pinpop.extractionjob.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import java.time.Clock;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class ExtractionJobOperationsBootstrapConfigurationTest {
	@Test
	void queryHasFiniteJdbcDeadlineAndNoDataSourceOwnership() throws Exception {
		var dataSource = mock(DataSource.class);
		var connection = mock(java.sql.Connection.class);
		var statement = mock(java.sql.PreparedStatement.class);
		var result = mock(java.sql.ResultSet.class);
		when(dataSource.getConnection()).thenReturn(connection);
		when(connection.prepareStatement(anyString())).thenReturn(statement);
		when(statement.executeQuery()).thenReturn(result);
		var reader = new ExtractionJobOperationsBootstrapConfiguration().extractionJobOperationsSnapshot(dataSource);
		reader.read();
		verify(statement).setQueryTimeout(3);
		verify(statement).close();
		verify(connection).close();
	}
	@Test
	void blockedMetricPollDoesNotUseMaintenanceSchedulerOrBlockClose() throws Exception {
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var binder = new ExtractionJobOperationsBootstrapConfiguration().extractionJobOperationsMetricsBinder(() -> {
			entered.countDown();
			try { release.await(5, TimeUnit.SECONDS); }
			catch (InterruptedException failure) { throw new IllegalStateException(failure); }
			return ExtractionJobOperationsMetricsBinderTest.snapshot(0);
		}, Clock.systemUTC());
		try {
			binder.start();
			assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
			try (var business = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()) {
				assertThat(business.submit(() -> "relay-still-runs").get(1, TimeUnit.SECONDS)).isEqualTo("relay-still-runs");
			}
			binder.close();
		}
		finally { release.countDown(); binder.close(); }
	}
}
