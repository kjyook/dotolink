package com.pinpop.savedplacecard.infrastructure.query.mappreviewv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.mappreviewv2.SavedPlaceMapPreviewQueryRepository.ListRequest;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.AbstractDataSource;

class JdbcSavedPlaceMapPreviewQuerySqlContractTest {

	@Test
	void queryIsOwnerFirstLimitPlusOneAndSelectOnlyAcrossTheExactGraph()
			throws Exception {
		Field field = JdbcSavedPlaceMapPreviewQueryAdapter.class.getDeclaredField("LIST_SQL");
		field.setAccessible(true);
		String sql = (String) field.get(null);

		assertThat(sql).contains(
				"card.user_id = :owner_id", "card.storage_state = 'ACTIVE'",
				"(card.last_saved_at, card.id) < (:after_at, :after_id)",
				"order by card.last_saved_at desc, card.id desc",
				"limit :maximum_rows");
		for (String relation : List.of(
				"user_place_cards", "provider_places", "provider_place_snapshots",
				"user_place_card_sources", "user_sources", "source_context_snapshots",
				"source_place_contexts", "place_enrichment_jobs",
				"place_enrichment_snapshots", "place_enrichment_summary_items")) {
			assertThat(sql).contains("pinpop." + relation);
		}
		assertThat(" " + sql.toLowerCase() + " ").doesNotContain(
				" insert ", " update ", " delete ", " merge ", " for update ");
		assertThat(SavedPlaceMapPreviewQueryRepositoryMethods.names())
				.containsExactly("list");
	}

	@Test
	void connectionResourceFailureRemainsRetryable() {
		AbstractDataSource unavailable = new AbstractDataSource() {
			@Override
			public Connection getConnection() throws SQLException {
				throw new SQLException("database unavailable", "08006");
			}

			@Override
			public Connection getConnection(String username, String password)
					throws SQLException {
				return getConnection();
			}
		};
		JdbcSavedPlaceMapPreviewQueryAdapter adapter =
				new JdbcSavedPlaceMapPreviewQueryAdapter(JdbcClient.create(unavailable));

		assertThatThrownBy(() -> adapter.list(new ListRequest(
				UUID.fromString("15600000-0000-4000-8000-000000000901"), null, 101)))
				.isInstanceOf(SavedPlaceMapPreviewQueryFailure.class)
				.extracting(failure -> ((SavedPlaceMapPreviewQueryFailure) failure).kind())
				.isEqualTo(SavedPlaceMapPreviewQueryFailure.Kind.TEMPORARILY_UNAVAILABLE);
	}

	private static final class SavedPlaceMapPreviewQueryRepositoryMethods {
		private static List<String> names() {
			return java.util.Arrays.stream(com.pinpop.savedplacecard.application.port.out.query
					.mappreviewv2.SavedPlaceMapPreviewQueryRepository.class.getDeclaredMethods())
					.map(java.lang.reflect.Method::getName).sorted().toList();
		}
	}
}
