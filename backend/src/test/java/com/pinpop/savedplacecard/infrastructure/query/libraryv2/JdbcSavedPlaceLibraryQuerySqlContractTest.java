package com.pinpop.savedplacecard.infrastructure.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;

import org.junit.jupiter.api.Test;

class JdbcSavedPlaceLibraryQuerySqlContractTest {

	@Test
	void countAndItemsRemainOwnerFirstAdditiveAndMutationFree() throws Exception {
		String count = sql("COUNT_SQL");
		String items = sql("ITEM_SQL");
		for (String sql : new String[] { count, items }) {
			assertThat(sql).contains(
					"card.user_id = :owner_id", "card.storage_state = 'ACTIVE'",
					"pinpop.saved_place_library_normalize_v1(snapshot.place_name)",
					"pinpop.source_context_search_terms",
					"pinpop.place_enrichment_summary_search_terms",
					"collate \"C\"", "escape '\\'")
					.doesNotContain(" for update", " insert ", " update ", " delete ",
							"ilike", "similarity(");
		}
		assertThat(count).contains("transaction_timestamp()", "count(states.card_id)");
		assertThat(items).contains(
				"order by last_saved_at desc, card_id desc", "limit :maximum_rows",
				"pinpop.user_place_visit_records", "pinpop.user_place_visit_plans");
	}

	private static String sql(String name) throws Exception {
		Field field = JdbcSavedPlaceLibraryQueryAdapter.class.getDeclaredField(name);
		field.setAccessible(true);
		return (String) field.get(null);
	}
}
