package com.pinpop.savedplacecard.infrastructure.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import org.junit.jupiter.api.Test;

class JdbcSavedPlaceCardDetailV2QuerySqlContractTest {

	@Test
	void adapterIsBoundedSelectOnlyAndReadsV5V6WithoutProviderOrWritePrimitives()
			throws Exception {
		String source = Files.readString(Path.of(
				"src/main/java/com/pinpop/savedplacecard/infrastructure/query/"
						+ "JdbcSavedPlaceCardDetailV2QueryAdapter.java"))
				.toLowerCase(Locale.ROOT);

		assertThat(source).contains(
				"limit 20",
				"pinpop.source_context_snapshots",
				"pinpop.source_place_contexts",
				"pinpop.place_enrichment_jobs",
				"pinpop.place_enrichment_snapshots",
				"pinpop.place_enrichment_facts",
				"pinpop.place_enrichment_citations",
				"pinpop.place_enrichment_summary_items");
		assertThat(source).doesNotContain(
				"insert into ", "update pinpop.", "delete from ", "for update",
				" offset ", "httpclient", "rabbit", "gemini",
				"summaryrenderer", "outbox", "attempts");
		assertThat(source).contains("inherited.finddetail(ownerid, cardid, 21, includemapsaved)");
	}
}
