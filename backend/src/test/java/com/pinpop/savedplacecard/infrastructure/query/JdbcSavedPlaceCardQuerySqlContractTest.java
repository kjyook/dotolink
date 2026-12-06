package com.pinpop.savedplacecard.infrastructure.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

class JdbcSavedPlaceCardQuerySqlContractTest {

	@Test
	void queryAdapterContainsNoWriteLockProviderOrUnboundedPaginationPrimitive()
			throws Exception {
		String source = Files.readString(Path.of(
				"src/main/java/com/pinpop/savedplacecard/infrastructure/query/"
						+ "JdbcSavedPlaceCardQueryAdapter.java"))
				.toLowerCase(java.util.Locale.ROOT);

		assertThat(source).doesNotContain(
				"insert into ", "update pinpop.", "delete from ", "for update",
				" offset ", " count(*)", "providerclient", "httpclient", "rabbit");
		assertThat(source).contains("limit :maximum_sources", "limit :maximum_rows");
	}
}
