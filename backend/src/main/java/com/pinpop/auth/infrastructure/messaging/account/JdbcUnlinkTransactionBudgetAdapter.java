package com.pinpop.auth.infrastructure.messaging.account;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.ForkJoinPool;

import javax.sql.DataSource;

import com.pinpop.auth.application.port.out.account.UnlinkTransactionBudgetPort;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Uses SET LOCAL semantics through set_config so pooled connections retain no timeout. */
public final class JdbcUnlinkTransactionBudgetAdapter implements UnlinkTransactionBudgetPort {

	private final JdbcClient jdbc;

	private final DataSource dataSource;

	public JdbcUnlinkTransactionBudgetAdapter(JdbcClient jdbc, DataSource dataSource) {
		this.jdbc = jdbc;
		this.dataSource = dataSource;
	}

	@Override
	public void apply(Duration remaining) {
		long millis = remaining.toMillis();
		if (millis < 1 || millis > 1_250) {
			throw new IllegalArgumentException("invalid unlink transaction budget");
		}
		String value = millis + "ms";
		applyNetworkDeadline((int) millis);
		this.jdbc.sql("""
				select set_config('transaction_timeout', :timeout, true),
				       set_config('statement_timeout', :timeout, true),
				       set_config('lock_timeout', :timeout, true)
				""")
				.param("timeout", value)
				.query((rows, rowNumber) -> rows.getString(1))
				.single();
	}

	private void applyNetworkDeadline(int millis) {
		if (!TransactionSynchronizationManager.isActualTransactionActive()
				|| !TransactionSynchronizationManager.isSynchronizationActive()) {
			throw new IllegalStateException("unlink budget requires an active transaction");
		}
		Connection connection = DataSourceUtils.getConnection(this.dataSource);
		try {
			int previous = connection.getNetworkTimeout();
			connection.setNetworkTimeout(ForkJoinPool.commonPool(), millis);
			TransactionSynchronizationManager.registerSynchronization(
					new TransactionSynchronization() {
						@Override
						public void afterCompletion(int status) {
							restore(connection, previous);
						}
					});
		}
		catch (SQLException failure) {
			throw new IllegalStateException("unable to apply JDBC network deadline", failure);
		}
	}

	private static void restore(Connection connection, int previous) {
		try {
			connection.setNetworkTimeout(ForkJoinPool.commonPool(), previous);
		}
		catch (SQLException failure) {
			try {
				connection.abort(ForkJoinPool.commonPool());
			}
			catch (SQLException ignored) {
			}
		}
	}
}
