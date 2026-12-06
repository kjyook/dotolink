package com.pinpop.extractionjob.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.AccessRejected;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.GrantIssued;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.IssueGrantCommand;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.Reason;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.extractionjob.application.port.out.NativeExtractionAccessObservation;
import com.pinpop.extractionjob.application.service.ObservedNativeExtractionAccessService;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.extractionjob.infrastructure.observability.MicrometerNativeExtractionAccessObservation;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** R15: expected 0 over inactive tombstones only re-issues generation 1; every live state keeps the fence. */
class JdbcNativeExtractionAccessGrantReliefIntegrationTest {

	private static final UUID OWNER = UUID.fromString("10000000-0000-4000-8000-0000000000a1");
	private static PostgreSQLContainer postgres;
	private static JdbcClient jdbc;
	private static TransactionTemplate transactions;
	private static ExtractionDataCipher cipher;
	private static ExtractionDigestKeys digestKeys;

	private final NativeExtractionAccessObservation.ReliefSignal relief = new NativeExtractionAccessObservation.ReliefSignal();
	private UUID session;
	private UUID installation;
	private UUID epoch;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		DataSource dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection()) {
			for (String migration : List.of(
					"V1__initialize_pinpop_schema.sql",
					"V2__create_auth_session_lifecycle.sql",
					"V3__create_saved_place_card_persistence.sql",
					"V4__add_saved_place_card_query_indexes.sql",
					"V5__add_source_context_snapshot_cache.sql",
					"V6__add_place_enrichment_pipeline.sql",
					"V7__add_user_place_visit_plan_and_records.sql",
					"V8__add_saved_place_library_search_terms.sql",
					"V9__add_saved_place_library_user_state.sql",
					"V10__add_tavily_research_checkpoint_and_provenance.sql",
					"V11__create_native_async_extraction_jobs.sql")) {
				try (var statement = connection.createStatement()) {
					statement.execute(Files.readString(Path.of("..", "infra", "postgresql", "sql", migration)));
				}
			}
		}
		jdbc = JdbcClient.create(dataSource);
		transactions = new TransactionTemplate(new JdbcTransactionManager(dataSource));
		byte[] key = new byte[32];
		java.util.Arrays.fill(key, (byte) 9);
		cipher = new AesGcmExtractionDataCipher(Map.of("data-v1", key), "data-v1", new SecureRandom());
		digestKeys = new InMemoryExtractionDigestKeys(Map.of("digest-v1", key), "digest-v1");
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) postgres.stop();
		postgres = null;
		jdbc = null;
	}

	@BeforeEach
	void resetDatabase() {
		jdbc.sql("truncate table pinpop.auth_users cascade").update();
		jdbc.sql("truncate table pinpop.extraction_job_quotas").update();
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', transaction_timestamp() - interval '60 days',
				        transaction_timestamp() - interval '60 days')
				""").param("id", OWNER).update();
		this.session = insertActiveNativeSession();
		this.installation = UUID.randomUUID();
		this.epoch = UUID.randomUUID();
	}

	@Test
	void sweptTombstonesLetTheStuckExpectedZeroRequestReceiveGenerationOne() {
		var access = service(CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		issue(access, 0);
		issue(access, 1);
		ageAllGrants(true);
		UUID stuckRequest = UUID.randomUUID();

		var relieved = (GrantIssued) access.issueGrant(command(stuckRequest, this.epoch, 0));

		assertThat(relieved.generation()).isEqualTo(1L);
		assertThat(this.relief.consume()).isTrue();
		assertThat(rows()).isEqualTo(1);
		assertThat(access.authenticateGrant(relieved.grant()))
				.isInstanceOf(NativeExtractionAccessUseCase.GrantAuthenticated.class);
		// The old client's exact replay of the same request returns the same credential.
		var replay = (GrantIssued) access.issueGrant(command(stuckRequest, this.epoch, 0));
		assertThat(replay.grant()).isEqualTo(relieved.grant());
		assertThat(this.relief.consume()).isFalse();
		// Normal rotation continues from the relieved generation.
		assertThat(((GrantIssued) access.issueGrant(command(UUID.randomUUID(), this.epoch, 1))).generation())
				.isEqualTo(2L);
	}

	@Test
	void expiredButNotYetSweptGrantIsAlsoInactive() {
		var access = service(CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		issue(access, 0);
		ageAllGrants(false);

		var relieved = (GrantIssued) access.issueGrant(command(UUID.randomUUID(), this.epoch, 0));

		assertThat(relieved.generation()).isEqualTo(1L);
		assertThat(this.relief.consume()).isTrue();
	}

	@Test
	void liveGrantKeepsTheGenerationFence() {
		var access = service(CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		var live = issue(access, 0);

		assertRejected(access.issueGrant(command(UUID.randomUUID(), this.epoch, 0)), Reason.GRANT_GENERATION_CONFLICT);
		assertThat(rows()).isEqualTo(1);
		assertThat(access.authenticateGrant(live.grant()))
				.isInstanceOf(NativeExtractionAccessUseCase.GrantAuthenticated.class);
	}

	@Test
	void liveReplayEnvelopeKeepsTheGenerationFence() {
		var access = service(CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		issue(access, 0);
		jdbc.sql("""
				update pinpop.native_share_ingestion_grants
				set revoked_at = transaction_timestamp(), grant_verifier_key_id = null, grant_verifier = null
				""").update();

		assertRejected(access.issueGrant(command(UUID.randomUUID(), this.epoch, 0)), Reason.GRANT_GENERATION_CONFLICT);
		assertThat(rows()).isEqualTo(1);
	}

	@Test
	void differentInstallationGenerationKeepsTheGenerationFence() {
		var access = service(CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		issue(access, 0);
		ageAllGrants(true);

		assertRejected(access.issueGrant(command(UUID.randomUUID(), UUID.randomUUID(), 0)),
				Reason.GRANT_GENERATION_CONFLICT);
		assertThat(rows()).isEqualTo(1);
	}

	@Test
	void positiveStaleExpectationIsNeverRelieved() {
		var access = service(CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		issue(access, 0);
		issue(access, 1);
		ageAllGrants(true);

		assertRejected(access.issueGrant(command(UUID.randomUUID(), this.epoch, 1)), Reason.GRANT_GENERATION_CONFLICT);
		assertThat(rows()).isEqualTo(2);
	}

	@Test
	void ineligibleSessionAndExhaustedQuotaKeepTombstones() {
		var eligible = service(CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		issue(eligible, 0);
		ageAllGrants(true);

		var ineligible = service(CheckNativeDeliverySessionUseCase.Disposition.PERMANENTLY_INACTIVE);
		assertRejected(ineligible.issueGrant(command(UUID.randomUUID(), this.epoch, 0)), Reason.FEATURE_UNAVAILABLE);
		assertThat(rows()).isEqualTo(1);

		jdbc.sql("update pinpop.extraction_job_quotas set grant_issued_count = 20").update();
		assertRejected(eligible.issueGrant(command(UUID.randomUUID(), this.epoch, 0)), Reason.RATE_LIMITED);
		assertThat(rows()).isEqualTo(1);
	}

	@Test
	void sameTokenOnTheResetInstallationSupersedesTheOldDeviceRow() {
		var access = service(CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		var first = access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(OWNER, this.session,
				this.installation, this.epoch, 1, "IOS", "abcd", "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"));
		assertThat(first).isInstanceOf(NativeExtractionAccessUseCase.DeviceRegistered.class);
		UUID resetInstallation = UUID.randomUUID();
		var second = access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(OWNER, this.session,
				resetInstallation, UUID.randomUUID(), 1, "IOS", "abcd", "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"));
		assertThat(second).isInstanceOf(NativeExtractionAccessUseCase.DeviceRegistered.class);
		assertThat(jdbc.sql("""
				select status from pinpop.native_notification_devices where installation_id = :id
				""").param("id", this.installation).query(String.class).single()).isEqualTo("REVOKED");
		assertThat(jdbc.sql("""
				select status from pinpop.native_notification_devices where installation_id = :id
				""").param("id", resetInstallation).query(String.class).single()).isEqualTo("ACTIVE");
	}

	@Test
	void reliefIsCountedWithClosedLabelsThroughTheObservedDecorator() {
		var registry = new SimpleMeterRegistry();
		var access = new ObservedNativeExtractionAccessService(
				service(CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE),
				new MicrometerNativeExtractionAccessObservation(registry), this.relief);
		access.issueGrant(command(UUID.randomUUID(), this.epoch, 0));
		assertRejected(access.issueGrant(command(UUID.randomUUID(), this.epoch, 0)), Reason.GRANT_GENERATION_CONFLICT);
		ageAllGrants(true);
		access.issueGrant(command(UUID.randomUUID(), this.epoch, 0));

		assertThat(count(registry, "issued", "none")).isEqualTo(1.0);
		assertThat(count(registry, "rejected", "grant_generation_conflict")).isEqualTo(1.0);
		assertThat(count(registry, "relieved", "none")).isEqualTo(1.0);
		assertThat(registry.getMeters()).allSatisfy(meter -> assertThat(meter.getId().getTags())
				.noneMatch(tag -> tag.getValue().contains(OWNER.toString())
						|| tag.getValue().contains(this.installation.toString())));
	}

	private static double count(SimpleMeterRegistry registry, String outcome, String reason) {
		var counter = registry.find(MicrometerNativeExtractionAccessObservation.COUNTER)
				.tags("operation", "issue", "outcome", outcome, "reason", reason, "state", "expected_zero")
				.counter();
		return counter == null ? 0.0 : counter.count();
	}

	private NativeExtractionAccessUseCase service(CheckNativeDeliverySessionUseCase.Disposition disposition) {
		return new JdbcNativeExtractionAccessService(jdbc, transactions, cipher, digestKeys,
				(owner, sessionId) -> disposition, new SecureRandom(), "com.sm17.pinpop.example", "SANDBOX", this.relief);
	}

	private GrantIssued issue(NativeExtractionAccessUseCase access, long expected) {
		var result = access.issueGrant(command(UUID.randomUUID(), this.epoch, expected));
		assertThat(result).isInstanceOf(GrantIssued.class);
		assertThat(this.relief.consume()).isFalse();
		return (GrantIssued) result;
	}

	private IssueGrantCommand command(UUID request, UUID installationGeneration, long expected) {
		return new IssueGrantCommand(OWNER, this.session, this.installation, request, installationGeneration,
				expected, null);
	}

	/** Moves every grant eight days back; optionally applies the worker's expiry sweep. */
	private static void ageAllGrants(boolean swept) {
		jdbc.sql("""
				update pinpop.native_share_ingestion_grants
				set created_at = created_at - interval '8 days',
				    updated_at = updated_at - interval '8 days',
				    expires_at = created_at - interval '1 day',
				    replay_key_id = null, replay_nonce = null, replay_ciphertext = null,
				    replay_expires_at = null
				""").update();
		if (swept) {
			jdbc.sql("""
					update pinpop.native_share_ingestion_grants
					set revoked_at = coalesce(revoked_at, expires_at),
					    grant_verifier_key_id = null, grant_verifier = null
					""").update();
		}
	}

	private static int rows() {
		return jdbc.sql("select count(*) from pinpop.native_share_ingestion_grants")
				.query(Integer.class).single();
	}

	private static void assertRejected(Object result, Reason reason) {
		assertThat(result).isEqualTo(new AccessRejected(reason));
	}

	private static UUID insertActiveNativeSession() {
		UUID session = UUID.randomUUID();
		jdbc.sql("""
				insert into pinpop.auth_sessions (
				 id, user_id, family_id, client_kind, status, created_at, confirmed_at,
				 last_refreshed_at, idle_expires_at, absolute_expires_at
				) values (
				 :id, :owner, :family, 'NATIVE', 'ACTIVE',
				 transaction_timestamp() - interval '1 hour',
				 transaction_timestamp() - interval '1 hour',
				 transaction_timestamp() - interval '1 minute',
				 transaction_timestamp() + interval '1 day',
				 transaction_timestamp() + interval '7 days'
				)
				""").param("id", session).param("owner", OWNER)
				.param("family", UUID.randomUUID()).update();
		return session;
	}
}
