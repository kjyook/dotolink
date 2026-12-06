package com.pinpop.savedplacecard.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

class SavedPlaceCardPersistenceSqlContractTest {

	private static final Path ADAPTER = Path.of(
			"src", "main", "java", "com", "pinpop", "savedplacecard", "infrastructure",
			"persistence", "JdbcSavedPlaceCardPersistenceAdapter.java");

	@Test
	void sharedSnapshotsAreAppendOnlyAndProviderPlaceUpdatesOnlyItsPointerAndTime()
			throws IOException {
		String source = Files.readString(ADAPTER).toLowerCase();

		assertThat(source)
				.contains("insert into pinpop.provider_place_snapshots")
				.doesNotContain(
						"update pinpop.provider_place_snapshots",
						"delete from pinpop.provider_place_snapshots",
						"delete from pinpop.provider_places");
		assertThat(source).containsPattern(
				"update\\s+pinpop\\.provider_places\\s+set\\s+"
						+ "current_snapshot_id\\s*=\\s*:snapshot_id,\\s*"
						+ "updated_at\\s*=\\s*greatest\\(updated_at,\\s*:updated_at\\)"
						+ "\\s+where\\s+"
						+ "id\\s*=\\s*:provider_place_id");
	}

	@Test
	void idempotencyRequestIsCompletedByInsertWithoutRequiringAnUpdateGrant()
			throws IOException {
		String source = Files.readString(ADAPTER).toLowerCase();

		assertThat(source)
				.contains("insert into pinpop.saved_place_card_batch_requests")
				.doesNotContain("update pinpop.saved_place_card_batch_requests")
				.doesNotContain("""
						from pinpop.saved_place_card_batch_requests
						where user_id = :user_id and idempotency_digest = :idempotency_digest
						for update
						""");
	}
}
