package com.pinpop.savedplacecard.infrastructure.query;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryRepository.ListRequest;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.AbstractDataSource;

class JdbcSavedPlaceCardQueryFailureTest {

	@Test
	void connectionResourceFailureIsRetryableInsteadOfAnInvariant() {
		JdbcSavedPlaceCardQueryAdapter adapter = new JdbcSavedPlaceCardQueryAdapter(
				JdbcClient.create(new UnavailableDataSource()));

		assertThatThrownBy(() -> adapter.list(new ListRequest(
				UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b"),
				null, null, null, 21)))
				.isInstanceOfSatisfying(SavedPlaceCardQueryFailure.class,
						failure -> org.assertj.core.api.Assertions.assertThat(failure.kind())
								.isEqualTo(SavedPlaceCardQueryFailure.Kind.TEMPORARILY_UNAVAILABLE));
	}

	private static final class UnavailableDataSource extends AbstractDataSource {

		@Override
		public Connection getConnection() throws SQLException {
			throw new SQLException("fixture unavailable", "08006");
		}

		@Override
		public Connection getConnection(String username, String password)
				throws SQLException {
			return getConnection();
		}
	}
}
