package com.pinpop.placeenrichment.bootstrap.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.ClaimedOutbox;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.RenewalStatus;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcPlaceEnrichmentPersistenceAdapter;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class PlaceEnrichmentOutboxConcurrencyIntegrationTest {

	private static PostgreSQLContainer postgres;

	private static DataSource dataSource;

	private static JdbcClient jdbc;

	private static JdbcPlaceEnrichmentPersistenceAdapter persistence;

	private static JdbcPlaceEnrichmentOutboxTransactions outbox;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection()) {
			for (String migration : List.of(
					"V1__initialize_pinpop_schema.sql",
					"V2__create_auth_session_lifecycle.sql",
					"V3__create_saved_place_card_persistence.sql",
					"V4__add_saved_place_card_query_indexes.sql",
					"V5__add_source_context_snapshot_cache.sql",
					"V6__add_place_enrichment_pipeline.sql",
					"V10__add_tavily_research_checkpoint_and_provenance.sql")) {
				ScriptUtils.executeSqlScript(connection, new FileSystemResource(
						Path.of("..", "infra", "postgresql", "sql", migration)));
			}
		}
		jdbc = JdbcClient.create(dataSource);
		persistence = new JdbcPlaceEnrichmentPersistenceAdapter(jdbc);
		outbox = new JdbcPlaceEnrichmentOutboxTransactions(
				persistence, transactionTemplate());
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
		outbox = null;
		persistence = null;
		jdbc = null;
		dataSource = null;
		postgres = null;
	}

	@BeforeEach
	void resetDatabase() {
		jdbc.sql("""
				truncate table
				  pinpop.place_enrichment_outbox,
				  pinpop.place_enrichment_jobs,
				  pinpop.provider_place_snapshots,
				  pinpop.provider_places
				cascade
				""").update();
	}

	@Test
	void twoReplicasSkipLockedRowsAndEachClaimIsCappedAtThirtyTwo() throws Exception {
		seedPendingOutbox(40);
		UUID firstToken = uuid(9001);
		UUID secondToken = uuid(9002);
		CountDownLatch firstClaimed = new CountDownLatch(1);
		CountDownLatch allowFirstCommit = new CountDownLatch(1);

		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			Future<List<ClaimedOutbox>> firstFuture = executor.submit(() ->
					transactionTemplate().execute(status -> {
						List<ClaimedOutbox> claims = persistence.claimBatch(firstToken);
						firstClaimed.countDown();
						await(allowFirstCommit);
						return claims;
					}));
			assertThat(firstClaimed.await(10, TimeUnit.SECONDS)).isTrue();

			Future<List<ClaimedOutbox>> secondFuture = executor.submit(() ->
					transactionTemplate().execute(
							status -> persistence.claimBatch(secondToken)));
			List<ClaimedOutbox> second;
			try {
				second = secondFuture.get(10, TimeUnit.SECONDS);
			}
			finally {
				allowFirstCommit.countDown();
			}
			List<ClaimedOutbox> first = firstFuture.get(10, TimeUnit.SECONDS);

			assertThat(first).hasSize(32)
					.allMatch(claim -> claim.claimToken().equals(firstToken));
			assertThat(second).hasSize(8)
					.allMatch(claim -> claim.claimToken().equals(secondToken));
			HashSet<UUID> claimedIds = new HashSet<>();
			first.forEach(claim -> assertThat(claimedIds.add(claim.outboxId())).isTrue());
			second.forEach(claim -> assertThat(claimedIds.add(claim.outboxId())).isTrue());
			assertThat(claimedIds).hasSize(40);
		}
	}

	@Test
	void saturatedCounterDoesNotCutOffExpiryReclaimOrFreshPublish() {
		seedPendingOutbox(1);
		ageRequestedAt();
		UUID firstToken = uuid(9101);
		ClaimedOutbox firstClaim = outbox.claimBatch(firstToken).getFirst();
		jdbc.sql("""
				update pinpop.place_enrichment_outbox
				set publish_attempt_count = 2147483646
				where id = :id
				""").param("id", firstClaim.outboxId()).update();

		var saturated = outbox.renewForPublish(firstClaim.outboxId(), firstToken);
		assertThat(saturated.status()).isEqualTo(RenewalStatus.RENEWED);
		assertThat(saturated.claim().publishAttemptCount()).isEqualTo(Integer.MAX_VALUE);

		expire(firstClaim.outboxId());
		UUID replacementToken = uuid(9102);
		ClaimedOutbox replacement = outbox.claimBatch(replacementToken).getFirst();
		assertThat(replacement.outboxId()).isEqualTo(firstClaim.outboxId());
		assertThat(outbox.renewForPublish(firstClaim.outboxId(), firstToken).status())
				.isEqualTo(RenewalStatus.STALE_OR_EXPIRED);

		var renewed = outbox.renewForPublish(replacement.outboxId(), replacementToken);
		assertThat(renewed.status()).isEqualTo(RenewalStatus.RENEWED);
		assertThat(renewed.claim().publishAttemptCount()).isEqualTo(Integer.MAX_VALUE);
		assertThat(outbox.markPublished(replacement.outboxId(), replacementToken)).isTrue();
	}

	@Test
	void slowFirstRowCannotAuthorizeAnExpiredLastRowUnderTheOldToken() {
		seedPendingOutbox(2);
		ageRequestedAt();
		UUID slowBatchToken = uuid(9201);
		List<ClaimedOutbox> batch = outbox.claimBatch(slowBatchToken);
		ClaimedOutbox first = batch.getFirst();
		ClaimedOutbox last = batch.getLast();

		assertThat(outbox.renewForPublish(first.outboxId(), slowBatchToken).status())
				.isEqualTo(RenewalStatus.RENEWED);
		assertThat(outbox.markPublished(first.outboxId(), slowBatchToken)).isTrue();
		expire(last.outboxId());
		assertThat(outbox.renewForPublish(last.outboxId(), slowBatchToken).status())
				.isEqualTo(RenewalStatus.STALE_OR_EXPIRED);
		assertThat(publishAttemptCount(last.outboxId())).isZero();

		UUID freshToken = uuid(9202);
		List<ClaimedOutbox> reclaimed = outbox.claimBatch(freshToken);
		assertThat(reclaimed).extracting(ClaimedOutbox::outboxId)
				.containsExactly(last.outboxId());
		assertThat(outbox.markPublished(last.outboxId(), slowBatchToken)).isFalse();
		assertThat(outbox.renewForPublish(last.outboxId(), freshToken).status())
				.isEqualTo(RenewalStatus.RENEWED);
		assertThat(publishAttemptCount(last.outboxId())).isOne();
		assertThat(outbox.markPublished(last.outboxId(), freshToken)).isTrue();
	}

	private void seedPendingOutbox(int count) {
		transactionTemplate().executeWithoutResult(status -> {
			for (int index = 0; index < count; index++) {
				int marker = 1000 + index * 4;
				UUID placeId = uuid(marker);
				UUID snapshotId = uuid(marker + 1);
				String externalId = Integer.toString(100_000 + index);
				jdbc.sql("""
						insert into pinpop.provider_places (
						  id, provider, provider_place_id, current_snapshot_id,
						  created_at, updated_at
						) values (
						  :id, 'KAKAO', :external_id, :snapshot_id,
						  date_trunc('second', transaction_timestamp()),
						  date_trunc('second', transaction_timestamp())
						)
						""")
						.param("id", placeId)
						.param("external_id", externalId)
						.param("snapshot_id", snapshotId)
						.update();
				jdbc.sql("""
						insert into pinpop.provider_place_snapshots (
						  id, provider_place_fk, provider_observed_at,
						  handoff_snapshot_revision, observation_digest, recorded_at,
						  place_name, longitude, latitude, place_url
						) values (
						  :id, :place_id, date_trunc('second', transaction_timestamp()),
						  1, :digest, date_trunc('second', transaction_timestamp()),
						  'PinPop Fixture', :longitude, :latitude, :place_url
						)
						""")
						.param("id", snapshotId)
						.param("place_id", placeId)
						.param("digest", digest(index))
						.param("longitude", new BigDecimal("126.978000000000000"))
						.param("latitude", new BigDecimal("37.566500000000000"))
						.param("place_url", "https://place.map.kakao.com/" + externalId)
						.update();
				persistence.schedule(new ScheduleCommand(
						placeId, uuid(marker + 2), uuid(marker + 3)));
			}
		});
	}

	private void ageRequestedAt() {
		jdbc.sql("""
				update pinpop.place_enrichment_jobs
				set requested_at = requested_at - interval '1 hour'
				""").update();
		jdbc.sql("""
				update pinpop.place_enrichment_outbox
				set requested_at = requested_at - interval '1 hour'
				""").update();
	}

	private void expire(UUID outboxId) {
		jdbc.sql("""
				update pinpop.place_enrichment_outbox
				set claim_until = date_trunc('second', transaction_timestamp())
				where id = :id
				""").param("id", outboxId).update();
	}

	private int publishAttemptCount(UUID outboxId) {
		return jdbc.sql("""
				select publish_attempt_count
				from pinpop.place_enrichment_outbox
				where id = :id
				""").param("id", outboxId).query(Integer.class).single();
	}

	private static TransactionTemplate transactionTemplate() {
		return new TransactionTemplate(new JdbcTransactionManager(dataSource));
	}

	private static void await(CountDownLatch latch) {
		try {
			if (!latch.await(10, TimeUnit.SECONDS)) {
				throw new AssertionError("timed out waiting for concurrent claim");
			}
		}
		catch (InterruptedException failure) {
			Thread.currentThread().interrupt();
			throw new AssertionError(failure);
		}
	}

	private static byte[] digest(int marker) {
		byte[] value = new byte[32];
		value[28] = (byte) (marker >>> 24);
		value[29] = (byte) (marker >>> 16);
		value[30] = (byte) (marker >>> 8);
		value[31] = (byte) marker;
		return value;
	}

	private static UUID uuid(int marker) {
		return UUID.fromString("00000000-0000-4000-8000-%012d".formatted(marker));
	}
}
