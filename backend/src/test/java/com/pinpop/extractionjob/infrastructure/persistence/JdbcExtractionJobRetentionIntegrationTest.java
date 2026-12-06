package com.pinpop.extractionjob.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.extractionjob.api.ExtractionJobController;
import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.AccessRejected;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.DeviceRegistered;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.GrantDenied;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.GrantIssued;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.Reason;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.extractionjob.application.service.ExtractionJobResultService;
import com.pinpop.placeresolution.application.port.in.IssueAsyncPlaceSaveProofUseCase;
import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite;
import com.pinpop.placeresolution.application.service.asyncselection.AsyncPlaceResultProjectionService;
import com.pinpop.placeresolution.infrastructure.context.SourceContextMapperV2;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV2;
import com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.service.PaidProviderBudgetReservationService;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.paidadmission.infrastructure.persistence.JdbcPaidProviderBudget;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

class JdbcExtractionJobRetentionIntegrationTest {

	private static final UUID OWNER = UUID.fromString("10000000-0000-4000-8000-000000000001");
	private static PostgreSQLContainer postgres;
	private static JdbcClient jdbc;
	private static JdbcExtractionJobWorkerStore store;
	private static JdbcNativeExtractionAccessService access;
	private static ExtractionDataCipher cipher;
	private static ExtractionDigestKeys digestKeys;
	private static JdbcExtractionPushDeliveryStore pushes;
	private static DataSource source;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		DataSource dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		source = dataSource;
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
					"V11__create_native_async_extraction_jobs.sql",
					"V12__add_paid_extraction_budget.sql")) {
				Path path = Path.of("..", "infra", "postgresql", "sql", migration);
				try (var statement = connection.createStatement()) {
					statement.execute(Files.readString(path));
				}
			}
		}
		jdbc = JdbcClient.create(dataSource);
		byte[] key = new byte[32];
		java.util.Arrays.fill(key, (byte) 7);
		cipher = new AesGcmExtractionDataCipher(Map.of("data-v1", key), "data-v1",
				new SecureRandom());
		digestKeys = new InMemoryExtractionDigestKeys(
				Map.of("digest-v1", key), "digest-v1");
		var transactions = new TransactionTemplate(new JdbcTransactionManager(dataSource));
		pushes = new JdbcExtractionPushDeliveryStore(jdbc, transactions, cipher);
		store = new JdbcExtractionJobWorkerStore(
				jdbc,
				transactions,
				cipher,
				digestKeys,
				new ObjectMapper(),
				true);
		access = new JdbcNativeExtractionAccessService(jdbc, transactions, cipher, digestKeys,
				(owner, session) -> CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				new SecureRandom(), "com.sm17.pinpop.example", "SANDBOX");
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) postgres.stop();
		access = null;
		pushes = null;
		store = null;
		cipher = null;
		digestKeys = null;
		jdbc = null;
		postgres = null;
	}

	@BeforeEach
	void resetDatabase() {
		jdbc.sql("alter table pinpop.extraction_jobs drop column if exists progress_stage").update();
		jdbc.sql("drop table if exists public.flyway_schema_history").update();
		jdbc.sql("drop trigger if exists reject_provider_dispatch_marker on pinpop.extraction_jobs").update();
		jdbc.sql("drop function if exists pinpop.reject_provider_dispatch_marker()").update();
		jdbc.sql("truncate table pinpop.paid_extraction_budget_windows").update();
		jdbc.sql("truncate table pinpop.auth_users cascade").update();
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', transaction_timestamp() - interval '60 days',
				        transaction_timestamp() - interval '60 days')
				""").param("id", OWNER).update();
	}

	private static void installProgressSchema() throws Exception {
		try (var connection = source.getConnection(); var statement = connection.createStatement()) {
			statement.execute(Files.readString(Path.of("..", "infra", "postgresql", "sql", "V21__add_extraction_job_progress.sql")));
			statement.execute("create table public.flyway_schema_history(version text, success boolean)");
			statement.execute("insert into public.flyway_schema_history values ('21', true)");
		}
	}

	@Test
	void progressCapabilityFallsBackUntilReadyAndDoesNotHideDatabaseErrors() throws Exception {
		UUID id = insertQueuedJob();
		assertThat(jobStore().findProgress(OWNER, id).orElseThrow().available()).isFalse();
		installProgressSchema();
		assertThat(ExtractionProgressReadiness.ready(jdbc)).isTrue();
		assertThat(jobStore().findProgress(OWNER, id).orElseThrow().available()).isTrue();
		assertThat(jobStore().findProgress(UUID.randomUUID(), id)).isEmpty();
		jdbc.sql("update public.flyway_schema_history set success = false").update();
		assertThat(ExtractionProgressReadiness.ready(jdbc)).isFalse();
		jdbc.sql("update public.flyway_schema_history set success = true").update();
		jdbc.sql("alter table pinpop.extraction_jobs drop constraint extraction_jobs_progress_stage_check").update();
		assertThat(ExtractionProgressReadiness.ready(jdbc)).isFalse();
		jdbc.sql("alter table public.flyway_schema_history drop column success").update();
		assertThatThrownBy(() -> jobStore().findProgress(OWNER, id)).isInstanceOf(org.springframework.dao.DataAccessException.class);
	}

	@Test
	void missingProgressGrantDisablesOnlyTheOptionalCapabilityAndItsExactAclContribution() throws Exception {
		installProgressSchema();
		jdbc.sql("create role pinpop_progress_reader nologin").update();
		jdbc.sql("grant usage on schema pinpop to pinpop_progress_reader").update();
		jdbc.sql("grant select on pinpop.extraction_jobs, public.flyway_schema_history to pinpop_progress_reader").update();
		try (var connection = source.getConnection()) {
			connection.createStatement().execute("set role pinpop_progress_reader");
			var scoped = JdbcClient.create(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection, true));
			assertThat(ExtractionProgressReadiness.ready(scoped)).isFalse();
			assertThat(new com.pinpop.extractionjob.bootstrap.ExtractionJobSchemaRequirement(() -> scoped)
					.requiredMigrationVersionedColumnPrivileges()).isEmpty();
			jdbc.sql("grant update(progress_stage) on pinpop.extraction_jobs to pinpop_progress_reader").update();
			assertThat(ExtractionProgressReadiness.ready(scoped)).isTrue();
			assertThat(new com.pinpop.extractionjob.bootstrap.ExtractionJobSchemaRequirement(() -> scoped)
					.requiredMigrationVersionedColumnPrivileges()).hasSize(1);
		} finally {
			jdbc.sql("drop owned by pinpop_progress_reader").update();
			jdbc.sql("drop role pinpop_progress_reader").update();
		}
	}

	@Test
	void progressWritesAreForwardOnlyFencedAndLeaveAllOtherJobAndNotificationFieldsUntouched() throws Exception {
		installProgressSchema();
		UUID id = insertQueuedJob();
		var lease = ((ExtractionJobWorkerStore.Execute) store.claim(id)).lease();
		var collect = com.pinpop.extractionjob.domain.ExtractionProgressStage.COLLECTING_SOURCE;
		var organize = com.pinpop.extractionjob.domain.ExtractionProgressStage.ORGANIZING_PLACES;
		var lookup = com.pinpop.extractionjob.domain.ExtractionProgressStage.CHECKING_LOCATIONS;
		assertThat(store.recordProgress(lease, collect)).isFalse();
		assertThat(store.markProviderDispatchStarted(lease)).isTrue();
		String before = jdbc.sql("select (to_jsonb(j) - 'progress_stage')::text from pinpop.extraction_jobs j where id = :id").param("id", id).query(String.class).single();
		String notification = jdbc.sql("select to_jsonb(n)::text from pinpop.extraction_job_notifications n where job_id = :id").param("id", id).query(String.class).single();
		assertThat(store.recordProgress(lease, collect)).isTrue();
		assertThat(store.recordProgress(lease, collect)).isFalse();
		for (int dimension = 0; dimension < 4; dimension++) {
			var stale = new ExtractionJobWorkerStore.Lease(dimension == 0 ? UUID.randomUUID() : id,
					dimension == 1 ? UUID.randomUUID() : OWNER, lease.normalizedUrl(),
					dimension == 2 ? lease.processingFence() + 1 : lease.processingFence(),
					dimension == 3 ? UUID.randomUUID() : lease.leaseToken(), lease.processingDeadlineAt(), lease.expiresAt());
			assertThat(store.recordProgress(stale, lookup)).isFalse();
		}
		assertThat(store.recordProgress(lease, lookup)).isTrue();
		assertThat(store.recordProgress(lease, organize)).isFalse();
		assertThat(jdbc.sql("select (to_jsonb(j) - 'progress_stage')::text from pinpop.extraction_jobs j where id = :id").param("id", id).query(String.class).single()).isEqualTo(before);
		assertThat(jdbc.sql("select to_jsonb(n)::text from pinpop.extraction_job_notifications n where job_id = :id").param("id", id).query(String.class).single()).isEqualTo(notification);
		store.failAfterDispatch(lease, ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, false);
		assertThat(store.recordProgress(lease, lookup)).isFalse();
	}

	@Test
	void progressDatabaseFailureIsIsolatedAndExpiredContentClearsItsCheckpoint() throws Exception {
		installProgressSchema();
		UUID id = insertQueuedJob();
		var lease = ((ExtractionJobWorkerStore.Execute) store.claim(id)).lease();
		store.markProviderDispatchStarted(lease);
		jdbc.sql("create function pinpop.reject_progress() returns trigger language plpgsql as $$ begin raise exception 'synthetic'; end $$").update();
		jdbc.sql("create trigger reject_progress before update of progress_stage on pinpop.extraction_jobs for each row execute function pinpop.reject_progress()").update();
		try {
			assertThat(store.recordProgress(lease, com.pinpop.extractionjob.domain.ExtractionProgressStage.COLLECTING_SOURCE)).isFalse();
			assertThat(status(id)).isEqualTo("PROCESSING");
		} finally {
			jdbc.sql("drop trigger reject_progress on pinpop.extraction_jobs").update();
			jdbc.sql("drop function pinpop.reject_progress()").update();
		}
		UUID expired = UUID.randomUUID(); insertJob(expired, 25);
		jdbc.sql("update pinpop.extraction_jobs set progress_stage = 'CHECKING_LOCATIONS' where id = :id").param("id", expired).update();
		jdbc.sql("alter table pinpop.extraction_jobs drop constraint extraction_jobs_progress_stage_check").update();
		store.sweepExpired();
		assertThat(jdbc.sql("select progress_stage is null and tombstoned_at is not null from pinpop.extraction_jobs where id = :id").param("id", expired).query(Boolean.class).single()).isTrue();
	}

	@Test
	void progressCannotOutliveLeaseDeadlineExpiryOrRetentionAuthorization() throws Exception {
		installProgressSchema();
		for (String boundary : List.of("lease", "deadline", "expiry", "retention")) {
			UUID id = insertQueuedJob();
			var lease = ((ExtractionJobWorkerStore.Execute) store.claim(id)).lease();
			store.markProviderDispatchStarted(lease);
			if (boundary.equals("lease")) jdbc.sql("update pinpop.extraction_jobs set lease_until = accepted_at where id = :id").param("id", id).update();
			if (boundary.equals("deadline") || boundary.equals("expiry")) jdbc.sql("""
					update pinpop.extraction_jobs set accepted_at = accepted_at - cast(:age as interval),
					created_at = created_at - cast(:age as interval),
					processing_deadline_at = processing_deadline_at - cast(:age as interval),
					expires_at = expires_at - cast(:age as interval),
					tombstone_expires_at = tombstone_expires_at - cast(:age as interval) where id = :id
					""").param("age", boundary.equals("deadline") ? "16 minutes" : "25 hours").param("id", id).update();
			var activeStore = boundary.equals("retention") ? new JdbcExtractionJobWorkerStore(jdbc,
					new TransactionTemplate(new JdbcTransactionManager(source)), cipher, digestKeys, new ObjectMapper(), false) : store;
			assertThat(activeStore.recordProgress(lease, com.pinpop.extractionjob.domain.ExtractionProgressStage.COLLECTING_SOURCE)).isFalse();
			assertThat(jdbc.sql("select progress_stage is null from pinpop.extraction_jobs where id = :id").param("id", id).query(Boolean.class).single()).isTrue();
		}
	}

	@Test
	void workerBudgetAndDispatchMarkerCommitAtomicallyAndExhaustionTerminatesWithoutMarker() {
		UUID session = insertActiveNativeSession();
		var jobs = jobStore();
		var first = (ExtractionJobStore.Accepted) jobs.admit(admission(session, UUID.randomUUID(),
				ExtractionJobOperation.HOST_CREATE, null, null, null));
		var second = (ExtractionJobStore.Accepted) jobs.admit(admission(session, UUID.randomUUID(),
				ExtractionJobOperation.HOST_CREATE, null, null, null));
		var transactions = new TransactionTemplate(new JdbcTransactionManager(source));
		var budget = new PaidProviderBudgetReservationService(
				new JdbcPaidProviderBudget(jdbc,
						new PaidAdmissionPolicy(true, 10, 1, 10_000, 1, 1, 10)));
		var budgetedStore = new JdbcExtractionJobWorkerStore(jdbc, transactions, cipher,
				digestKeys, new ObjectMapper(), true, () -> budget
						.reserve(PaidExtractionOperation.ASYNC_WORKER).accepted());

		var firstLease = ((ExtractionJobWorkerStore.Execute)
				budgetedStore.claim(first.job().jobId())).lease();
		assertThat(budgetedStore.admitProviderDispatch(firstLease))
				.isEqualTo(ExtractionJobWorkerStore.DispatchAdmission.STARTED);
		assertThat(jdbc.sql("""
				select provider_dispatch_started_at is not null
				from pinpop.extraction_jobs where id = :id
				""").param("id", first.job().jobId()).query(Boolean.class).single()).isTrue();
		assertThat(jdbc.sql("""
				select apify_used || ':' || gemini_used || ':' || kakao_used
				from pinpop.paid_extraction_budget_windows
				""").query(String.class).single()).isEqualTo("1:1:10");

		var secondLease = ((ExtractionJobWorkerStore.Execute)
				budgetedStore.claim(second.job().jobId())).lease();
		assertThat(budgetedStore.admitProviderDispatch(secondLease))
				.isEqualTo(ExtractionJobWorkerStore.DispatchAdmission.BUDGET_EXHAUSTED);
		assertThat(jdbc.sql("""
				select status || ':' || failure_code || ':' || retryable || ':'
				       || (provider_dispatch_started_at is null)
				from pinpop.extraction_jobs where id = :id
				""").param("id", second.job().jobId()).query(String.class).single())
				.isEqualTo("FAILED:PROVIDER_BUDGET_EXHAUSTED:true:true");
		assertThat(jdbc.sql("""
				select apify_used || ':' || gemini_used || ':' || kakao_used
				from pinpop.paid_extraction_budget_windows
				""").query(String.class).single()).isEqualTo("1:1:10");
	}

	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(strings={"REJECTED","RESPONSE_UNKNOWN"})
	void failedCapacityArmPreservesCommittedBudgetAndMarkerWithoutProviderOrRedelivery(String arm) throws Exception {
		UUID session=insertActiveNativeSession();
		var accepted=(ExtractionJobStore.Accepted)jobStore().admit(admission(session,UUID.randomUUID(),
				ExtractionJobOperation.HOST_CREATE,null,null,null));
		var transactions=new TransactionTemplate(new JdbcTransactionManager(source));
		var budget=new PaidProviderBudgetReservationService(new JdbcPaidProviderBudget(jdbc,
				new PaidAdmissionPolicy(true,10,1,10_000,2,2,20)));
		var workerStore=new JdbcExtractionJobWorkerStore(jdbc,transactions,cipher,digestKeys,new ObjectMapper(),true,
				()->budget.reserve(PaidExtractionOperation.ASYNC_WORKER).accepted());
		var capacity=org.mockito.Mockito.mock(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.class);
		org.mockito.Mockito.when(capacity.mode()).thenReturn(com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.Mode.SHARED);
		UUID ticket=UUID.randomUUID();
		org.mockito.Mockito.when(capacity.awaitWorker(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any())).thenReturn(ticket);
		org.mockito.Mockito.when(capacity.armWorkerOutcome(org.mockito.ArgumentMatchers.eq(ticket),org.mockito.ArgumentMatchers.eq(accepted.job().jobId()),
				org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.any())).thenReturn(
				com.pinpop.apifycapacity.application.port.in.SharedRunCapacity.WorkerArmOutcome.valueOf(arm));
		var worker=new com.pinpop.extractionjob.application.service.ExtractionJobWorkerService(workerStore,
				command->{throw new AssertionError("no provider after unsuccessful arm");},java.time.Clock.systemUTC(),capacity);
		assertThat(worker.run(accepted.job().jobId())).isEqualTo(com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase.Outcome.ACK);
		String expected=arm.equals("REJECTED") ? "INFRASTRUCTURE_UNAVAILABLE" : "PROCESSING_OUTCOME_UNKNOWN";
		assertThat(jdbc.sql("select status||':'||failure_code||':'||(provider_dispatch_started_at is not null) from pinpop.extraction_jobs where id=:id")
				.param("id",accepted.job().jobId()).query(String.class).single()).isEqualTo("FAILED:"+expected+":true");
		assertThat(jdbc.sql("select apify_used||':'||gemini_used||':'||kakao_used from pinpop.paid_extraction_budget_windows")
				.query(String.class).single()).isEqualTo("1:1:10");
		// Duplicate broker delivery observes the terminal job. It cannot reserve again or call a provider.
		assertThat(worker.run(accepted.job().jobId())).isEqualTo(com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase.Outcome.ACK);
		org.mockito.Mockito.verify(capacity,org.mockito.Mockito.times(1)).awaitWorker(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any());
		assertThat(jdbc.sql("select attempt_count from pinpop.extraction_jobs where id=:id").param("id",accepted.job().jobId()).query(Integer.class).single()).isOne();
		assertThat(jdbc.sql("select apify_used||':'||gemini_used||':'||kakao_used from pinpop.paid_extraction_budget_windows")
				.query(String.class).single()).isEqualTo("1:1:10");
		org.mockito.Mockito.verify(capacity).cancelBeforeStart(ticket);
	}

	@Test
	void dispatchMarkerWriteFailureRollsBackTheProviderBudgetReservation() {
		UUID session = insertActiveNativeSession();
		var jobs = jobStore();
		var accepted = (ExtractionJobStore.Accepted) jobs.admit(admission(session, UUID.randomUUID(),
				ExtractionJobOperation.HOST_CREATE, null, null, null));
		var transactions = new TransactionTemplate(new JdbcTransactionManager(source));
		var budget = new PaidProviderBudgetReservationService(
				new JdbcPaidProviderBudget(jdbc,
						new PaidAdmissionPolicy(true, 10, 1, 10_000, 1, 1, 10)));
		var budgetedStore = new JdbcExtractionJobWorkerStore(jdbc, transactions, cipher,
				digestKeys, new ObjectMapper(), true, () -> budget
						.reserve(PaidExtractionOperation.ASYNC_WORKER).accepted());
		var lease = ((ExtractionJobWorkerStore.Execute)
				budgetedStore.claim(accepted.job().jobId())).lease();
		jdbc.sql("""
				create function pinpop.reject_provider_dispatch_marker() returns trigger
				language plpgsql as $$ begin
				  raise exception 'test marker failure';
				end $$
				""").update();
		jdbc.sql("""
				create trigger reject_provider_dispatch_marker
				before update of provider_dispatch_started_at on pinpop.extraction_jobs
				for each row when (new.provider_dispatch_started_at is not null)
				execute function pinpop.reject_provider_dispatch_marker()
				""").update();

		assertThatThrownBy(() -> budgetedStore.admitProviderDispatch(lease))
				.hasMessageContaining("test marker failure");
		assertThat(jdbc.sql("select count(*) from pinpop.paid_extraction_budget_windows")
				.query(Long.class).single()).isZero();
		assertThat(jdbc.sql("""
				select provider_dispatch_started_at is null
				from pinpop.extraction_jobs where id = :id
				""").param("id", accepted.job().jobId()).query(Boolean.class).single()).isTrue();
	}

	@Test
	void providerDispatchInitialJobLockHonorsTheTransactionTimeout() throws Exception {
		UUID session = insertActiveNativeSession();
		var jobs = jobStore();
		var accepted = (ExtractionJobStore.Accepted) jobs.admit(admission(session, UUID.randomUUID(),
				ExtractionJobOperation.HOST_CREATE, null, null, null));
		var normalTransactions = new TransactionTemplate(new JdbcTransactionManager(source));
		var lease = ((ExtractionJobWorkerStore.Execute) new JdbcExtractionJobWorkerStore(
				jdbc, normalTransactions, cipher, digestKeys, new ObjectMapper(), true)
				.claim(accepted.job().jobId())).lease();
		var boundedTransactions = new TransactionTemplate(new JdbcTransactionManager(source));
		boundedTransactions.setTimeout(1);
		AtomicInteger budgetCalls = new AtomicInteger();
		var boundedStore = new JdbcExtractionJobWorkerStore(
				jdbc, boundedTransactions, cipher, digestKeys, new ObjectMapper(), true,
				() -> { budgetCalls.incrementAndGet(); return true; });
		AtomicReference<Throwable> failure = new AtomicReference<>();

		try (Connection blocker = source.getConnection();
				var statement = blocker.prepareStatement(
						"select id from pinpop.extraction_jobs where id = ? for update")) {
			blocker.setAutoCommit(false);
			statement.setObject(1, accepted.job().jobId());
			statement.executeQuery();
			Thread contender = Thread.ofPlatform().start(() -> {
				try { boundedStore.admitProviderDispatch(lease); }
				catch (Throwable thrown) { failure.set(thrown); }
			});
			contender.join(5_000);
			assertThat(contender.isAlive()).isFalse();
			assertThat(failure.get()).isInstanceOfAny(
					org.springframework.dao.DataAccessException.class,
					org.springframework.transaction.TransactionTimedOutException.class);
			blocker.rollback();
		}
		assertThat(budgetCalls.get()).isZero();
		assertThat(jdbc.sql("""
				select provider_dispatch_started_at is null
				from pinpop.extraction_jobs where id = :id
				""").param("id", accepted.job().jobId()).query(Boolean.class).single()).isTrue();
	}

	@Test
	void commitUnknownRedeliveryObservesTheMarkerWithoutDebitingBudgetAgain() {
		UUID session = insertActiveNativeSession();
		var jobs = jobStore();
		var accepted = (ExtractionJobStore.Accepted) jobs.admit(admission(session, UUID.randomUUID(),
				ExtractionJobOperation.HOST_CREATE, null, null, null));
		var normalTransactions = new TransactionTemplate(new JdbcTransactionManager(source));
		var normalBudget = new PaidProviderBudgetReservationService(
				new JdbcPaidProviderBudget(jdbc,
						new PaidAdmissionPolicy(true, 10, 1, 10_000, 2, 2, 20)));
		var normalStore = new JdbcExtractionJobWorkerStore(jdbc, normalTransactions, cipher,
				digestKeys, new ObjectMapper(), true, () -> normalBudget
						.reserve(PaidExtractionOperation.ASYNC_WORKER).accepted());
		var lease = ((ExtractionJobWorkerStore.Execute)
				normalStore.claim(accepted.job().jobId())).lease();
		var commitUnknownManager = new JdbcTransactionManager(source) {
			@Override
			protected void doCommit(DefaultTransactionStatus status) {
				super.doCommit(status);
				throw new TransactionSystemException("test commit outcome unknown");
			}
		};
		var unknownTransactions = new TransactionTemplate(commitUnknownManager);
		var unknownBudget = new PaidProviderBudgetReservationService(
				new JdbcPaidProviderBudget(jdbc,
						new PaidAdmissionPolicy(true, 10, 1, 10_000, 2, 2, 20)));
		var unknownStore = new JdbcExtractionJobWorkerStore(jdbc, unknownTransactions, cipher,
				digestKeys, new ObjectMapper(), true, () -> unknownBudget
						.reserve(PaidExtractionOperation.ASYNC_WORKER).accepted());

		assertThatThrownBy(() -> unknownStore.admitProviderDispatch(lease))
				.isInstanceOf(TransactionSystemException.class)
				.hasMessageContaining("outcome unknown");
		assertThat(normalStore.admitProviderDispatch(lease))
				.isEqualTo(ExtractionJobWorkerStore.DispatchAdmission.STALE);
		assertThat(jdbc.sql("""
				select apify_used || ':' || gemini_used || ':' || kakao_used
				from pinpop.paid_extraction_budget_windows
				""").query(String.class).single()).isEqualTo("1:1:10");
		assertThat(jdbc.sql("""
				select provider_dispatch_started_at is not null
				from pinpop.extraction_jobs where id = :id
				""").param("id", accepted.job().jobId()).query(Boolean.class).single()).isTrue();
	}

	@Test
	void validGrantAndOwnerAdmissionSurvivePushRevocationWithoutFreezingAPushBinding() {
		UUID session = insertActiveNativeSession();
		UUID installation = UUID.randomUUID();
		UUID epoch = UUID.randomUUID();
		var device = (DeviceRegistered) access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(
				OWNER, session, installation, epoch, 1, "IOS", "abcd", "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"));
		var grant = (GrantIssued) access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, installation, UUID.randomUUID(), epoch, 0, device.deviceRegistrationId()));
		assertThat(access.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(
				OWNER, session, installation, epoch, 2))).isEqualTo(Reason.OK);
		var authenticated = (NativeExtractionAccessUseCase.GrantAuthenticated) access.authenticateGrant(grant.grant());
		var jobs = jobStore();
		var host = (ExtractionJobStore.Accepted) jobs.admit(admission(session, UUID.randomUUID(),
				ExtractionJobOperation.HOST_CREATE, null, device.deviceRegistrationId(), null));
		var extension = (ExtractionJobStore.Accepted) jobs.admit(admission(session, UUID.randomUUID(),
				ExtractionJobOperation.EXTENSION_CREATE, null, device.deviceRegistrationId(), authenticated));
		for (UUID id : List.of(host.job().jobId(), extension.job().jobId())) {
			assertThat(jdbc.sql("select frozen_device_id is null and frozen_device_generation is null from pinpop.extraction_jobs where id = :id")
					.param("id", id).query(Boolean.class).single()).isTrue();
			assertThat(count("extraction_job_push_deliveries", "job_id", id)).isZero();
		}
		assertThat(jobs.admit(admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
				null, UUID.randomUUID(), null))).isEqualTo(new ExtractionJobStore.Rejected(
				com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.Reason.NOT_FOUND));
	}

	@Test
	void exactNextMutationCanReplaceInstallationEpochButOldDeleteCannotRevokeIt() {
		UUID session = insertActiveNativeSession();
		UUID installation = UUID.randomUUID();
		UUID oldEpoch = UUID.randomUUID();
		UUID newEpoch = UUID.randomUUID();
		var first = new NativeExtractionAccessUseCase.PutDeviceCommand(OWNER, session, installation,
				oldEpoch, 1, "IOS", "abcd", "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED");
		DeviceRegistered one = (DeviceRegistered) access.putDevice(first);
		assertThat(access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(OWNER, session,
				installation, newEpoch, 2, "IOS", "abcd", "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED")))
				.isEqualTo(new DeviceRegistered(one.deviceRegistrationId(), 2));
		assertRejected(access.putDevice(first), Reason.DEVICE_GENERATION_CONFLICT);
		assertThat(access.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(OWNER, session,
				installation, oldEpoch, 3))).isEqualTo(Reason.DEVICE_GENERATION_CONFLICT);
		var grant1 = (GrantIssued) access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, installation, UUID.randomUUID(), oldEpoch, 0, null));
		var grant2 = (GrantIssued) access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, installation, UUID.randomUUID(), newEpoch, 1, null));
		assertThat(grant2.generation()).isEqualTo(2);
		assertThat(access.authenticateGrant(grant1.grant())).isInstanceOf(GrantDenied.class);
		assertThat(access.revokeGrant(new NativeExtractionAccessUseCase.RevokeGrantCommand(OWNER, session,
				installation, oldEpoch, 2))).isEqualTo(Reason.GRANT_GENERATION_CONFLICT);
		assertThat(access.authenticateGrant(grant2.grant())).isInstanceOf(NativeExtractionAccessUseCase.GrantAuthenticated.class);
	}

	@Test
	void freshSameOwnerInstallationSupersedesAtomicallyAndFencesEveryLateMutation() {
		UUID oldSession = insertActiveNativeSession();
		UUID session = insertActiveNativeSession();
		UUID installation = UUID.randomUUID();
		UUID epoch = UUID.randomUUID();
		var oldCommand = deviceCommand(OWNER, oldSession, installation, epoch, "aabb1122");
		var old = (DeviceRegistered) access.putDevice(oldCommand);
		var grant = (GrantIssued) access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, oldSession, installation, UUID.randomUUID(), epoch, 0, old.deviceRegistrationId()));
		var authenticated = (NativeExtractionAccessUseCase.GrantAuthenticated) access.authenticateGrant(grant.grant());
		var accepted = (ExtractionJobStore.Accepted) jobStore().admit(admission(oldSession, UUID.randomUUID(),
				ExtractionJobOperation.HOST_CREATE, null, old.deviceRegistrationId(), null));
		UUID leasedPush = jdbc.sql("select id from pinpop.extraction_job_push_deliveries where job_id = :job")
				.param("job", accepted.job().jobId()).query(UUID.class).single();
		var lease = pushes.claim(1).getFirst();
		UUID pending = insertPush(insertQueuedJob(), old.deviceRegistrationId(), 1);
		UUID retryable = insertPush(insertQueuedJob(), old.deviceRegistrationId(), 1);
		jdbc.sql("update pinpop.extraction_job_push_deliveries set status = 'RETRYABLE' where id = :id")
				.param("id", retryable).update();
		String immutable = deviceImmutableSnapshot(old.deviceRegistrationId());
		String protectedRows = protectedRecoverySnapshot();

		var fresh = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "aabb1122");
		var registered = (DeviceRegistered) access.putDevice(fresh);
		assertThat(registered.deviceRegistrationId()).isNotEqualTo(old.deviceRegistrationId());
		assertThat(registered.clientGeneration()).isEqualTo(1);
		assertThat(deviceImmutableSnapshot(old.deviceRegistrationId())).isEqualTo(immutable);
		assertThat(protectedRecoverySnapshot()).isEqualTo(protectedRows);
		assertThat(access.authenticateGrant(grant.grant())).isEqualTo(authenticated);
		assertSuperseded(old.deviceRegistrationId());
		for (UUID push : List.of(pending, retryable, leasedPush)) {
			assertThat(jdbc.sql("select status from pinpop.extraction_job_push_deliveries where id = :id")
					.param("id", push).query(String.class).single()).isEqualTo("CANCELLED");
		}
		// Claimed deliveries retain PENDING status in this store and are cancelled too; stale leases cannot dispatch.
		var envelope = readEnvelope("native_notification_devices", "token", "id", registered.deviceRegistrationId());
		assertThat(cipher.decrypt(envelope, ExtractionEnvelopeAad.deviceToken(OWNER, registered.deviceRegistrationId(),
				fresh.installationId(), fresh.installationGeneration(), 1, fresh.environment(), fresh.bundleId())))
				.isEqualTo("aabb1122".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
		assertThatThrownBy(() -> cipher.decrypt(envelope, ExtractionEnvelopeAad.deviceToken(OWNER,
				old.deviceRegistrationId(), installation, epoch, 1, fresh.environment(), fresh.bundleId())))
				.isInstanceOf(RuntimeException.class);
		assertThat(access.putDevice(fresh)).isEqualTo(registered);
		assertThat(deviceImmutableSnapshot(old.deviceRegistrationId())).isEqualTo(immutable);
		String allDevices = recoveryTableSnapshot("native_notification_devices", null);
		for (var late : List.of(oldCommand,
				deviceMutation(oldCommand, oldSession, epoch, 2, "aabb1122"),
				deviceMutation(oldCommand, session, UUID.randomUUID(), 2, "ccddee11"),
				deviceMutation(oldCommand, session, epoch, 9, "ccddee11"))) {
			assertRejected(access.putDevice(late), Reason.DEVICE_GENERATION_CONFLICT);
			assertThat(recoveryTableSnapshot("native_notification_devices", null)).isEqualTo(allDevices);
		}
		for (var late : List.of(
				new NativeExtractionAccessUseCase.DeleteDeviceCommand(OWNER, oldSession, installation, epoch, 1),
				new NativeExtractionAccessUseCase.DeleteDeviceCommand(OWNER, oldSession, installation, epoch, 2),
				new NativeExtractionAccessUseCase.DeleteDeviceCommand(OWNER, session, installation, UUID.randomUUID(), 2))) {
			assertThat(access.deleteDevice(late)).isEqualTo(Reason.DEVICE_GENERATION_CONFLICT);
			assertThat(recoveryTableSnapshot("native_notification_devices", null)).isEqualTo(allDevices);
		}
		assertThat(pushes.dispatchable(lease)).isFalse();
		pushes.invalidateDevice(lease);
		assertThat(recoveryTableSnapshot("native_notification_devices", null)).isEqualTo(allDevices);
	}

	@Test
	void freshRecoveryAcceptsPermanentSameOwnerButNeverKnownInstallationOrUnknownAuth() {
		UUID oldSession = insertActiveNativeSession();
		UUID session = insertActiveNativeSession();
		var old = (DeviceRegistered) access.putDevice(deviceCommand(OWNER, oldSession,
				UUID.randomUUID(), UUID.randomUUID(), "0101aabb"));
		var fresh = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "0101aabb");
		String before = recoveryTableSnapshot("native_notification_devices", null);
		assertRejected(access.putDevice(deviceMutation(fresh, session, fresh.installationGeneration(), 2, fresh.token())),
				Reason.DEVICE_GENERATION_CONFLICT);
		for (CheckNativeDeliverySessionUseCase checker : List.<CheckNativeDeliverySessionUseCase>of(
				(owner, id) -> id.equals(oldSession) ? CheckNativeDeliverySessionUseCase.Disposition.TEMPORARILY_UNAVAILABLE
						: CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				(owner, id) -> id.equals(oldSession) ? null : CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				(owner, id) -> { if (id.equals(oldSession)) throw new IllegalStateException("synthetic auth failure");
					return CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE; })) {
			assertRejected(accessWith(checker).putDevice(fresh), Reason.FEATURE_UNAVAILABLE);
			assertThat(recoveryTableSnapshot("native_notification_devices", null)).isEqualTo(before);
		}
		var permanent = accessWith((owner, id) -> id.equals(oldSession)
				? CheckNativeDeliverySessionUseCase.Disposition.PERMANENTLY_INACTIVE
				: CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		var known = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "0101ccdd");
		access.putDevice(known);
		assertRejected(permanent.putDevice(deviceMutation(known, session, known.installationGeneration(), 2, fresh.token())),
				Reason.DEVICE_BINDING_CONFLICT);
		assertThat(access.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(OWNER, session,
				known.installationId(), known.installationGeneration(), 2))).isEqualTo(Reason.OK);
		assertRejected(permanent.putDevice(deviceMutation(known, session, known.installationGeneration(), 3, fresh.token())),
				Reason.DEVICE_BINDING_CONFLICT);
		assertThat(permanent.putDevice(fresh)).isInstanceOf(DeviceRegistered.class);
		assertSuperseded(old.deviceRegistrationId());
		String after = recoveryTableSnapshot("native_notification_devices", null);
		var inactive = accessWith((owner, id) -> CheckNativeDeliverySessionUseCase.Disposition.PERMANENTLY_INACTIVE);
		assertRejected(inactive.putDevice(deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "ffffeeee")),
				Reason.FEATURE_UNAVAILABLE);
		jdbc.sql("update pinpop.auth_sessions set idle_expires_at = transaction_timestamp() - interval '1 second' where id = :id")
				.param("id", session).update();
		assertRejected(access.putDevice(deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "ffffeeee")),
				Reason.FEATURE_UNAVAILABLE);
		assertThat(recoveryTableSnapshot("native_notification_devices", null)).isEqualTo(after);
	}

	@Test
	void recoveryEncryptionFailureRollsBackSupersedingAndDeliveryCancellation() {
		UUID session = insertActiveNativeSession();
		var old = (DeviceRegistered) access.putDevice(deviceCommand(OWNER, session,
				UUID.randomUUID(), UUID.randomUUID(), "11223344"));
		insertPush(insertQueuedJob(), old.deviceRegistrationId(), 1);
		String devices = recoveryTableSnapshot("native_notification_devices", null);
		String deliveries = recoveryTableSnapshot("extraction_job_push_deliveries", null);
		var failingCipher = new ExtractionDataCipher() {
			@Override public Envelope encrypt(byte[] value, byte[] aad) { throw new IllegalStateException("synthetic cipher failure"); }
			@Override public byte[] decrypt(Envelope value, byte[] aad) { return cipher.decrypt(value, aad); }
			@Override public String activeKeyId() { return cipher.activeKeyId(); }
		};
		var failing = new JdbcNativeExtractionAccessService(jdbc, new TransactionTemplate(new JdbcTransactionManager(source)),
				failingCipher, digestKeys, (owner, id) -> CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				new SecureRandom(), "com.sm17.pinpop.example", "SANDBOX");
		assertRejected(failing.putDevice(deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "11223344")),
				Reason.FEATURE_UNAVAILABLE);
		assertThat(recoveryTableSnapshot("native_notification_devices", null)).isEqualTo(devices);
		assertThat(recoveryTableSnapshot("extraction_job_push_deliveries", null)).isEqualTo(deliveries);
	}

	@Test
	void concurrentFreshSameOwnerRequestsConvergeAndLastSerializedInstallationWins() throws Exception {
		UUID session = insertActiveNativeSession();
		var old = (DeviceRegistered) access.putDevice(deviceCommand(OWNER, session,
				UUID.randomUUID(), UUID.randomUUID(), "55667788"));
		var first = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "55667788");
		var replay = concurrentDevices(first, first);
		assertThat(replay.get(0)).isEqualTo(replay.get(1)).isInstanceOf(DeviceRegistered.class);
		assertSuperseded(old.deviceRegistrationId());
		var left = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "55667788");
		var right = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "55667788");
		var results = concurrentDevices(left, right);
		assertThat(results).allMatch(DeviceRegistered.class::isInstance);
		UUID winner = jdbc.sql("select installation_id from pinpop.native_notification_devices where status = 'ACTIVE'")
				.query(UUID.class).single();
		var winningCommand = winner.equals(left.installationId()) ? left : right;
		var losingCommand = winner.equals(left.installationId()) ? right : left;
		String before = recoveryTableSnapshot("native_notification_devices", null);
		assertRejected(access.putDevice(losingCommand), Reason.DEVICE_GENERATION_CONFLICT);
		assertThat(recoveryTableSnapshot("native_notification_devices", null)).isEqualTo(before);
		assertThat(access.putDevice(winningCommand)).isInstanceOf(DeviceRegistered.class);
		assertThat(jdbc.sql("select count(*) from pinpop.native_notification_devices where status = 'ACTIVE'")
				.query(Long.class).single()).isOne();
	}

	@Test
	void delayedRecoveryCancelsDeliveriesCommittedAfterItsTransactionStarted() throws Exception {
		UUID session = insertActiveNativeSession();
		String token = "22334455";
		var original = (DeviceRegistered) access.putDevice(deviceCommand(OWNER, session,
				UUID.randomUUID(), UUID.randomUUID(), token));
		var transactionStarted = new java.util.concurrent.CountDownLatch(1);
		var release = new java.util.concurrent.CountDownLatch(1);
		var firstCheck = new java.util.concurrent.atomic.AtomicBoolean(true);
		var startedAt = new AtomicReference<Instant>();
		var delayed = accessWith((owner, id) -> {
			if (firstCheck.compareAndSet(true, false)) {
				startedAt.set(jdbc.sql("select transaction_timestamp()")
						.query(OffsetDateTime.class).single().toInstant());
				transactionStarted.countDown();
				try {
					if (!release.await(10, java.util.concurrent.TimeUnit.SECONDS)) {
						throw new IllegalStateException("recovery test barrier timeout");
					}
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(interrupted);
				}
			}
			return CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE;
		});
		var finalCommand = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), token);
		var recovery = java.util.concurrent.CompletableFuture.supplyAsync(() -> delayed.putDevice(finalCommand));
		try {
			assertThat(transactionStarted.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
			var intermediate = (DeviceRegistered) access.putDevice(deviceCommand(OWNER, session,
					UUID.randomUUID(), UUID.randomUUID(), token));
			var admitted = (ExtractionJobStore.Accepted) jobStore().admit(admission(session, UUID.randomUUID(),
					ExtractionJobOperation.HOST_CREATE, null, intermediate.deviceRegistrationId(), null));
			UUID push = jdbc.sql("select id from pinpop.extraction_job_push_deliveries where job_id = :job")
					.param("job", admitted.job().jobId()).query(UUID.class).single();
			assertThat(jdbc.sql("select created_at from pinpop.extraction_job_push_deliveries where id = :id")
					.param("id", push).query(OffsetDateTime.class).single().toInstant()).isAfter(startedAt.get());
			String protectedRows = protectedRecoverySnapshot();
			release.countDown();
			assertThat(recovery.get(10, java.util.concurrent.TimeUnit.SECONDS)).isInstanceOf(DeviceRegistered.class);
			assertSuperseded(original.deviceRegistrationId());
			assertSuperseded(intermediate.deviceRegistrationId());
			assertThat(jdbc.sql("select status from pinpop.extraction_job_push_deliveries where id = :id")
					.param("id", push).query(String.class).single()).isEqualTo("CANCELLED");
			assertThat(jdbc.sql("select cancelled_at >= created_at and updated_at = cancelled_at "
					+ "from pinpop.extraction_job_push_deliveries where id = :id")
					.param("id", push).query(Boolean.class).single()).isTrue();
			assertThat(protectedRecoverySnapshot()).isEqualTo(protectedRows);
			assertThat(jdbc.sql("select installation_id from pinpop.native_notification_devices where status = 'ACTIVE'")
					.query(UUID.class).single()).isEqualTo(finalCommand.installationId());
		} finally {
			release.countDown();
			recovery.get(10, java.util.concurrent.TimeUnit.SECONDS);
		}
	}

	@Test
	void recoveryWaitingOnAdmittedDeviceCancelsLaterDelivery() throws Exception {
		assertWaitingDeviceMutationCancelsDelivery(false);
	}

	@Test
	void deletionWaitingOnAdmittedDeviceCancelsLaterDelivery() throws Exception {
		assertWaitingDeviceMutationCancelsDelivery(true);
	}

	private void assertWaitingDeviceMutationCancelsDelivery(boolean delete) throws Exception {
		UUID session = insertActiveNativeSession();
		var oldCommand = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "abcde123");
		var old = (DeviceRegistered) access.putDevice(oldCommand);
		var mutationPid = new AtomicInteger();
		var mutationStarted = new java.util.concurrent.CountDownLatch(1);
		var waiting = accessWith((owner, id) -> {
			mutationPid.set(jdbc.sql("select pg_backend_pid()").query(Integer.class).single());
			mutationStarted.countDown();
			return CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE;
		});
		var fresh = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), oldCommand.token());
		var mutation = new AtomicReference<java.util.concurrent.CompletableFuture<Object>>();
		var pushId = new AtomicReference<UUID>();
		var protectedRows = new AtomicReference<String>();
		try {
			new TransactionTemplate(new JdbcTransactionManager(source)).executeWithoutResult(status -> {
				int admissionPid = jdbc.sql("select pg_backend_pid()").query(Integer.class).single();
				jdbc.sql("select id from pinpop.native_notification_devices where id = :id for update")
						.param("id", old.deviceRegistrationId()).query(UUID.class).single();
				mutation.set(java.util.concurrent.CompletableFuture.supplyAsync(() -> delete
						? waiting.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(OWNER, session,
								oldCommand.installationId(), oldCommand.installationGeneration(), 2))
						: waiting.putDevice(fresh)));
				try {
					assertThat(mutationStarted.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
					boolean blocked = false;
					long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
					while (System.nanoTime() < deadline) {
						blocked = jdbc.sql("select :admission = any(pg_blocking_pids(:mutation))")
								.param("admission", admissionPid).param("mutation", mutationPid.get())
								.query(Boolean.class).single();
						if (blocked) break;
						Thread.sleep(5);
					}
					assertThat(blocked).describedAs("mutation must wait on the actual device row lock").isTrue();
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(interrupted);
				}
				var admitted = (ExtractionJobStore.Accepted) jobStore().admit(admission(session, UUID.randomUUID(),
						ExtractionJobOperation.HOST_CREATE, null, old.deviceRegistrationId(), null));
				pushId.set(jdbc.sql("select id from pinpop.extraction_job_push_deliveries where job_id = :job")
						.param("job", admitted.job().jobId()).query(UUID.class).single());
				protectedRows.set(protectedRecoverySnapshot());
			});
			Object result = mutation.get().get(10, java.util.concurrent.TimeUnit.SECONDS);
			if (delete) {
				assertThat(result).isEqualTo(Reason.OK);
				assertThat(deviceStatus(old.deviceRegistrationId())).isEqualTo("REVOKED");
			} else {
				assertThat(result).isInstanceOf(DeviceRegistered.class);
				assertSuperseded(old.deviceRegistrationId());
				assertThat(jdbc.sql("select installation_id from pinpop.native_notification_devices where status = 'ACTIVE'")
						.query(UUID.class).single()).isEqualTo(fresh.installationId());
			}
			assertThat(jdbc.sql("select status from pinpop.extraction_job_push_deliveries where id = :id")
					.param("id", pushId.get()).query(String.class).single()).isEqualTo("CANCELLED");
			assertThat(jdbc.sql("select cancelled_at >= created_at and updated_at = cancelled_at "
					+ "from pinpop.extraction_job_push_deliveries where id = :id")
					.param("id", pushId.get()).query(Boolean.class).single()).isTrue();
			assertThat(protectedRecoverySnapshot()).isEqualTo(protectedRows.get());
		} finally {
			if (mutation.get() != null) mutation.get().get(10, java.util.concurrent.TimeUnit.SECONDS);
		}
	}

	@Test
	void exactActivePutRenewsTheSameDeviceAndCapsExpiryAtTheAuthenticatedSession() {
		UUID session = insertActiveNativeSession();
		var command = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "11223344");
		var registered = (DeviceRegistered) access.putDevice(command);
		ageRecoveryDevice(registered.deviceRegistrationId(), false);
		assertThat(access.putDevice(command)).isEqualTo(registered);
		assertThat(jdbc.sql("""
				select d.status='ACTIVE' and d.session_id=:session and d.client_generation=1
				    and d.last_seen_at>transaction_timestamp()-interval '1 minute'
				    and d.expires_at=s.absolute_expires_at
				from pinpop.native_notification_devices d join pinpop.auth_sessions s on s.id=d.session_id
				where d.id=:device
				""").param("session", session).param("device", registered.deviceRegistrationId()).query(Boolean.class).single()).isTrue();

		UUID successor = insertActiveNativeSession();
		assertRejected(access.putDevice(deviceMutation(command, successor, command.installationGeneration(), 1, command.token())),
				Reason.DEVICE_GENERATION_CONFLICT);
		assertThat(access.putDevice(deviceMutation(command, successor, command.installationGeneration(), 2, command.token())))
				.isEqualTo(new DeviceRegistered(registered.deviceRegistrationId(), 2));
		assertRejected(access.putDevice(command), Reason.DEVICE_GENERATION_CONFLICT);
	}

	@Test
	void ordinaryOffApnsAndExpiryRemainRecoverableWhileSupersedingFenceUsesExistingRetention() {
		UUID session = insertActiveNativeSession();
		for (String mode : List.of("off", "apns", "expiry")) {
			String token = mode.equals("off") ? "00112233" : mode.equals("apns") ? "44556677" : "8899aabb";
			var command = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), token);
			var registered = (DeviceRegistered) access.putDevice(command);
			long next = 2;
			if (mode.equals("off")) {
				assertThat(access.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(OWNER, session,
						command.installationId(), command.installationGeneration(), 2))).isEqualTo(Reason.OK);
				next = 3;
			} else if (mode.equals("apns")) {
				insertPush(insertQueuedJob(), registered.deviceRegistrationId(), 1);
				pushes.invalidateDevice(pushes.claim(1).getFirst());
			} else {
				ageRecoveryDevice(registered.deviceRegistrationId(), false);
				store.sweepExpired();
			}
			assertRejected(access.putDevice(command), mode.equals("off")
					? Reason.DEVICE_GENERATION_CONFLICT : Reason.DEVICE_BINDING_CONFLICT);
			assertThat(access.putDevice(deviceMutation(command, session, command.installationGeneration(), next, token)))
					.isEqualTo(new DeviceRegistered(registered.deviceRegistrationId(), next));
		}
		var oldCommand = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "aabbcc11");
		var old = (DeviceRegistered) access.putDevice(oldCommand);
		access.putDevice(deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), oldCommand.token()));
		ageRecoveryDevice(old.deviceRegistrationId(), false);
		store.sweepExpired();
		assertSuperseded(old.deviceRegistrationId());
		assertRejected(access.putDevice(oldCommand), Reason.DEVICE_GENERATION_CONFLICT);
		ageRecoveryDevice(old.deviceRegistrationId(), true);
		store.sweepExpired();
		assertThat(count("native_notification_devices", "id", old.deviceRegistrationId())).isZero();
		assertThat(access.putDevice(deviceMutation(oldCommand, session, UUID.randomUUID(), 1, "aabbcc22")))
				.isInstanceOf(DeviceRegistered.class);
	}

	@Test
	void recoveryMatchesRetainedDigestKeysAndRekeyNeverRestoresMarkerSecrets() {
		UUID session = insertActiveNativeSession();
		var old = (DeviceRegistered) access.putDevice(deviceCommand(OWNER, session,
				UUID.randomUUID(), UUID.randomUUID(), "1234abcd"));
		byte[] newKey = new byte[32];
		java.util.Arrays.fill(newKey, (byte) 8);
		var rotatingKeys = new InMemoryExtractionDigestKeys(Map.of("digest-v1", digestKeys.key("digest-v1"),
				"digest-v2", newKey), "digest-v2");
		var rotated = new JdbcNativeExtractionAccessService(jdbc, new TransactionTemplate(new JdbcTransactionManager(source)),
				cipher, rotatingKeys, (owner, id) -> CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				new SecureRandom(), "com.sm17.pinpop.example", "SANDBOX");
		var fresh = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "1234abcd");
		assertThat(rotated.putDevice(fresh)).isInstanceOf(DeviceRegistered.class);
		assertSuperseded(old.deviceRegistrationId());
		assertThat(jdbc.sql("select last_request_key_id from pinpop.native_notification_devices where id = :id")
				.param("id", old.deviceRegistrationId()).query(String.class).single()).isEqualTo("digest-v1");
		String before = recoveryTableSnapshot("native_notification_devices", null);
		assertThat(new JdbcExtractionEnvelopeRekeyWorker(jdbc, new TransactionTemplate(new JdbcTransactionManager(source)),
				cipher, true).rekeyOnce()).isZero();
		assertThat(recoveryTableSnapshot("native_notification_devices", null)).isEqualTo(before);
	}

	@Test
	void frozenLegacyMutationFixtureDemonstratesWhyMixedHandlersCannotServeSupersededRows() {
		UUID session = insertActiveNativeSession();
		var oldCommand = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), "ab12cd34");
		var old = (DeviceRegistered) access.putDevice(oldCommand);
		var fresh = deviceCommand(OWNER, session, UUID.randomUUID(), UUID.randomUUID(), oldCommand.token());
		access.putDevice(fresh);
		String before = recoveryTableSnapshot("native_notification_devices", null);
		assertRejected(access.putDevice(oldCommand), Reason.DEVICE_GENERATION_CONFLICT);
		var oldDelete = new NativeExtractionAccessUseCase.DeleteDeviceCommand(OWNER, session,
				oldCommand.installationId(), oldCommand.installationGeneration(), 2);
		assertThat(access.deleteDevice(oldDelete)).isEqualTo(Reason.DEVICE_GENERATION_CONFLICT);
		assertThat(recoveryTableSnapshot("native_notification_devices", null)).isEqualTo(before);
		assertThat(legacyExactPutReplay(oldCommand)).isEqualTo(old);
		assertThat(recoveryTableSnapshot("native_notification_devices", null)).isEqualTo(before);
		assertThat(legacyExactNextDelete(oldDelete)).isEqualTo(Reason.OK);
		assertThat(jdbc.sql("select status || ':' || last_operation || ':' || client_generation from pinpop.native_notification_devices where id = :id")
				.param("id", old.deviceRegistrationId()).query(String.class).single()).isEqualTo("REVOKED:DELETE:2");
		assertThat(access.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(OWNER, session,
				fresh.installationId(), fresh.installationGeneration(), 2))).isEqualTo(Reason.OK);
		// This ordinary exact-next path is unchanged in the old and new handlers once legacy DELETE erases the marker.
		assertThat(access.putDevice(deviceMutation(oldCommand, session, oldCommand.installationGeneration(), 3, oldCommand.token())))
				.isEqualTo(new DeviceRegistered(old.deviceRegistrationId(), 3));
	}

	private static NativeExtractionAccessUseCase.PutDeviceCommand deviceMutation(
			NativeExtractionAccessUseCase.PutDeviceCommand command, UUID session, UUID epoch, long generation, String token) {
		return new NativeExtractionAccessUseCase.PutDeviceCommand(command.ownerId(), session, command.installationId(),
				epoch, generation, command.platform(), token, command.environment(), command.bundleId(), command.permission());
	}

	private static void assertSuperseded(UUID id) {
		assertThat(jdbc.sql("""
				select status = 'REVOKED' and last_operation = 'PUT' and permission = 'DENIED'
				 and revoked_at is not null and token_digest_key_id is null and token_digest is null
				 and token_key_id is null and token_nonce is null and token_ciphertext is null
				 and environment is null and bundle_id is null
				from pinpop.native_notification_devices where id = :id
				""").param("id", id).query(Boolean.class).single()).isTrue();
	}

	private static String deviceImmutableSnapshot(UUID id) {
		return jdbc.sql("""
				select (to_jsonb(d) - array['status','permission','revoked_at','updated_at',
				 'token_digest_key_id','token_digest','token_key_id','token_nonce','token_ciphertext','environment','bundle_id'])::text
				from pinpop.native_notification_devices d where id = :id
				""").param("id", id).query(String.class).single();
	}

	private static String recoveryTableSnapshot(String table, UUID id) {
		// Test-only closed table names; no request value is interpolated into SQL.
		assertThat(List.of("native_notification_devices", "extraction_job_push_deliveries", "extraction_jobs",
				"extraction_job_results", "extraction_job_outbox", "extraction_job_quotas", "extraction_job_notifications",
				"native_share_ingestion_grants")).contains(table);
		var query = jdbc.sql("select coalesce(jsonb_agg(to_jsonb(t) order by to_jsonb(t)::text), '[]'::jsonb)::text from pinpop."
				+ table + " t" + (id == null ? "" : " where id = :id"));
		if (id != null) query = query.param("id", id);
		return query.query(String.class).single();
	}

	private static String protectedRecoverySnapshot() {
		return String.join("\n", List.of("extraction_jobs", "extraction_job_results", "extraction_job_outbox",
				"extraction_job_quotas", "extraction_job_notifications", "native_share_ingestion_grants")
				.stream().map(table -> recoveryTableSnapshot(table, null)).toList());
	}

	private static List<NativeExtractionAccessUseCase.DeviceResult> concurrentDevices(
			NativeExtractionAccessUseCase.PutDeviceCommand first, NativeExtractionAccessUseCase.PutDeviceCommand second)
			throws Exception {
		var start = new java.util.concurrent.CountDownLatch(1);
		java.util.function.Function<NativeExtractionAccessUseCase.PutDeviceCommand, NativeExtractionAccessUseCase.DeviceResult> run = command -> {
			try { start.await(); } catch (InterruptedException failure) { throw new RuntimeException(failure); }
			return access.putDevice(command);
		};
		var a = java.util.concurrent.CompletableFuture.supplyAsync(() -> run.apply(first));
		var b = java.util.concurrent.CompletableFuture.supplyAsync(() -> run.apply(second));
		start.countDown();
		return List.of(a.get(5, java.util.concurrent.TimeUnit.SECONDS), b.get(5, java.util.concurrent.TimeUnit.SECONDS));
	}

	private static void ageRecoveryDevice(UUID id, boolean pastRetention) {
		jdbc.sql("""
				update pinpop.native_notification_devices set created_at = transaction_timestamp() - interval '32 days',
				 last_seen_at = transaction_timestamp() - cast(:age as interval), expires_at = transaction_timestamp() - interval '1 second'
				where id = :id
				""").param("id", id).param("age", pastRetention ? "31 days" : "1 day").update();
	}

	// Focused replay/DELETE fixture frozen from 590c61f290's pre-recovery mutator. It is not an old binary/fleet test.
	private static DeviceRegistered legacyExactPutReplay(NativeExtractionAccessUseCase.PutDeviceCommand command) {
		return jdbc.sql("""
				select id, client_generation, last_operation, last_request_key_id, last_request_verifier
				from pinpop.native_notification_devices where owner_id = :owner and installation_id = :installation
				""").param("owner", command.ownerId()).param("installation", command.installationId())
				.query((rs, row) -> {
					byte[] supplied = com.pinpop.extractionjob.domain.ExtractionPurposeDigests.hmac(
							digestKeys.key(rs.getString("last_request_key_id")), "pinpop.native-notification-device.mutation.v1",
							"PUT", command.ownerId().toString(), command.sessionId().toString(), command.installationId().toString(),
							command.installationGeneration().toString(), Long.toString(command.clientGeneration()), command.platform(),
							command.token(), command.environment(), command.bundleId(), command.permission());
					assertThat(rs.getLong("client_generation")).isEqualTo(command.clientGeneration());
					assertThat(rs.getString("last_operation")).isEqualTo("PUT");
					assertThat(ExtractionJobRequestDigests.constantTimeEquals(rs.getBytes("last_request_verifier"), supplied)).isTrue();
					return new DeviceRegistered(rs.getObject("id", UUID.class), command.clientGeneration());
				}).single();
	}

	private static Reason legacyExactNextDelete(NativeExtractionAccessUseCase.DeleteDeviceCommand command) {
		return new TransactionTemplate(new JdbcTransactionManager(source)).execute(status -> {
			var row = jdbc.sql("select id, client_generation, installation_generation from pinpop.native_notification_devices where owner_id = :owner and installation_id = :installation for update")
					.param("owner", command.ownerId()).param("installation", command.installationId()).query().singleRow();
			assertThat(((Number) row.get("client_generation")).longValue() + 1).isEqualTo(command.clientGeneration());
			assertThat(row.get("installation_generation")).isEqualTo(command.installationGeneration());
			String keyId = digestKeys.activeKeyId();
			byte[] verifier = com.pinpop.extractionjob.domain.ExtractionPurposeDigests.hmac(digestKeys.key(keyId),
					"pinpop.native-notification-device.mutation.v1", "DELETE", command.ownerId().toString(), command.sessionId().toString(),
					command.installationId().toString(), command.installationGeneration().toString(), Long.toString(command.clientGeneration()),
					null, null, null, null, null);
			jdbc.sql("""
					update pinpop.native_notification_devices set session_id = :session, client_generation = :generation,
					 last_operation = 'DELETE', last_request_key_id = :key, last_request_verifier = :verifier,
					 token_digest_key_id = null, token_digest = null, token_key_id = null, token_nonce = null,
					 token_ciphertext = null, environment = null, bundle_id = null, permission = 'DENIED', status = 'REVOKED',
					 last_seen_at = transaction_timestamp(), revoked_at = coalesce(revoked_at, transaction_timestamp()), updated_at = transaction_timestamp()
					where id = :id
					""").param("session", command.sessionId()).param("generation", command.clientGeneration()).param("key", keyId)
					.param("verifier", verifier).param("id", row.get("id")).update();
			jdbc.sql("update pinpop.extraction_job_push_deliveries set status = 'CANCELLED', updated_at = transaction_timestamp() where device_id = :id and device_generation = :generation and status in ('PENDING','RETRYABLE')")
					.param("id", row.get("id")).param("generation", ((Number) row.get("client_generation")).longValue()).update();
			return Reason.OK;
		});
	}

	@Test
	void tokenTakeoverRequiresPermanentOldSessionInactivityAndFailsClosedOtherwise() {
		UUID newOwner = UUID.randomUUID();
		insertOwner(newOwner);
		UUID newSession = insertActiveNativeSession(newOwner);

		for (var blocked : List.of(
				CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				CheckNativeDeliverySessionUseCase.Disposition.TEMPORARILY_UNAVAILABLE)) {
			UUID oldSession = insertActiveNativeSession();
			String token = blocked == CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE
					? "01020304" : "11121314";
			var old = (DeviceRegistered) access.putDevice(deviceCommand(
					OWNER, oldSession, UUID.randomUUID(), UUID.randomUUID(), token));
			var scoped = accessWith((owner, session) -> session.equals(oldSession)
					? blocked : CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
			var result = scoped.putDevice(deviceCommand(
					newOwner, newSession, UUID.randomUUID(), UUID.randomUUID(), token));
			Reason expected = blocked == CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE
					? Reason.DEVICE_BINDING_CONFLICT : Reason.FEATURE_UNAVAILABLE;
			assertThat(result).isEqualTo(new AccessRejected(expected));
			assertThat(deviceStatus(old.deviceRegistrationId())).isEqualTo("ACTIVE");
		}

		UUID permanentSession = insertActiveNativeSession();
		var permanentOld = (DeviceRegistered) access.putDevice(deviceCommand(
				OWNER, permanentSession, UUID.randomUUID(), UUID.randomUUID(), "21222324"));
		UUID replacementInstallation = UUID.randomUUID();
		var permanent = accessWith((owner, session) -> session.equals(permanentSession)
				? CheckNativeDeliverySessionUseCase.Disposition.PERMANENTLY_INACTIVE
				: CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		var replacement = permanent.putDevice(deviceCommand(
				newOwner, newSession, replacementInstallation, UUID.randomUUID(), "21222324"));
		assertThat(replacement).isInstanceOf(DeviceRegistered.class);
		assertThat(deviceStatus(permanentOld.deviceRegistrationId()))
				.isEqualTo("PERMANENTLY_INACTIVE");
		assertThat(jdbc.sql("select status from pinpop.native_notification_devices where owner_id = :owner and installation_id = :installation")
				.param("owner", newOwner).param("installation", replacementInstallation)
				.query(String.class).single()).isEqualTo("ACTIVE");

		UUID failingSession = insertActiveNativeSession();
		var failingOld = (DeviceRegistered) access.putDevice(deviceCommand(
				OWNER, failingSession, UUID.randomUUID(), UUID.randomUUID(), "31323334"));
		UUID rejectedInstallation = UUID.randomUUID();
		var failing = accessWith((owner, session) -> {
			if (session.equals(failingSession)) throw new IllegalStateException("auth unavailable");
			return CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE;
		});
		assertThat(failing.putDevice(deviceCommand(
				newOwner, newSession, rejectedInstallation, UUID.randomUUID(), "31323334")))
				.isEqualTo(new AccessRejected(Reason.FEATURE_UNAVAILABLE));
		assertThat(deviceStatus(failingOld.deviceRegistrationId())).isEqualTo("ACTIVE");
		assertThat(jdbc.sql("select count(*) from pinpop.native_notification_devices where owner_id = :owner and installation_id = :installation")
				.param("owner", newOwner).param("installation", rejectedInstallation)
				.query(Long.class).single()).isZero();
	}

	@Test
	void concurrentOppositeOwnerTakeoversLeaveOneBindingAndFenceLateOldMutations()
			throws Exception {
		UUID lowerOwner = UUID.fromString("00000000-0000-4000-8000-000000000004");
		UUID higherOwner = UUID.fromString("f0000000-0000-4000-8000-000000000005");
		insertOwner(lowerOwner);
		insertOwner(higherOwner);
		UUID oldSession = insertActiveNativeSession();
		UUID lowerSession = insertActiveNativeSession(lowerOwner);
		UUID higherSession = insertActiveNativeSession(higherOwner);
		UUID oldInstallation = UUID.randomUUID();
		UUID oldEpoch = UUID.randomUUID();
		String token = "41424344";
		var oldDevice = (DeviceRegistered) access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(
				OWNER, oldSession, oldInstallation, oldEpoch, 1, "IOS", token,
				"SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"));
		var takeover = accessWith((owner, session) -> session.equals(oldSession)
				? CheckNativeDeliverySessionUseCase.Disposition.PERMANENTLY_INACTIVE
				: CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE);
		UUID lowerInstallation = UUID.randomUUID();
		UUID higherInstallation = UUID.randomUUID();
		var lowerCommand = new NativeExtractionAccessUseCase.PutDeviceCommand(
				lowerOwner, lowerSession, lowerInstallation, UUID.randomUUID(), 1,
				"IOS", token, "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED");
		var higherCommand = new NativeExtractionAccessUseCase.PutDeviceCommand(
				higherOwner, higherSession, higherInstallation, UUID.randomUUID(), 1,
				"IOS", token, "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED");
		var start = new java.util.concurrent.CountDownLatch(1);
		java.util.function.Supplier<NativeExtractionAccessUseCase.DeviceResult> lower = () -> {
			try { start.await(); }
			catch (InterruptedException failure) { throw new RuntimeException(failure); }
			return takeover.putDevice(lowerCommand);
		};
		java.util.function.Supplier<NativeExtractionAccessUseCase.DeviceResult> higher = () -> {
			try { start.await(); }
			catch (InterruptedException failure) { throw new RuntimeException(failure); }
			return takeover.putDevice(higherCommand);
		};
		var lowerResult = java.util.concurrent.CompletableFuture.supplyAsync(lower);
		var higherResult = java.util.concurrent.CompletableFuture.supplyAsync(higher);
		start.countDown();
		var results = List.of(lowerResult.get(5, java.util.concurrent.TimeUnit.SECONDS),
				higherResult.get(5, java.util.concurrent.TimeUnit.SECONDS));
		assertThat(results.stream().filter(DeviceRegistered.class::isInstance).count()).isOne();
		assertThat(results.stream().filter(result -> result.equals(
				new AccessRejected(Reason.DEVICE_BINDING_CONFLICT))).count()).isOne();
		assertThat(deviceStatus(oldDevice.deviceRegistrationId())).isEqualTo("PERMANENTLY_INACTIVE");
		byte[] tokenDigest = jdbc.sql("select token_digest from pinpop.native_notification_devices where id = :id")
				.param("id", ((DeviceRegistered) results.stream()
						.filter(DeviceRegistered.class::isInstance).findFirst().orElseThrow())
						.deviceRegistrationId())
				.query(byte[].class).single();
		assertThat(jdbc.sql("""
				select count(*) from pinpop.native_notification_devices
				where token_digest = :digest and status = 'ACTIVE'
				""").param("digest", tokenDigest).query(Long.class).single()).isOne();

		var latePut = takeover.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(
				OWNER, oldSession, oldInstallation, oldEpoch, 1, "IOS", token,
				"SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"));
		assertThat(latePut).isNotInstanceOf(DeviceRegistered.class);
		assertThat(takeover.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(
				OWNER, oldSession, oldInstallation, oldEpoch, 2)))
				.isNotEqualTo(Reason.OK);
		assertThat(jdbc.sql("""
				select count(*) from pinpop.native_notification_devices
				where token_digest = :digest and status = 'ACTIVE'
				""").param("digest", tokenDigest).query(Long.class).single()).isOne();
	}

	@Test
	void concurrentCallerReplayCreatesExactlyOneJobOutboxAndQuotaCharge() throws Exception {
		UUID session = insertActiveNativeSession();
		var command = admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE, null, null, null);
		var jobs = jobStore();
		var start = new java.util.concurrent.CountDownLatch(1);
		java.util.function.Supplier<ExtractionJobStore.Admission> action = () -> {
			try { start.await(); } catch (InterruptedException error) { throw new RuntimeException(error); }
			return jobs.admit(command);
		};
		var a = java.util.concurrent.CompletableFuture.supplyAsync(action);
		var b = java.util.concurrent.CompletableFuture.supplyAsync(action);
		start.countDown();
		var results = List.of(a.get(5, java.util.concurrent.TimeUnit.SECONDS), b.get(5, java.util.concurrent.TimeUnit.SECONDS));
		assertThat(results.stream().filter(ExtractionJobStore.Accepted.class::isInstance).count()).isOne();
		assertThat(results.stream().filter(ExtractionJobStore.Replay.class::isInstance).count()).isOne();
		assertThat(jdbc.sql("select count(*) from pinpop.extraction_jobs").query(Long.class).single()).isOne();
		assertThat(jdbc.sql("select count(*) from pinpop.extraction_job_outbox").query(Long.class).single()).isOne();
		assertThat(jdbc.sql("select accepted_count from pinpop.extraction_job_quotas where owner_id = :owner")
				.param("owner", OWNER).query(Integer.class).single()).isOne();
		assertThat(jobs.admit(admission(session, command.clientRequestId(), ExtractionJobOperation.RETRY,
				UUID.randomUUID(), null, null))).isEqualTo(new ExtractionJobStore.Rejected(
				com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.Reason.IDEMPOTENCY_CONFLICT));
	}

	@Test
	void ownerNonterminalQuotaAcceptsExactlyThreeUnderConcurrencyAndReplayIsFree()
			throws Exception {
		UUID session = insertActiveNativeSession();
		var jobs = jobStore();
		var first = admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
				null, null, null);
		assertThat(jobs.admit(first)).isInstanceOf(ExtractionJobStore.Accepted.class);
		var commands = List.of(
				admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
						null, null, null),
				admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
						null, null, null),
				admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
						null, null, null));
		var outcomes = concurrentAdmissions(jobs, commands);
		assertThat(outcomes.stream().filter(ExtractionJobStore.Accepted.class::isInstance))
				.hasSize(2);
		assertThat(outcomes.stream().filter(this::rateLimited)
				.map(outcome -> ((ExtractionJobStore.Rejected) outcome).userQuota()))
				.containsExactly(true);
		assertThat(jdbc.sql("select count(*) from pinpop.extraction_jobs where owner_id = :owner and status in ('QUEUED','PROCESSING')")
				.param("owner", OWNER).query(Long.class).single()).isEqualTo(3);
		assertThat(jobs.admit(first)).isInstanceOf(ExtractionJobStore.Replay.class);
		assertThat(jdbc.sql("select accepted_count from pinpop.extraction_job_quotas where owner_id = :owner")
				.param("owner", OWNER).query(Integer.class).single()).isEqualTo(3);
	}

	@Test
	void ownerHourlyQuotaAcceptsTwentiethUnderConcurrencyAndReplayIsFree()
			throws Exception {
		UUID session = insertActiveNativeSession();
		seedJobs(OWNER, 19, "READY");
		moveOwnerJobsIntoCurrentHour(OWNER);
		var jobs = jobStore();
		var commands = List.of(
				admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
						null, null, null),
				admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
						null, null, null));
		var outcomes = concurrentAdmissions(jobs, commands);
		assertThat(outcomes.stream().filter(ExtractionJobStore.Accepted.class::isInstance))
				.hasSize(1);
		assertThat(outcomes.stream().filter(this::rateLimited)
				.map(outcome -> ((ExtractionJobStore.Rejected) outcome).userQuota()))
				.containsExactly(true);
		int acceptedIndex = outcomes.getFirst() instanceof ExtractionJobStore.Accepted ? 0 : 1;
		assertThat(jobs.admit(commands.get(acceptedIndex)))
				.isInstanceOf(ExtractionJobStore.Replay.class);
		assertThat(jdbc.sql("""
				select count(*) from pinpop.extraction_jobs
				where owner_id = :owner
				  and accepted_at >= date_trunc('hour', transaction_timestamp())
				""").param("owner", OWNER).query(Long.class).single()).isEqualTo(20);
	}

	@Test
	void ownerDailyQuotaAcceptsHundredthUnderConcurrencyAndReplayIsFree()
			throws Exception {
		UUID session = insertActiveNativeSession();
		jdbc.sql("""
				insert into pinpop.extraction_job_quotas (
				 owner_id, utc_date, accepted_count, expires_at, updated_at
				) values (
				 :owner, (transaction_timestamp() at time zone 'UTC')::date, 99,
				 date_trunc('day', transaction_timestamp()) + interval '49 hours',
				 transaction_timestamp()
				)
				""").param("owner", OWNER).update();
		var jobs = jobStore();
		var commands = List.of(
				admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
						null, null, null),
				admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
						null, null, null));
		var outcomes = concurrentAdmissions(jobs, commands);
		assertThat(outcomes.stream().filter(ExtractionJobStore.Accepted.class::isInstance))
				.hasSize(1);
		assertThat(outcomes.stream().filter(this::rateLimited)
				.map(outcome -> ((ExtractionJobStore.Rejected) outcome).userQuota()))
				.containsExactly(true);
		int acceptedIndex = outcomes.getFirst() instanceof ExtractionJobStore.Accepted ? 0 : 1;
		assertThat(jobs.admit(commands.get(acceptedIndex)))
				.isInstanceOf(ExtractionJobStore.Replay.class);
		assertThat(jdbc.sql("select accepted_count from pinpop.extraction_job_quotas where owner_id = :owner")
				.param("owner", OWNER).query(Integer.class).single()).isEqualTo(100);
	}

	@Test
	void admissionReadsDatabaseClockAfterWaitingForTheDeviceBindingLock() throws Exception {
		UUID session = insertActiveNativeSession();
		UUID installation = UUID.randomUUID();
		UUID epoch = UUID.randomUUID();
		var device = (DeviceRegistered) access.putDevice(
				new NativeExtractionAccessUseCase.PutDeviceCommand(
						OWNER, session, installation, epoch, 1, "IOS", "abcd",
						"SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"));
		var jobs = jobStore();
		try (Connection held = source.getConnection()) {
			held.setAutoCommit(false);
			try (var statement = held.prepareStatement("""
					select id from pinpop.native_notification_devices
					where id = ? for update
					""")) {
				statement.setObject(1, device.deviceRegistrationId());
				assertThat(statement.executeQuery().next()).isTrue();
			}
			var pending = java.util.concurrent.CompletableFuture.supplyAsync(() -> jobs.admit(
					admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
							null, device.deviceRegistrationId(), null)));
			try {
				long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
				while (jdbc.sql("""
						select count(*) from pg_stat_activity
						where wait_event_type = 'Lock'
						  and query like '%native_notification_devices%'
						""").query(Long.class).single() == 0 && System.nanoTime() < deadline) {
					Thread.sleep(10);
				}
				assertThat(pending).isNotDone();
				Instant releasedAfter = jdbc.sql("select clock_timestamp()")
						.query(OffsetDateTime.class).single().toInstant();
				held.rollback();
				var accepted = (ExtractionJobStore.Accepted) pending.get(
						5, java.util.concurrent.TimeUnit.SECONDS);
				assertThat(accepted.job().acceptedAt()).isAfterOrEqualTo(releasedAfter);
			}
			finally {
				if (!held.getAutoCommit()) held.rollback();
			}
		}
	}

	@Test
	void globalNonterminalQuotaAcceptsHundredthUnderConcurrencyAndReplayIsFree()
			throws Exception {
		UUID other = UUID.randomUUID();
		insertOwner(other);
		seedJobs(other, 99, "QUEUED");
		UUID session = insertActiveNativeSession();
		var jobs = jobStore();
		var commands = List.of(
				admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
						null, null, null),
				admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
						null, null, null));
		var outcomes = concurrentAdmissions(jobs, commands);
		assertThat(outcomes.stream().filter(ExtractionJobStore.Accepted.class::isInstance))
				.hasSize(1);
		assertThat(outcomes.stream().filter(this::rateLimited)
				.map(outcome -> ((ExtractionJobStore.Rejected) outcome).userQuota()))
				.containsExactly(false);
		int acceptedIndex = outcomes.getFirst() instanceof ExtractionJobStore.Accepted ? 0 : 1;
		assertThat(jobs.admit(commands.get(acceptedIndex)))
				.isInstanceOf(ExtractionJobStore.Replay.class);
		assertThat(jdbc.sql("select count(*) from pinpop.extraction_jobs where status in ('QUEUED','PROCESSING')")
				.query(Long.class).single()).isEqualTo(100);
	}

	@Test
	void globalDailyQuotaAcceptsFiveHundredthUnderConcurrencyAndReplayIsFree()
			throws Exception {
		UUID other = UUID.randomUUID();
		insertOwner(other);
		seedJobs(other, 499, "READY", true);
		UUID session = insertActiveNativeSession();
		var jobs = jobStore();
		var commands = List.of(
				admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
						null, null, null),
				admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
						null, null, null));
		var outcomes = concurrentAdmissions(jobs, commands);
		assertThat(outcomes.stream().filter(ExtractionJobStore.Accepted.class::isInstance))
				.hasSize(1);
		assertThat(outcomes.stream().filter(this::rateLimited)
				.map(outcome -> ((ExtractionJobStore.Rejected) outcome).userQuota()))
				.containsExactly(false);
		int acceptedIndex = outcomes.getFirst() instanceof ExtractionJobStore.Accepted ? 0 : 1;
		assertThat(jobs.admit(commands.get(acceptedIndex)))
				.isInstanceOf(ExtractionJobStore.Replay.class);
		// Admission uses a UTC day, independently of the JDBC session/JVM time zone.
		assertThat(jdbc.sql("""
				select count(*) from pinpop.extraction_jobs
				where (accepted_at at time zone 'UTC')::date
				    = (transaction_timestamp() at time zone 'UTC')::date
				""")
				.query(Long.class).single()).isEqualTo(500);
	}

	@Test
	void callerReplayPrecedesParentPurgeAndDeviceRotationWhileChangedInputConflicts() {
		UUID session = insertActiveNativeSession();
		var jobs = jobStore();
		UUID installation = UUID.randomUUID();
		UUID epoch = UUID.randomUUID();
		var device = (DeviceRegistered) access.putDevice(
				new NativeExtractionAccessUseCase.PutDeviceCommand(
						OWNER, session, installation, epoch, 1, "IOS", "aabbccdd",
						"SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"));
		var host = admission(session, UUID.randomUUID(), ExtractionJobOperation.HOST_CREATE,
				null, device.deviceRegistrationId(), null);
		var acceptedHost = (ExtractionJobStore.Accepted) jobs.admit(host);
		String hostDigests = jobDigests(acceptedHost.job().jobId());

		assertThat(access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(
				OWNER, session, installation, epoch, 2, "IOS", "eeff",
				"SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED")))
				.isInstanceOf(DeviceRegistered.class);
		assertThat(access.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(
				OWNER, session, installation, epoch, 3))).isEqualTo(Reason.OK);
		assertThat(jobs.admit(host)).isInstanceOf(ExtractionJobStore.Replay.class);
		assertThat(jobDigests(acceptedHost.job().jobId())).isEqualTo(hostDigests);
		assertThat(jobs.admit(admission(session, host.clientRequestId(),
				ExtractionJobOperation.HOST_CREATE, null, UUID.randomUUID(), null)))
				.isEqualTo(new ExtractionJobStore.Rejected(
						com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.Reason.IDEMPOTENCY_CONFLICT));

		UUID parent = insertRetryableFailedJob();
		var retry = admission(session, UUID.randomUUID(), ExtractionJobOperation.RETRY,
				parent, null, null);
		var acceptedRetry = (ExtractionJobStore.Accepted) jobs.admit(retry);
		String retryDigests = jobDigests(acceptedRetry.job().jobId());
		jdbc.sql("delete from pinpop.extraction_jobs where id = :id")
				.param("id", parent).update();
		assertThat(jobs.admit(retry)).isInstanceOf(ExtractionJobStore.Replay.class);
		assertThat(jobDigests(acceptedRetry.job().jobId())).isEqualTo(retryDigests);
		assertThat(jobs.admit(admission(session, retry.clientRequestId(),
				ExtractionJobOperation.RETRY, UUID.randomUUID(), null, null)))
				.isEqualTo(new ExtractionJobStore.Rejected(
						com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.Reason.IDEMPOTENCY_CONFLICT));
	}

	private boolean rateLimited(ExtractionJobStore.Admission admission) {
		return admission instanceof ExtractionJobStore.Rejected rejected
            && rejected.reason() == com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.Reason.RATE_LIMITED;
	}

	private static List<ExtractionJobStore.Admission> concurrentAdmissions(
			JdbcExtractionJobStore jobs, List<ExtractionJobStore.AdmissionCommand> commands)
			throws Exception {
		var start = new java.util.concurrent.CountDownLatch(1);
		var futures = commands.stream().map(command ->
				java.util.concurrent.CompletableFuture.supplyAsync(() -> {
					try {
						start.await();
					}
					catch (InterruptedException error) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException(error);
					}
					return jobs.admit(command);
				})).toList();
		start.countDown();
		var outcomes = new java.util.ArrayList<ExtractionJobStore.Admission>();
		for (var future : futures) {
			outcomes.add(future.get(10, java.util.concurrent.TimeUnit.SECONDS));
		}
		return outcomes;
	}

	private static String jobDigests(UUID jobId) {
		return jdbc.sql("""
				select caller_hmac_key_id || ':' || encode(caller_hmac, 'hex') || ':'
				       || effective_hmac_key_id || ':' || encode(effective_hmac, 'hex')
				from pinpop.extraction_jobs where id = :id
				""").param("id", jobId).query(String.class).single();
	}

	@Test
	void rightsWithdrawalConvergesToFailedInsteadOfPermanent503WithoutProofIssuance() {
		UUID queued = insertQueuedJob();
		UUID processing = insertQueuedJob();
		var lease = ((ExtractionJobWorkerStore.Execute) store.claim(processing)).lease();
		assertThat(store.markProviderDispatchStarted(lease)).isTrue();
		UUID ready = UUID.randomUUID();
		insertJob(ready, 1);
		var results = new JdbcExtractionJobResultService(
				jdbc, cipher, new ObjectMapper(), false);
		assertThat(results.load(OWNER, ready)).isEqualTo(new com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore.Rejected(
				com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore.Reason.FEATURE_UNAVAILABLE));
		var withdrawn = new JdbcExtractionJobWorkerStore(jdbc, new TransactionTemplate(new JdbcTransactionManager(source)),
				cipher, digestKeys, new ObjectMapper(), false);
		assertThat(withdrawn.reconcileRetentionWithdrawal()).isEqualTo(3);
		for (UUID id : List.of(queued, processing, ready)) {
			assertThat(results.load(OWNER, id)).isEqualTo(new com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore.Rejected(
					com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore.Reason.RESULT_FAILED));
		}
		assertThat(store.complete(lease, preparedReady(UUID.randomUUID()))).isFalse();
		assertThat(jdbc.sql("select notification_revision from pinpop.extraction_job_notifications where job_id = :id")
				.param("id", ready).query(Integer.class).single()).isEqualTo(3);
		assertThat(store.reconcileRetentionWithdrawal()).isZero();
	}

	@Test
	void authenticatedResultHttpReadsAndDecryptsTheCommittedDatabaseProjection() throws Exception {
		String caption = "😀 안내\nA카페";
		var mapped = new SourceContextMapperV2().validate(
				projectionProviderResponse(), caption,
				new SourceContextProfileV2().extraction());
		var write = new SourceContextCacheWrite(UUID.randomUUID(), caption,
				mapped.snapshot(), mapped.digests(), java.time.Instant.now());
		try (var cache = new JdbcSourceContextCacheAdapter(source)) {
			var cached = (SourceContextCacheResult.Found) cache.insertOrRead(write, 1_500);
			UUID snapshot = cached.record().snapshotId();
			UUID job = insertQueuedJob();
			var lease = ((ExtractionJobWorkerStore.Execute) store.claim(job)).lease();
			assertThat(store.markProviderDispatchStarted(lease)).isTrue();
			assertThat(store.complete(lease,
					preparedReady(snapshot, mapped.digests(), "A카페"))).isTrue();

			var proofCalls = new java.util.concurrent.atomic.AtomicInteger();
			java.time.Instant proofExpiry = java.time.Instant.parse("2026-09-18T10:15:00Z");
			IssueAsyncPlaceSaveProofUseCase proofs = command -> {
				proofCalls.incrementAndGet();
				assertThat(command.ownerId()).isEqualTo(OWNER);
				assertThat(command.jobId()).isEqualTo(job);
				return new IssueAsyncPlaceSaveProofUseCase.Issued("proof-v3-fixture", proofExpiry);
			};
			var resultStore = new JdbcExtractionJobResultService(
					jdbc, cipher, new ObjectMapper(), true);
			var resultService = new ExtractionJobResultService(resultStore,
					new AsyncPlaceResultProjectionService(cache), proofs);
			var authentication = UsernamePasswordAuthenticationToken.authenticated(
					RequestPrincipal.user(OWNER, UUID.randomUUID()), null, List.of());
			var response = resultMvc(resultService).perform(
					org.springframework.test.web.servlet.request.MockMvcRequestBuilders
							.get("/api/v1/extraction-jobs/{jobId}/result", job)
							.principal(authentication)).andReturn().getResponse();

			assertThat(response.getStatus()).isEqualTo(200);
			assertThat(response.getContentType()).isEqualTo("application/json");
			assertThat(response.getHeader("PinPop-Server-Time"))
					.isEqualTo("2026-09-18T10:00:00Z");
			assertThat(response.getContentAsString())
					.contains("\"schemaVersion\":\"extraction-job-selection.v1\"")
					.contains("\"jobId\":\"" + job + "\"")
					.contains("\"placeContextId\":\"pc-1\"")
					.contains("\"saveProof\":\"proof-v3-fixture\"")
					.contains("\"saveProofExpiresAt\":\"" + proofExpiry + "\"");
			assertThat(proofCalls).hasValue(1);

			UUID mismatchedSnapshot = insertSourceSnapshot();
			for (var fixture : List.of(
					new ProjectionFailureFixture(mismatchedSnapshot, mapped.digests(), "A카페"),
					new ProjectionFailureFixture(snapshot,
							corruptDigest(mapped.digests(), "source"), "A카페"),
					new ProjectionFailureFixture(snapshot,
							corruptDigest(mapped.digests(), "contract"), "A카페"),
					new ProjectionFailureFixture(snapshot,
							corruptDigest(mapped.digests(), "output"), "A카페"),
					new ProjectionFailureFixture(snapshot, mapped.digests(), "B카페"))) {
				UUID invalidJob = readyProjectionJob(
						fixture.snapshotId(), fixture.digests(), fixture.placeName());
				assertProjectionFailure(resultService, authentication, invalidJob, snapshot,
						409, "RESULT_PROJECTION_INVALID", false, proofCalls);
			}

			String identity = jdbc.sql("""
					select identity_context::text from pinpop.source_place_contexts
					where source_context_snapshot_id = :snapshot and place_context_id = 'pc-1'
					""").param("snapshot", snapshot).query(String.class).single();
			String place = jdbc.sql("""
					select place_context::text from pinpop.source_place_contexts
					where source_context_snapshot_id = :snapshot and place_context_id = 'pc-1'
					""").param("snapshot", snapshot).query(String.class).single();
			jdbc.sql("delete from pinpop.source_place_contexts where source_context_snapshot_id = :snapshot")
					.param("snapshot", snapshot).update();
			assertProjectionFailure(resultService, authentication, job, snapshot,
					409, "RESULT_PROJECTION_INVALID", false, proofCalls);
			jdbc.sql("""
					insert into pinpop.source_place_contexts (
					 source_context_snapshot_id, place_context_id, place_ordinal,
					 identity_context, place_context)
					values (:snapshot, 'pc-1', 1, cast(:identity as jsonb), cast(:place as jsonb))
					""").param("snapshot", snapshot).param("identity", identity)
					.param("place", place).update();

			String presentation = jdbc.sql("""
					select source_presentation::text from pinpop.source_context_snapshots
					where id = :snapshot
					""").param("snapshot", snapshot).query(String.class).single();
			jdbc.sql("""
					update pinpop.source_context_snapshots
					set source_presentation = jsonb_set(
					 source_presentation, '{title,value}', '"변조된 제목"'::jsonb)
					where id = :snapshot
					""").param("snapshot", snapshot).update();
			assertProjectionFailure(resultService, authentication, job, snapshot,
					409, "RESULT_PROJECTION_INVALID", false, proofCalls);
			jdbc.sql("""
					update pinpop.source_context_snapshots
					set source_presentation = cast(:presentation as jsonb) where id = :snapshot
					""").param("snapshot", snapshot).param("presentation", presentation).update();

			DataSource unavailable = new AbstractDataSource() {
				@Override public Connection getConnection() throws SQLException {
					throw new SQLException("synthetic unavailable", "08006");
				}
				@Override public Connection getConnection(String username, String password)
						throws SQLException { return getConnection(); }
			};
			try (var unavailableCache = new JdbcSourceContextCacheAdapter(unavailable)) {
				var retryableService = new ExtractionJobResultService(resultStore,
						new AsyncPlaceResultProjectionService(unavailableCache), proofs);
				assertProjectionFailure(retryableService, authentication, job, snapshot,
						503, "INTERNAL_RETRYABLE", true, proofCalls);
			}

			var releaseCheckout = new java.util.concurrent.CountDownLatch(1);
			DataSource blockedCheckout = new AbstractDataSource() {
				@Override public Connection getConnection() throws SQLException {
					while (true) {
						try {
							releaseCheckout.await();
							throw new SQLException("synthetic stopped", "08006");
						}
						catch (InterruptedException ignored) {
							// The adapter deadline must hold even if checkout ignores interrupt.
						}
					}
				}
				@Override public Connection getConnection(String username, String password)
						throws SQLException { return getConnection(); }
			};
			try (var blockedCache = new JdbcSourceContextCacheAdapter(blockedCheckout)) {
				var retryableService = new ExtractionJobResultService(resultStore,
						new AsyncPlaceResultProjectionService(blockedCache), proofs);
				assertProjectionFailure(retryableService, authentication, job, snapshot,
						503, "INTERNAL_RETRYABLE", true, proofCalls);
			}
			finally {
				releaseCheckout.countDown();
			}

			String stateBeforeTimeout = resultState(job);
			String cacheBeforeTimeout = cacheFingerprint(snapshot);
			int proofBeforeTimeout = proofCalls.get();
			try (Connection blocker = source.getConnection()) {
				blocker.setAutoCommit(false);
				try (var statement = blocker.createStatement()) {
					statement.execute("lock table pinpop.source_place_contexts in access exclusive mode");
				}
				var timedOut = resultResponse(resultService, authentication, job);
				assertThat(timedOut.getStatus()).isEqualTo(503);
				assertThat(timedOut.getContentAsString())
						.contains("INTERNAL_RETRYABLE").contains("\"retryable\":true");
				blocker.rollback();
			}
			assertThat(proofCalls).hasValue(proofBeforeTimeout);
			assertThat(resultState(job)).isEqualTo(stateBeforeTimeout);
			assertThat(cacheFingerprint(snapshot)).isEqualTo(cacheBeforeTimeout);
		}
	}

	@Test
	void allFivePurposeBoundEnvelopesRekeyAndSurviveOldKeyRetirement() {
		byte[] oldKey = new byte[32];
		byte[] newKey = new byte[32];
		java.util.Arrays.fill(oldKey, (byte) 3);
		java.util.Arrays.fill(newKey, (byte) 9);
		var oldCipher = new AesGcmExtractionDataCipher(
				Map.of("data-old", oldKey), "data-old", new SecureRandom());
		var rotating = new AesGcmExtractionDataCipher(
				Map.of("data-old", oldKey, "data-new", newKey),
				"data-new", new SecureRandom());
		var retired = new AesGcmExtractionDataCipher(
				Map.of("data-new", newKey), "data-new", new SecureRandom());

		UUID job = UUID.randomUUID();
		insertJob(job, 0);
		UUID request = jdbc.sql("select client_request_id from pinpop.extraction_jobs where id = :id")
				.param("id", job).query(UUID.class).single();
		byte[] urlPlaintext = "https://www.instagram.com/p/RekeyAllFive/"
				.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		byte[] urlAad = ExtractionEnvelopeAad.jobUrl(
				OWNER, job, ExtractionJobOperation.HOST_CREATE, request);
		var oldUrl = oldCipher.encrypt(urlPlaintext, urlAad);
		updateEnvelope("extraction_jobs", "url", "id", job, oldUrl);

		UUID snapshot = insertSourceSnapshot();
		byte[] resultDigest = new byte[32];
		byte[] sourceDigest = new byte[32];
		java.util.Arrays.fill(resultDigest, (byte) 4);
		java.util.Arrays.fill(sourceDigest, (byte) 5);
		byte[] resultPlaintext = "{\"places\":[{\"name\":\"fixture\"}]}"
				.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		byte[] resultAad = ExtractionEnvelopeAad.result(
				OWNER, job, 1, resultDigest, snapshot);
		var oldResult = oldCipher.encrypt(resultPlaintext, resultAad);
		jdbc.sql("""
				insert into pinpop.extraction_job_results (
				 job_id, owner_id, result_revision, result_digest,
				 source_context_snapshot_id, source_context_digest,
				 result_key_id, result_nonce, result_ciphertext,
				 original_observed_at, expires_at, created_at
				) values (
				 :job, :owner, 1, :result_digest, :snapshot, :source_digest,
				 :key, :nonce, :ciphertext,
				 transaction_timestamp() - interval '2 minutes',
				 transaction_timestamp() + interval '23 hours',
				 transaction_timestamp() - interval '1 minute'
				)
				""").param("job", job).param("owner", OWNER)
				.param("result_digest", resultDigest).param("snapshot", snapshot)
				.param("source_digest", sourceDigest).param("key", oldResult.keyId())
				.param("nonce", oldResult.nonce()).param("ciphertext", oldResult.ciphertext())
				.update();

		UUID session = insertActiveNativeSession();
		UUID installation = UUID.randomUUID();
		UUID epoch = UUID.randomUUID();
		String tokenValue = "a1b2c3d4";
		var device = (DeviceRegistered) access.putDevice(deviceCommand(
				OWNER, session, installation, epoch, tokenValue));
		byte[] tokenPlaintext = tokenValue.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
		byte[] tokenAad = ExtractionEnvelopeAad.deviceToken(
				OWNER, device.deviceRegistrationId(), installation, epoch, 1,
				"SANDBOX", "com.sm17.pinpop.example");
		var oldToken = oldCipher.encrypt(tokenPlaintext, tokenAad);
		updateEnvelope("native_notification_devices", "token", "id",
				device.deviceRegistrationId(), oldToken);

		UUID grantInstallation = UUID.randomUUID();
		UUID grantEpoch = UUID.randomUUID();
		UUID grantRequest = UUID.randomUUID();
		var issued = (GrantIssued) access.issueGrant(
				new NativeExtractionAccessUseCase.IssueGrantCommand(
						OWNER, session, grantInstallation, grantRequest,
						grantEpoch, 0, null));
		var authenticated = (NativeExtractionAccessUseCase.GrantAuthenticated)
				access.authenticateGrant(issued.grant());
		byte[] grantPlaintext = "{\"generation\":1}"
				.getBytes(java.nio.charset.StandardCharsets.UTF_8);
		byte[] grantAad = ExtractionEnvelopeAad.grantReplay(
				OWNER, authenticated.grantRowId(), grantInstallation, grantEpoch,
				authenticated.grantGeneration(), grantRequest);
		var oldGrant = oldCipher.encrypt(grantPlaintext, grantAad);
		updateEnvelope("native_share_ingestion_grants", "replay", "id",
				authenticated.grantRowId(), oldGrant);

		UUID push = insertPush(job, device.deviceRegistrationId(), 2);
		byte[] pushPlaintext = "A".repeat(43)
				.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
		byte[] pushAad = ExtractionEnvelopeAad.pushResume(
				OWNER, push, job, 2, device.deviceRegistrationId(), 1);
		var oldPush = oldCipher.encrypt(pushPlaintext, pushAad);
		updateEnvelope("extraction_job_push_deliveries", "resume", "id", push, oldPush);

		var rekey = new JdbcExtractionEnvelopeRekeyWorker(
				jdbc, new TransactionTemplate(new JdbcTransactionManager(source)),
				rotating, true);
		assertThat(rekey.rekeyOnce()).isEqualTo(5);
		assertThat(rekey.rekeyOnce()).isZero();
		assertThat(oldEnvelopeReferences()).isZero();

		assertThat(retired.decrypt(readEnvelope("extraction_jobs", "url", "id", job), urlAad))
				.isEqualTo(urlPlaintext);
		assertThat(retired.decrypt(readEnvelope("extraction_job_results", "result", "job_id", job), resultAad))
				.isEqualTo(resultPlaintext);
		assertThat(retired.decrypt(readEnvelope("native_share_ingestion_grants", "replay", "id", authenticated.grantRowId()), grantAad))
				.isEqualTo(grantPlaintext);
		assertThat(retired.decrypt(readEnvelope("native_notification_devices", "token", "id", device.deviceRegistrationId()), tokenAad))
				.isEqualTo(tokenPlaintext);
		assertThat(retired.decrypt(readEnvelope("extraction_job_push_deliveries", "resume", "id", push), pushAad))
				.isEqualTo(pushPlaintext);

		updateEnvelope("extraction_jobs", "url", "id", job, oldUrl);
		updateEnvelope("extraction_job_results", "result", "job_id", job, oldResult);
		updateEnvelope("native_share_ingestion_grants", "replay", "id",
				authenticated.grantRowId(), oldGrant);
		updateEnvelope("native_notification_devices", "token", "id",
				device.deviceRegistrationId(), oldToken);
		updateEnvelope("extraction_job_push_deliveries", "resume", "id", push, oldPush);
		assertThat(oldEnvelopeReferences()).isEqualTo(5);
		var competing = new CompetingWriteCipher(rotating, List.of(
				() -> updateEnvelope("extraction_jobs", "url", "id", job,
						rotating.encrypt(urlPlaintext, urlAad)),
				() -> updateEnvelope("extraction_job_results", "result", "job_id", job,
						rotating.encrypt(resultPlaintext, resultAad)),
				() -> updateEnvelope("native_share_ingestion_grants", "replay", "id",
						authenticated.grantRowId(), rotating.encrypt(grantPlaintext, grantAad)),
				() -> updateEnvelope("native_notification_devices", "token", "id",
						device.deviceRegistrationId(), rotating.encrypt(tokenPlaintext, tokenAad)),
				() -> updateEnvelope("extraction_job_push_deliveries", "resume", "id", push,
						rotating.encrypt(pushPlaintext, pushAad))));
		var losingRekey = new JdbcExtractionEnvelopeRekeyWorker(
				jdbc, new TransactionTemplate(new JdbcTransactionManager(source)),
				competing, true);
		assertThat(losingRekey.rekeyOnce()).isZero();
		assertThat(competing.remaining()).isZero();
		assertThat(oldEnvelopeReferences()).isZero();
		assertThat(jdbc.sql("select revision || ':' || notification_revision || ':' || candidate_count from pinpop.extraction_jobs where id = :id")
				.param("id", job).query(String.class).single()).isEqualTo("2:2:1");

		updateEnvelope("extraction_job_results", "result", "job_id", job, oldResult);
		var rightsRace = new CompetingWriteCipher(rotating, List.of(() -> jdbc.sql("""
				update pinpop.extraction_jobs
				set retention_revoked_at = completed_at, notification_revision = 3
				where id = :id
				""").param("id", job).update()));
		assertThat(new JdbcExtractionEnvelopeRekeyWorker(
				jdbc, new TransactionTemplate(new JdbcTransactionManager(source)),
				rightsRace, true).rekeyOnce()).isZero();
		assertThat(rightsRace.remaining()).isZero();
		assertThat(readEnvelope("extraction_job_results", "result", "job_id", job).keyId())
				.describedAs("rights withdrawal wins over a stale result rekey")
				.isEqualTo("data-old");
		jdbc.sql("""
				update pinpop.extraction_jobs
				set retention_revoked_at = null, notification_revision = 2
				where id = :id
				""")
				.param("id", job).update();
		updateEnvelope("extraction_job_results", "result", "job_id", job,
				rotating.encrypt(resultPlaintext, resultAad));

		updateEnvelope("native_share_ingestion_grants", "replay", "id",
				authenticated.grantRowId(), oldGrant);
		byte[] rotatedGrantAad = ExtractionEnvelopeAad.grantReplay(
				OWNER, authenticated.grantRowId(), grantInstallation, grantEpoch,
				authenticated.grantGeneration() + 1, grantRequest);
		var grantRace = new CompetingWriteCipher(rotating, List.of(() -> {
			var next = rotating.encrypt(grantPlaintext, rotatedGrantAad);
			jdbc.sql("""
					update pinpop.native_share_ingestion_grants
					set grant_generation = grant_generation + 1,
					    replay_key_id = :key, replay_nonce = :nonce,
					    replay_ciphertext = :ciphertext
					where id = :id
					""").param("key", next.keyId()).param("nonce", next.nonce())
					.param("ciphertext", next.ciphertext())
					.param("id", authenticated.grantRowId()).update();
		}));
		assertThat(new JdbcExtractionEnvelopeRekeyWorker(
				jdbc, new TransactionTemplate(new JdbcTransactionManager(source)),
				grantRace, true).rekeyOnce()).isZero();
		assertThat(grantRace.remaining()).isZero();
		assertThat(jdbc.sql("select grant_generation from pinpop.native_share_ingestion_grants where id = :id")
				.param("id", authenticated.grantRowId()).query(Long.class).single())
				.isEqualTo(authenticated.grantGeneration() + 1);

		updateEnvelope("native_notification_devices", "token", "id",
				device.deviceRegistrationId(), oldToken);
		byte[] rotatedTokenAad = ExtractionEnvelopeAad.deviceToken(
				OWNER, device.deviceRegistrationId(), installation, epoch, 2,
				"SANDBOX", "com.sm17.pinpop.example");
		var deviceRace = new CompetingWriteCipher(rotating, List.of(() -> {
			var next = rotating.encrypt(tokenPlaintext, rotatedTokenAad);
			jdbc.sql("""
					update pinpop.native_notification_devices
					set client_generation = client_generation + 1,
					    token_key_id = :key, token_nonce = :nonce,
					    token_ciphertext = :ciphertext
					where id = :id
					""").param("key", next.keyId()).param("nonce", next.nonce())
					.param("ciphertext", next.ciphertext())
					.param("id", device.deviceRegistrationId()).update();
		}));
		assertThat(new JdbcExtractionEnvelopeRekeyWorker(
				jdbc, new TransactionTemplate(new JdbcTransactionManager(source)),
				deviceRace, true).rekeyOnce()).isZero();
		assertThat(deviceRace.remaining()).isZero();
		assertThat(jdbc.sql("select client_generation from pinpop.native_notification_devices where id = :id")
				.param("id", device.deviceRegistrationId()).query(Long.class).single())
				.isEqualTo(2);

		updateEnvelope("extraction_jobs", "url", "id", job, oldUrl);
		var deletionRace = new CompetingWriteCipher(rotating, List.of(() -> jdbc.sql(
				"delete from pinpop.auth_users where id = :id")
				.param("id", OWNER).update()));
		assertThat(new JdbcExtractionEnvelopeRekeyWorker(
				jdbc, new TransactionTemplate(new JdbcTransactionManager(source)),
				deletionRace, true).rekeyOnce()).isZero();
		assertThat(deletionRace.remaining()).isZero();
		assertThat(count("extraction_jobs", "id", job))
				.describedAs("account deletion wins over a stale URL rekey")
				.isZero();
	}

	private static JdbcExtractionJobStore jobStore() {
		return new JdbcExtractionJobStore(jdbc, new TransactionTemplate(new JdbcTransactionManager(source)), cipher, digestKeys);
	}

	private static JdbcNativeExtractionAccessService accessWith(
			CheckNativeDeliverySessionUseCase sessions) {
		return new JdbcNativeExtractionAccessService(
				jdbc, new TransactionTemplate(new JdbcTransactionManager(source)),
				cipher, digestKeys, sessions, new SecureRandom(),
				"com.sm17.pinpop.example", "SANDBOX");
	}

	private static NativeExtractionAccessUseCase.PutDeviceCommand deviceCommand(
			UUID owner, UUID session, UUID installation, UUID epoch, String token) {
		return new NativeExtractionAccessUseCase.PutDeviceCommand(
				owner, session, installation, epoch, 1, "IOS", token,
				"SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED");
	}

	private static String deviceStatus(UUID id) {
		return jdbc.sql("select status from pinpop.native_notification_devices where id = :id")
				.param("id", id).query(String.class).single();
	}

	private static ExtractionJobStore.AdmissionCommand admission(UUID session, UUID request,
			ExtractionJobOperation operation, UUID parent, UUID device,
			NativeExtractionAccessUseCase.GrantAuthenticated grant) {
		String url = operation == ExtractionJobOperation.RETRY ? null : "https://www.instagram.com/p/AbCdEf12345/";
		UUID grantId = grant == null ? null : grant.grantRowId();
		Long grantGeneration = grant == null ? null : grant.grantGeneration();
		return new ExtractionJobStore.AdmissionCommand(OWNER, session, request, operation, parent, url, url,
				device, grantId, grantGeneration, grant == null ? null : grant.boundDeviceGeneration(),
				new ExtractionJobRequestDigests.CallerInput(OWNER, request, operation, parent, url, device, grantId, grantGeneration),
				null, java.time.Instant.now(), true);
	}

	@Test
	void sweepPreservesContentFreeReplayWindowThenPurgesAllBoundedHistories() {
		UUID replayOnlyGrant = UUID.randomUUID();
		UUID expiredGrant = UUID.randomUUID();
		UUID expiredDevice = UUID.randomUUID();
		UUID contentExpiredJob = UUID.randomUUID();
		UUID tombstoneExpiredJob = UUID.randomUUID();

		insertGrant(replayOnlyGrant, UUID.randomUUID(), "1 hour", "-1 day", false);
		insertGrant(expiredGrant, UUID.randomUUID(), "3 days", "2 days", false);
		insertExpiredDevice(expiredDevice);
		insertJob(contentExpiredJob, 25);
		insertJob(tombstoneExpiredJob, 49);

		assertThat(store.sweepExpired()).isGreaterThanOrEqualTo(4);

		assertThat(count("native_share_ingestion_grants", "id", replayOnlyGrant)).isOne();
		assertThat(jdbc.sql("""
				select num_nonnulls(replay_key_id, replay_nonce, replay_ciphertext,
				       replay_expires_at)
				from pinpop.native_share_ingestion_grants where id = :id
				""").param("id", replayOnlyGrant).query(Integer.class).single()).isZero();
		assertThat(count("native_share_ingestion_grants", "id", expiredGrant)).isOne();
		assertThat(count("native_notification_devices", "id", expiredDevice)).isOne();
		assertThat(jdbc.sql("select grant_verifier is null and revoked_at is not null from pinpop.native_share_ingestion_grants where id = :id")
				.param("id", expiredGrant).query(Boolean.class).single()).isTrue();
		jdbc.sql("""
				update pinpop.native_share_ingestion_grants set created_at = transaction_timestamp() - interval '40 days',
				expires_at = transaction_timestamp() - interval '35 days', revoked_at = transaction_timestamp() - interval '35 days'
				where id = :id
				""").param("id", expiredGrant).update();
		jdbc.sql("""
				update pinpop.native_notification_devices set created_at = transaction_timestamp() - interval '40 days',
				last_seen_at = transaction_timestamp() - interval '35 days' where id = :id
				""").param("id", expiredDevice).update();
		store.sweepExpired();
		assertThat(count("native_share_ingestion_grants", "id", expiredGrant)).isZero();
		assertThat(count("native_notification_devices", "id", expiredDevice)).isZero();

		assertThat(jdbc.sql("""
				select status is null and operation is null and url_key_id is null
				       and tombstoned_at is not null
				from pinpop.extraction_jobs where id = :id
				""").param("id", contentExpiredJob).query(Boolean.class).single()).isTrue();
		assertThat(count("extraction_job_notifications", "job_id", contentExpiredJob)).isOne();
		assertThat(count("extraction_jobs", "id", tombstoneExpiredJob)).isZero();
		assertThat(count("extraction_job_notifications", "job_id", tombstoneExpiredJob)).isZero();
	}

	@Test
	void nativeMutationJournalEnforcesExactReplayAndMonotonicHighWater() {
		UUID session = insertActiveNativeSession();
		UUID installation = UUID.randomUUID();
		UUID installationGeneration = UUID.randomUUID();
		String token = "aabbccdd";

		var put1 = new NativeExtractionAccessUseCase.PutDeviceCommand(
				OWNER, session, installation, installationGeneration, 1,
				"IOS", token, "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED");
		DeviceRegistered registered = (DeviceRegistered) access.putDevice(put1);
		assertThat(access.putDevice(put1)).isEqualTo(registered);
		assertRejected(access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(
				OWNER, session, installation, installationGeneration, 1,
				"IOS", "eeff", "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED")),
				Reason.DEVICE_GENERATION_CONFLICT);
		assertRejected(access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(
				OWNER, session, installation, installationGeneration, 3,
				"IOS", token, "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED")),
				Reason.DEVICE_GENERATION_CONFLICT);

		var delete2 = new NativeExtractionAccessUseCase.DeleteDeviceCommand(
				OWNER, session, installation, installationGeneration, 2);
		assertThat(access.deleteDevice(delete2)).isEqualTo(Reason.OK);
		assertThat(access.deleteDevice(delete2)).isEqualTo(Reason.OK);
		assertThat(access.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(
				OWNER, session, installation, installationGeneration, 4)))
				.isEqualTo(Reason.DEVICE_GENERATION_CONFLICT);

		UUID grantInstallation = UUID.randomUUID();
		UUID grantInstallationGeneration = UUID.randomUUID();
		UUID requestId = UUID.randomUUID();
		var issue = new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, grantInstallation, requestId,
				grantInstallationGeneration, 0, null);
		GrantIssued issued = (GrantIssued) access.issueGrant(issue);
		assertThat(access.issueGrant(issue)).isEqualTo(issued);
		assertRejected(access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, grantInstallation, requestId, UUID.randomUUID(), 0, null)),
				Reason.IDEMPOTENCY_CONFLICT);
		assertRejected(access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, grantInstallation, UUID.randomUUID(),
				grantInstallationGeneration, 0, null)), Reason.GRANT_GENERATION_CONFLICT);
		assertRejected(access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, grantInstallation, UUID.randomUUID(),
				grantInstallationGeneration, 2, null)), Reason.GRANT_GENERATION_CONFLICT);
		assertThat(access.authenticateGrant(issued.grant()))
				.isInstanceOf(NativeExtractionAccessUseCase.GrantAuthenticated.class);

		var revoke = new NativeExtractionAccessUseCase.RevokeGrantCommand(
				OWNER, session, grantInstallation, grantInstallationGeneration, 1);
		assertThat(access.revokeGrant(revoke)).isEqualTo(Reason.OK);
		assertThat(access.revokeGrant(revoke)).isEqualTo(Reason.OK);
		assertThat(access.authenticateGrant(issued.grant())).isEqualTo(
				new GrantDenied(Reason.INGESTION_GRANT_INVALID));
	}

	@Test
	void expiredGrantSecretNeverResetsTheInstallationHighWater() {
		UUID session = insertActiveNativeSession();
		UUID installation = UUID.randomUUID();
		UUID generation = UUID.randomUUID();
		var issue = new NativeExtractionAccessUseCase.IssueGrantCommand(OWNER, session, installation,
				UUID.randomUUID(), generation, 0, null);
		var issued = (GrantIssued) access.issueGrant(issue);
		jdbc.sql("""
				update pinpop.native_share_ingestion_grants
				set created_at = transaction_timestamp() - interval '8 days',
				 expires_at = transaction_timestamp() - interval '1 day',
				 replay_expires_at = transaction_timestamp() - interval '8 days' + interval '120 seconds'
				where installation_id = :id
				""").param("id", installation).update();
		store.sweepExpired();
		assertRejected(access.issueGrant(issue), Reason.GRANT_REISSUE_REQUIRED);
		// R15: a client that lost its grant restarts from 0 over the inactive tombstone only.
		assertThat(access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, installation, UUID.randomUUID(), generation, 0, null)))
				.isInstanceOfSatisfying(GrantIssued.class, grant -> assertThat(grant.generation()).isEqualTo(1));
		assertThat(access.authenticateGrant(issued.grant())).isEqualTo(new GrantDenied(Reason.INGESTION_GRANT_INVALID));
		assertThat(access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, installation, UUID.randomUUID(), generation, 1, null)))
				.isInstanceOfSatisfying(GrantIssued.class, grant -> assertThat(grant.generation()).isEqualTo(2));
		// The new live grant restores the ordinary fence for a stale expected 0.
		assertRejected(access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, installation, UUID.randomUUID(), generation, 0, null)), Reason.GRANT_GENERATION_CONFLICT);
	}

	@Test
	void supersededHistoryExpiresButLatestInstallationHighWaterSurvives() {
		UUID session = insertActiveNativeSession();
		UUID installation = UUID.randomUUID();
		UUID generation = UUID.randomUUID();
		for (int expected = 0; expected < 3; expected++) {
			assertThat(access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
					OWNER, session, installation, UUID.randomUUID(), generation, expected, null)))
					.isInstanceOf(GrantIssued.class);
		}
		jdbc.sql("""
				update pinpop.native_share_ingestion_grants set created_at = transaction_timestamp() - interval '8 days',
				expires_at = transaction_timestamp() - interval '1 day', revoked_at = transaction_timestamp() - interval '2 days',
				replay_expires_at = null, replay_key_id = null, replay_nonce = null, replay_ciphertext = null,
				grant_verifier_key_id = null, grant_verifier = null where installation_id = :id
				""").param("id", installation).update();
		store.sweepExpired();
		assertThat(jdbc.sql("select grant_generation from pinpop.native_share_ingestion_grants where installation_id = :id")
				.param("id", installation).query(Long.class).list()).containsExactly(3L);
		// A stale positive expectation never benefits from R15.
		assertRejected(access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, installation, UUID.randomUUID(), generation, 2, null)), Reason.GRANT_GENERATION_CONFLICT);
		assertThat(access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, installation, UUID.randomUUID(), generation, 3, null)))
				.isInstanceOfSatisfying(GrantIssued.class, value -> assertThat(value.generation()).isEqualTo(4));
		// Once the latest grant is live again, expected 0 keeps the generation fence.
		assertRejected(access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
				OWNER, session, installation, UUID.randomUUID(), generation, 0, null)), Reason.GRANT_GENERATION_CONFLICT);
	}

	@Test
	void completionWaitsForDeviceCoordinationBeforeTakingTheJobLock() throws Exception {
		UUID job = insertQueuedJob();
		var lease = ((ExtractionJobWorkerStore.Execute) store.claim(job)).lease();
		try (var held = source.getConnection(); var probe = source.getConnection()) {
			held.setAutoCommit(false);
			try (var statement = held.createStatement()) {
				statement.execute("select pg_advisory_xact_lock(1346981456, 1145394755)");
			}
			var pending = java.util.concurrent.CompletableFuture.supplyAsync(() -> store.complete(lease,
					new ExtractionJobWorkerStore.Completion(
							ExtractionJobWorkerStore.Outcome.NO_CANDIDATE, false, null, null)));
			try {
				long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
				while (jdbc.sql("select count(*) from pg_stat_activity where wait_event = 'advisory'").query(Long.class).single() == 0
						&& System.nanoTime() < deadline) Thread.sleep(10);
				assertThat(pending).isNotDone();
				probe.setAutoCommit(false);
				try (var statement = probe.prepareStatement("select id from pinpop.extraction_jobs where id = ? for update nowait")) {
					statement.setObject(1, job);
					assertThat(statement.executeQuery().next()).isTrue();
				}
				probe.rollback();
			} finally { held.rollback(); }
			assertThat(pending.get(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
		}
	}

	@Test
	void concurrentDeviceDeleteAndApns410KeepTheNewTombstone() throws Exception {
		UUID session = insertActiveNativeSession();
		UUID installation = UUID.randomUUID();
		UUID generation = UUID.randomUUID();
		var device = (DeviceRegistered) access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(
				OWNER, session, installation, generation, 1, "IOS", "abcd", "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"));
		insertPush(insertQueuedJob(), device.deviceRegistrationId(), 1);
		var lease = pushes.claim(1).getFirst();
		var start = new java.util.concurrent.CountDownLatch(1);
		var deletion = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
			try { start.await(); } catch (InterruptedException interrupted) { throw new RuntimeException(interrupted); }
			return access.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(OWNER, session, installation, generation, 2));
		});
		var invalidation = java.util.concurrent.CompletableFuture.runAsync(() -> {
			try { start.await(); } catch (InterruptedException interrupted) { throw new RuntimeException(interrupted); }
			pushes.invalidateDevice(lease);
		});
		start.countDown();
		assertThat(deletion.get(5, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(Reason.OK);
		invalidation.get(5, java.util.concurrent.TimeUnit.SECONDS);
		assertThat(jdbc.sql("select client_generation = 2 and status = 'REVOKED' from pinpop.native_notification_devices where id = :id")
				.param("id", device.deviceRegistrationId()).query(Boolean.class).single()).isTrue();
	}

	@Test
	void lateCompletionCannotPublishEvenBeforeTheWatchdogRuns() {
		UUID job = insertQueuedJob();
		var lease = ((ExtractionJobWorkerStore.Execute) store.claim(job)).lease();
		assertThat(store.markProviderDispatchStarted(lease)).isTrue();
		jdbc.sql("update pinpop.extraction_jobs set lease_until = clock_timestamp() - interval '1 second' where id = :id")
				.param("id", job).update();
		var prepared = new ExtractionJobWorkerStore.Completion(
				ExtractionJobWorkerStore.Outcome.NO_CANDIDATE,
				false, null, null);
		assertThat(store.complete(lease, prepared)).isFalse();
		assertThat(status(job)).isEqualTo("PROCESSING");
		assertThat(count("extraction_job_results", "job_id", job)).isZero();
		assertThat(count("extraction_job_push_deliveries", "job_id", job)).isZero();
		// Failure cleanup remains possible; the publication deadline must not
		// accidentally fence out failure terminalization as well.
		assertThat(store.failOverdue()).isOne();
		assertThat(status(job)).isEqualTo("FAILED");
	}

	@Test
	void readyCannotPublishPastProcessingDeadlineEvenWithAnUnexpiredLease() {
		UUID job = insertQueuedJob();
		var lease = ((ExtractionJobWorkerStore.Execute) store.claim(job)).lease();
		assertThat(store.markProviderDispatchStarted(lease)).isTrue();
		jdbc.sql("""
				update pinpop.extraction_jobs set accepted_at = accepted_at - interval '15 minutes',
				created_at = created_at - interval '15 minutes',
				processing_deadline_at = processing_deadline_at - interval '15 minutes',
				expires_at = expires_at - interval '15 minutes',
				tombstone_expires_at = tombstone_expires_at - interval '15 minutes' where id = :id
				""").param("id", job).update();
		var prepared = preparedReady(UUID.randomUUID());
		assertThat(store.complete(lease, prepared)).isFalse();
		assertThat(count("extraction_job_results", "job_id", job)).isZero();
		assertThat(count("extraction_job_push_deliveries", "job_id", job)).isZero();
		assertThat(status(job)).isEqualTo("PROCESSING");
	}

	private static ExtractionJobWorkerStore.Completion preparedReady(UUID snapshotId) {
		return preparedReady(snapshotId, new byte[32]);
	}

	private static ExtractionJobWorkerStore.Completion preparedReady(
			UUID snapshotId, byte[] snapshotDigest) {
		return new ExtractionJobWorkerStore.Completion(
				ExtractionJobWorkerStore.Outcome.READY, false,
				new ExtractionJobWorkerStore.Selection(
						new ExtractionJobWorkerStore.Source("INSTAGRAM", "https://www.instagram.com/p/FIXTURE/", "POST", null),
						List.of(new ExtractionJobWorkerStore.Place("pc-1", "테스트 장소", "CANDIDATES",
								List.of(new ExtractionJobWorkerStore.Candidate("pc-1:kakao:123", "KAKAO", "123", "테스트 장소",
										null, null, null, null, "서울", null, new java.math.BigDecimal("127.1"), new java.math.BigDecimal("37.5"),
										"https://place.map.kakao.com/123", 1, "VERIFIED"))))),
				new ExtractionJobWorkerStore.SnapshotIdentity(snapshotId, snapshotDigest,
						snapshotDigest, snapshotDigest,
						java.time.Instant.ofEpochSecond(1_758_187_599L, 123_456_789)));
	}

	private static ExtractionJobWorkerStore.Completion preparedReady(
			UUID snapshotId, SourceContextDigests digests, String placeName) {
		return new ExtractionJobWorkerStore.Completion(
				ExtractionJobWorkerStore.Outcome.READY, false,
				new ExtractionJobWorkerStore.Selection(
						new ExtractionJobWorkerStore.Source(
								"INSTAGRAM", "https://www.instagram.com/p/FIXTURE/",
								"POST", null),
						List.of(new ExtractionJobWorkerStore.Place(
								"pc-1", placeName, "CANDIDATES",
								List.of(new ExtractionJobWorkerStore.Candidate(
										"pc-1:kakao:123", "KAKAO", "123", placeName,
										null, null, null, null, "서울", null,
										new java.math.BigDecimal("127.1"),
										new java.math.BigDecimal("37.5"),
										"https://place.map.kakao.com/123", 1,
										"VERIFIED"))))),
				new ExtractionJobWorkerStore.SnapshotIdentity(
						snapshotId, digests.sourceContentSha256(),
						digests.extractionContractSha256(),
						digests.extractionOutputSha256(),
						java.time.Instant.ofEpochSecond(1_758_187_599L, 123_456_789)));
	}

	private static org.springframework.test.web.servlet.MockMvc resultMvc(
			ExtractionJobResultUseCase resultService) {
		@SuppressWarnings("unchecked")
		org.springframework.beans.factory.ObjectProvider<ExtractionJobUseCase> useCases =
				org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
		@SuppressWarnings("unchecked")
		org.springframework.beans.factory.ObjectProvider<ExtractionJobResultUseCase> resultUseCases =
				org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
		org.mockito.Mockito.when(resultUseCases.getIfAvailable()).thenReturn(resultService);
		return MockMvcBuilders.standaloneSetup(new ExtractionJobController(
				useCases, resultUseCases,
				java.time.Clock.fixed(java.time.Instant.parse("2026-09-18T10:00:00Z"),
						java.time.ZoneOffset.UTC))).build();
	}

	private static UUID readyProjectionJob(
			UUID snapshotId, SourceContextDigests digests, String placeName) {
		UUID job = insertQueuedJob();
		var lease = ((ExtractionJobWorkerStore.Execute) store.claim(job)).lease();
		assertThat(store.markProviderDispatchStarted(lease)).isTrue();
		assertThat(store.complete(lease, preparedReady(snapshotId, digests, placeName))).isTrue();
		return job;
	}

	private static SourceContextDigests corruptDigest(
			SourceContextDigests original, String field) {
		byte[] source = original.sourceContentSha256();
		byte[] contract = original.extractionContractSha256();
		byte[] output = original.extractionOutputSha256();
		switch (field) {
			case "source" -> source[0] ^= 1;
			case "contract" -> contract[0] ^= 1;
			case "output" -> output[0] ^= 1;
			default -> throw new IllegalArgumentException("unknown digest field");
		}
		return new SourceContextDigests(source, contract, output,
				original.canonicalOutputJson());
	}

	private static org.springframework.mock.web.MockHttpServletResponse resultResponse(
			ExtractionJobResultUseCase resultService,
			UsernamePasswordAuthenticationToken authentication, UUID job) throws Exception {
		return resultMvc(resultService).perform(
				org.springframework.test.web.servlet.request.MockMvcRequestBuilders
						.get("/api/v1/extraction-jobs/{jobId}/result", job)
						.principal(authentication)).andReturn().getResponse();
	}

	private static void assertProjectionFailure(
			ExtractionJobResultUseCase resultService,
			UsernamePasswordAuthenticationToken authentication,
			UUID job, UUID snapshot, int status, String code, boolean retryable,
			java.util.concurrent.atomic.AtomicInteger proofCalls) throws Exception {
		String stateBefore = resultState(job);
		String cacheBefore = cacheFingerprint(snapshot);
		int proofBefore = proofCalls.get();
		var response = resultResponse(resultService, authentication, job);
		assertThat(response.getStatus()).isEqualTo(status);
		assertThat(response.getContentAsString())
				.contains(code).contains("\"retryable\":" + retryable);
		assertThat(proofCalls).hasValue(proofBefore);
		assertThat(resultState(job)).isEqualTo(stateBefore);
		assertThat(cacheFingerprint(snapshot)).isEqualTo(cacheBefore);
	}

	private static String resultState(UUID job) {
		return jdbc.sql("""
				select jsonb_build_object(
				 'job', to_jsonb(j),
				 'result', coalesce((select to_jsonb(r) from pinpop.extraction_job_results r
				                    where r.job_id = j.id), 'null'::jsonb),
				 'notification', coalesce((select to_jsonb(n)
				                           from pinpop.extraction_job_notifications n
				                           where n.job_id = j.id), 'null'::jsonb)
				)::text
				from pinpop.extraction_jobs j where j.id = :id
				""").param("id", job).query(String.class).single();
	}

	private static String cacheFingerprint(UUID snapshot) {
		return jdbc.sql("""
				select jsonb_build_object(
				 'snapshot', to_jsonb(s),
				 'places', coalesce((select jsonb_agg(to_jsonb(p) order by p.place_ordinal)
				                     from pinpop.source_place_contexts p
				                     where p.source_context_snapshot_id = s.id), '[]'::jsonb)
				)::text
				from pinpop.source_context_snapshots s where s.id = :snapshot
				""").param("snapshot", snapshot).query(String.class).single();
	}

	private record ProjectionFailureFixture(
			UUID snapshotId, SourceContextDigests digests, String placeName) {}

	private static String projectionProviderResponse() {
		return """
				{"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},
				"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
				"sourcePresentation":{"status":"AVAILABLE","title":{"value":"주말 카페 안내",
				"evidenceQuotes":["안내"]},"tags":[]},"sharedPlaceClaims":[],"places":[{
				"placeName":{"value":"A카페","evidenceQuote":"A카페"},
				"branchHint":{"value":null,"evidenceQuote":null},
				"regionHint":{"value":null,"evidenceQuote":null},
				"addressHint":{"value":null,"evidenceQuote":null},
				"contextHint":{"value":null,"evidenceQuote":null},
				"attribution":{"status":"NOT_STATED_FOR_PLACE","ambiguousEvidenceQuotes":[]},
				"summary":{"value":null,"evidenceQuotes":[]},
				"keywords":[],"mentionedItems":[],"businessHours":[]}]}
				""";
	}

	@Test
	void notificationLockWaitPastLeaseRollsBackReadyResultAndDelivery() throws Exception {
		UUID snapshot = UUID.randomUUID();
		jdbc.sql("""
				insert into pinpop.source_context_snapshots (id, source_content_sha256, extraction_contract_sha256,
				extraction_output_sha256, schema_version, model_id, profile_version, policy_version,
				prompt_sha256, schema_sha256, mapper_contract_version, context_extraction,
				collection_context, source_presentation, shared_place_claims, recorded_at)
				values (:id, :digest, :digest, :digest, 'source-context-snapshot.v1', 'fixture', 'fixture', 'fixture',
				:digest, :digest, 'fixture',
				'{"status":"SUCCEEDED","reasonCode":null,"retryable":false,"warningCodes":[],"counts":{"rawPlaceItemCount":1,"namedPlaceCount":1,"duplicatePlaceCount":0,"evidenceMismatchFieldCount":0}}'::jsonb,
				'{"regionText":{"value":null,"evidenceRef":null,"warningCodes":[]},"declaredPlaceCount":{"value":null,"evidenceRef":null,"warningCodes":[]},"multiPlaceIntent":{"value":null,"evidenceRef":null,"warningCodes":[]}}'::jsonb,
				'{"status":"NOT_STATED","title":{"value":null,"evidenceRefs":[]},"tags":[]}'::jsonb,
				'[]'::jsonb, clock_timestamp())
				""").param("id", snapshot).param("digest", new byte[32]).update();
		UUID job = insertQueuedJob();
		var lease = ((ExtractionJobWorkerStore.Execute) store.claim(job)).lease();
		assertThat(store.markProviderDispatchStarted(lease)).isTrue();
		var prepared = preparedReady(snapshot);
		try (var held = source.getConnection()) {
			held.setAutoCommit(false);
			try (var statement = held.prepareStatement("select job_id from pinpop.extraction_job_notifications where job_id = ? for update")) {
				statement.setObject(1, job); statement.executeQuery().close();
			}
			jdbc.sql("update pinpop.extraction_jobs set lease_until = clock_timestamp() + interval '2 seconds' where id = :id")
					.param("id", job).update();
			var pending = java.util.concurrent.CompletableFuture.supplyAsync(() -> store.complete(lease, prepared));
			try {
				long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
				boolean blocked = false;
				while (System.nanoTime() < deadline && !blocked) {
					blocked = jdbc.sql("select count(*) from pg_stat_activity where wait_event_type = 'Lock' and query like 'update pinpop.extraction_job_notifications%'")
							.query(Long.class).single() > 0;
					if (!blocked) Thread.sleep(10);
				}
				assertThat(blocked).isTrue();
				Thread.sleep(2100);
			} finally { held.rollback(); }
			org.assertj.core.api.Assertions.assertThatThrownBy(() -> pending.get(5, java.util.concurrent.TimeUnit.SECONDS))
					.hasRootCauseMessage("result publication deadline elapsed");
		}
		assertThat(status(job)).isEqualTo("PROCESSING");
		assertThat(count("extraction_job_results", "job_id", job)).isZero();
		assertThat(count("extraction_job_push_deliveries", "job_id", job)).isZero();
		assertThat(store.failOverdue()).isOne();
		assertThat(status(job)).isEqualTo("FAILED");
	}

	@Test
	void redeliveryWaitsForLeaseAndOnlyPredispatchCrashCanBeReclaimed() {
		UUID job = insertQueuedJob();
		var first = ((ExtractionJobWorkerStore.Execute) store.claim(job)).lease();
		for (int attempt = 0; attempt < 8; attempt++) {
			assertThat(store.claim(job)).isInstanceOf(ExtractionJobWorkerStore.Defer.class);
		}
		jdbc.sql("update pinpop.extraction_jobs set lease_until = clock_timestamp() - interval '1 second' where id = :id")
				.param("id", job).update();
		var second = ((ExtractionJobWorkerStore.Execute) store.claim(job)).lease();
		assertThat(second.processingFence()).isEqualTo(first.processingFence() + 1);
		assertThat(store.markProviderDispatchStarted(first)).isFalse();
		assertThat(store.markProviderDispatchStarted(second)).isTrue();
		jdbc.sql("update pinpop.extraction_jobs set lease_until = clock_timestamp() - interval '1 second' where id = :id")
				.param("id", job).update();
		assertThat(store.claim(job)).isInstanceOf(ExtractionJobWorkerStore.Ignore.class);
		assertThat(status(job)).isEqualTo("FAILED");
		assertThat(jdbc.sql("select failure_code from pinpop.extraction_jobs where id = :id")
				.param("id", job).query(String.class).single()).isEqualTo("PROCESSING_OUTCOME_UNKNOWN");
	}

	@Test
	void pushDispatchRechecksTerminalStateAndOrdersReadyBehindAnInflightProgressLease() {
		UUID session = insertActiveNativeSession();
		var device = (DeviceRegistered) access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(
				OWNER, session, UUID.randomUUID(), UUID.randomUUID(), 1,
				"IOS", "aabbccdd", "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"));
		UUID job = insertQueuedJob();
		UUID progress = insertPush(job, device.deviceRegistrationId(), 1);
		var lease = pushes.claim(1).getFirst();
		assertThat(pushes.dispatchable(lease)).isTrue();
		assertThat(pushes.claim(1)).isEmpty();
		jdbc.sql("""
				update pinpop.extraction_jobs set status = 'READY', candidate_count = 1, revision = 2,
				notification_revision = 2, completed_at = clock_timestamp() where id = :id
				""").param("id", job).update();
		jdbc.sql("update pinpop.extraction_job_push_deliveries set status = 'SUPERSEDED_TERMINAL' where id = :id")
				.param("id", progress).update();
		insertPush(job, device.deviceRegistrationId(), 2);
		assertThat(pushes.dispatchable(lease)).isFalse();
		assertThat(pushes.claim(1)).isEmpty();
		pushes.accepted(lease);
		assertThat(jdbc.sql("select status from pinpop.extraction_job_push_deliveries where id = :id")
				.param("id", progress).query(String.class).single()).isEqualTo("SUPERSEDED_TERMINAL");
		var ready = pushes.claim(1).getFirst();
		assertThat(ready.notificationRevision()).isEqualTo(2);
		assertThat(pushes.dispatchable(ready)).isTrue();
		jdbc.sql("update pinpop.extraction_job_push_deliveries set lease_until = clock_timestamp() - interval '1 second' where id = :id")
				.param("id", ready.deliveryId()).update();
		assertThat(pushes.dispatchable(ready)).isFalse();
	}

	@Test
	void staleApnsInvalidationCannotRevokeANewerDeviceGeneration() {
		UUID session = insertActiveNativeSession();
		UUID installation = UUID.randomUUID();
		UUID generation = UUID.randomUUID();
		var device = (DeviceRegistered) access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(
				OWNER, session, installation, generation, 1,
				"IOS", "aabbccdd", "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"));
		UUID job = insertQueuedJob();
		insertPush(job, device.deviceRegistrationId(), 1);
		var lease = pushes.claim(1).getFirst();
		assertThat(access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(
				OWNER, session, installation, generation, 2,
				"IOS", "eeff", "SANDBOX", "com.sm17.pinpop.example", "AUTHORIZED"))).isInstanceOf(DeviceRegistered.class);
		assertThat(pushes.dispatchable(lease)).isFalse();
		pushes.invalidateDevice(lease);
		assertThat(jdbc.sql("select status = 'ACTIVE' and client_generation = 2 from pinpop.native_notification_devices where id = :id")
				.param("id", device.deviceRegistrationId()).query(Boolean.class).single()).isTrue();
	}

	private static UUID insertPush(UUID job, UUID device, long revision) {
		UUID id = UUID.randomUUID();
		byte[] resume = "A".repeat(43).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
		var envelope = cipher.encrypt(resume, ExtractionEnvelopeAad.pushResume(OWNER, id, job, revision, device, 1));
		jdbc.sql("""
				insert into pinpop.extraction_job_push_deliveries (
				id, job_id, owner_id, notification_revision, device_id, device_generation, event_type,
				resume_digest_key_id, resume_digest, resume_key_id, resume_nonce, resume_ciphertext,
				apns_id, collapse_id, status, due_at, expires_at, created_at, updated_at)
				values (:id, :job, :owner, :revision, :device, 1, :event,
				'digest-v1', decode(repeat('11',32),'hex'), :key, :nonce, :ciphertext,
				:apns, :collapse, 'PENDING', transaction_timestamp(), transaction_timestamp() + interval '1 hour',
				transaction_timestamp(), transaction_timestamp())
				""").param("id", id).param("job", job).param("owner", OWNER).param("revision", revision)
				.param("device", device).param("event", revision == 1 ? "EXTRACTION_PROCESSING" : "EXTRACTION_READY")
				.param("key", envelope.keyId()).param("nonce", envelope.nonce()).param("ciphertext", envelope.ciphertext())
				.param("apns", UUID.randomUUID()).param("collapse", job.toString()).update();
		return id;
	}

	@Test
	void jdbcOutboxAndWorkerLeasesFencePublishDispatchAndTerminalFailure() {
		UUID jobId = insertQueuedJob();

		var firstPublish = store.claim(10);
		assertThat(firstPublish).singleElement();
		var firstLease = firstPublish.getFirst();
		assertThat(firstLease.attemptCount()).isEqualTo(1);
		store.retry(firstLease, java.time.Instant.now().minusSeconds(1));
		var retriedLease = store.claim(10).getFirst();
		assertThat(retriedLease.eventId()).isEqualTo(firstLease.eventId());
		assertThat(retriedLease.attemptCount()).isEqualTo(2);
		store.published(retriedLease);
		assertThat(store.claim(10)).isEmpty();

		var claimed = store.claim(jobId);
		assertThat(claimed).isInstanceOf(ExtractionJobWorkerStore.Execute.class);
		var lease = ((ExtractionJobWorkerStore.Execute) claimed).lease();
		assertThat(lease.normalizedUrl())
				.isEqualTo("https://www.instagram.com/p/AbCdEf12345/");
		assertThat(store.markProviderDispatchStarted(lease)).isTrue();
		assertThat(store.markProviderDispatchStarted(lease)).isFalse();

		var stale = new ExtractionJobWorkerStore.Lease(
				lease.jobId(), lease.ownerId(), lease.normalizedUrl(),
				lease.processingFence() + 1, lease.leaseToken(),
				lease.processingDeadlineAt(), lease.expiresAt());
		store.failAfterDispatch(stale, ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, true);
		assertThat(status(jobId)).isEqualTo("PROCESSING");
		store.failAfterDispatch(lease, ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN, true);
		assertThat(status(jobId)).isEqualTo("FAILED");
		assertThat(jdbc.sql("""
				select failure_code = 'PROCESSING_OUTCOME_UNKNOWN' and retryable
				       and notification_revision = 2 and lease_token is null
				from pinpop.extraction_jobs where id = :id
				""").param("id", jobId).query(Boolean.class).single()).isTrue();
	}

	private static void insertGrant(UUID id, UUID installationId, String age,
			String lifetime, boolean revoked) {
		jdbc.sql("""
				insert into pinpop.native_share_ingestion_grants (
				 id, owner_id, issuing_session_id, installation_id, installation_generation,
				 grant_generation, client_request_id, last_operation,
				 request_digest_key_id, request_digest, grant_verifier_key_id, grant_verifier,
				 scope, replay_key_id, replay_nonce, replay_ciphertext, replay_expires_at,
				 expires_at, revoked_at, created_at, updated_at
				) values (
				 :id, :owner, :session, :installation, :installation_generation,
				 1, :request, 'PUT', 'digest-v1', decode(repeat('11', 32), 'hex'),
				 'digest-v1', decode(repeat('22', 32), 'hex'), 'CREATE_AND_RECEIPT',
				 'data-v1', decode(repeat('33', 12), 'hex'),
				 decode(repeat('44', 16), 'hex'),
				 transaction_timestamp() - cast(:age as interval) + interval '60 seconds',
				 transaction_timestamp() - cast(:lifetime as interval),
				 case when :revoked then transaction_timestamp() - interval '2 days' else null end,
				 transaction_timestamp() - cast(:age as interval),
				 transaction_timestamp() - interval '30 minutes'
				)
				""")
				.param("id", id).param("owner", OWNER).param("session", UUID.randomUUID())
				.param("installation", installationId)
				.param("installation_generation", UUID.randomUUID())
				.param("request", UUID.randomUUID()).param("lifetime", lifetime)
				.param("age", age).param("revoked", revoked).update();
	}

	private static void insertOwner(UUID owner) {
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', transaction_timestamp() - interval '60 days',
				        transaction_timestamp() - interval '60 days')
				""").param("id", owner).update();
	}

	private static void seedJobs(UUID owner, int count, String status) {
		seedJobs(owner, count, status, false);
	}

	private static void seedJobs(UUID owner, int count, String status, boolean currentUtcDay) {
		if (!List.of("QUEUED", "READY").contains(status)) {
			throw new IllegalArgumentException("unsupported fixture status");
		}
		jdbc.sql("""
				insert into pinpop.extraction_jobs (
				 id, owner_id, client_request_id, operation,
				 caller_hmac_key_id, caller_hmac, effective_hmac_key_id, effective_hmac,
				 status, retryable, candidate_count, revision, notification_revision,
				 url_key_id, url_nonce, url_ciphertext,
				 accepted_at, processing_deadline_at, expires_at, tombstone_expires_at,
				 completed_at, created_at, updated_at
				)
				select gen_random_uuid(), :owner, gen_random_uuid(), 'HOST_CREATE',
				 'digest-v1', decode(repeat('11', 32), 'hex'),
				 'digest-v1', decode(repeat('22', 32), 'hex'),
				 :status, false, case when :status = 'READY' then 1 else null end,
				 case when :status = 'READY' then 2 else 1 end,
				 case when :status = 'READY' then 2 else 1 end,
				 'data-v1', decode(repeat('33', 12), 'hex'), decode(repeat('44', 16), 'hex'),
				 fixture.accepted_at, fixture.accepted_at + interval '15 minutes',
				 fixture.accepted_at + interval '24 hours',
				 fixture.accepted_at + interval '48 hours',
				 case when :status = 'READY' then fixture.accepted_at + interval '1 minute' else null end,
				 fixture.accepted_at,
				 case when :status = 'READY' then fixture.accepted_at + interval '1 minute' else fixture.accepted_at end
				from (
				 select (case when :current_utc_day
				          then date_trunc('day', transaction_timestamp() at time zone 'UTC')
				               at time zone 'UTC'
				          else transaction_timestamp() - interval '1 hour' end)
				        + series.value * interval '1 microsecond' as accepted_at
				 from generate_series(1, :count) as series(value)
				) fixture
				""").param("owner", owner).param("status", status).param("count", count)
				.param("current_utc_day", currentUtcDay).update();
	}

	private static void moveOwnerJobsIntoCurrentHour(UUID owner) {
		jdbc.sql("""
				with ordered as (
				 select id, row_number() over (order by id) as sequence
				 from pinpop.extraction_jobs where owner_id = :owner
				), shifted as (
				 select id, date_trunc('hour', transaction_timestamp())
				        + sequence * interval '1 microsecond' as accepted_at
				 from ordered
				)
				update pinpop.extraction_jobs job
				set accepted_at = shifted.accepted_at,
				    processing_deadline_at = shifted.accepted_at + interval '15 minutes',
				    expires_at = shifted.accepted_at + interval '24 hours',
				    tombstone_expires_at = shifted.accepted_at + interval '48 hours',
				    completed_at = shifted.accepted_at + interval '1 minute',
				    created_at = shifted.accepted_at,
				    updated_at = shifted.accepted_at + interval '1 minute'
				from shifted where job.id = shifted.id
				""").param("owner", owner).update();
	}

	private static UUID insertSourceSnapshot() {
		UUID snapshot = UUID.randomUUID();
		byte[] digest = snapshotDigest(snapshot);
		jdbc.sql("""
				insert into pinpop.source_context_snapshots (
				 id, source_content_sha256, extraction_contract_sha256,
				 extraction_output_sha256, schema_version, model_id, profile_version,
				 policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
				 context_extraction, collection_context, source_presentation,
				 shared_place_claims, recorded_at
				) values (
				 :id, :digest, :digest, :digest, 'source-context-snapshot.v1',
				 'fixture', 'fixture', 'fixture', :digest, :digest, 'fixture',
				 '{"status":"SUCCEEDED","reasonCode":null,"retryable":false,"warningCodes":[],"counts":{"rawPlaceItemCount":1,"namedPlaceCount":1,"duplicatePlaceCount":0,"evidenceMismatchFieldCount":0}}'::jsonb,
				 '{"regionText":{"value":null,"evidenceRef":null,"warningCodes":[]},"declaredPlaceCount":{"value":null,"evidenceRef":null,"warningCodes":[]},"multiPlaceIntent":{"value":null,"evidenceRef":null,"warningCodes":[]}}'::jsonb,
				 '{"status":"NOT_STATED","title":{"value":null,"evidenceRefs":[]},"tags":[]}'::jsonb,
				 '[]'::jsonb, transaction_timestamp()
				)
				""").param("id", snapshot).param("digest", digest).update();
		return snapshot;
	}

	private static byte[] snapshotDigest(UUID snapshot) {
		return java.nio.ByteBuffer.allocate(32)
				.putLong(snapshot.getMostSignificantBits())
				.putLong(snapshot.getLeastSignificantBits())
				.putLong(~snapshot.getMostSignificantBits())
				.putLong(~snapshot.getLeastSignificantBits()).array();
	}

	private static void updateEnvelope(String table, String prefix, String idColumn,
			UUID id, ExtractionDataCipher.Envelope envelope) {
		assertEnvelopeLocation(table, prefix, idColumn);
		jdbc.sql("update pinpop." + table + " set " + prefix + "_key_id = :key, "
				+ prefix + "_nonce = :nonce, " + prefix + "_ciphertext = :ciphertext where "
				+ idColumn + " = :id")
				.param("key", envelope.keyId()).param("nonce", envelope.nonce())
				.param("ciphertext", envelope.ciphertext()).param("id", id).update();
	}

	private static ExtractionDataCipher.Envelope readEnvelope(String table, String prefix,
			String idColumn, UUID id) {
		assertEnvelopeLocation(table, prefix, idColumn);
		return jdbc.sql("select " + prefix + "_key_id, " + prefix + "_nonce, "
				+ prefix + "_ciphertext from pinpop." + table + " where " + idColumn + " = :id")
				.param("id", id).query((row, ignored) -> new ExtractionDataCipher.Envelope(
						row.getString(1), row.getBytes(2), row.getBytes(3))).single();
	}

	private static void assertEnvelopeLocation(String table, String prefix, String idColumn) {
		String location = table + ":" + prefix + ":" + idColumn;
		if (!List.of(
				"extraction_jobs:url:id",
				"extraction_job_results:result:job_id",
				"native_share_ingestion_grants:replay:id",
				"native_notification_devices:token:id",
				"extraction_job_push_deliveries:resume:id").contains(location)) {
			throw new IllegalArgumentException("unapproved envelope fixture location");
		}
	}

	private static long oldEnvelopeReferences() {
		return jdbc.sql("""
				select
				 (select count(*) from pinpop.extraction_jobs where url_key_id = 'data-old')
				 + (select count(*) from pinpop.extraction_job_results where result_key_id = 'data-old')
				 + (select count(*) from pinpop.native_share_ingestion_grants where replay_key_id = 'data-old')
				 + (select count(*) from pinpop.native_notification_devices where token_key_id = 'data-old')
				 + (select count(*) from pinpop.extraction_job_push_deliveries where resume_key_id = 'data-old')
				""").query(Long.class).single();
	}

	private static UUID insertActiveNativeSession() {
		return insertActiveNativeSession(OWNER);
	}

	private static UUID insertActiveNativeSession(UUID owner) {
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
				""").param("id", session).param("owner", owner)
				.param("family", UUID.randomUUID()).update();
		return session;
	}

	private static void assertRejected(Object result, Reason reason) {
		assertThat(result).isEqualTo(new AccessRejected(reason));
	}

	private static void insertExpiredDevice(UUID id) {
		jdbc.sql("""
				insert into pinpop.native_notification_devices (
				 id, owner_id, session_id, installation_id, installation_generation,
				 client_generation, last_operation, last_request_key_id,
				 last_request_verifier, platform, permission, status, last_seen_at,
				 expires_at, revoked_at, created_at, updated_at
				) values (
				 :id, :owner, :session, :installation, :installation_generation,
				 1, 'DELETE', 'digest-v1', decode(repeat('55', 32), 'hex'),
				 'IOS', 'DENIED', 'REVOKED', transaction_timestamp() - interval '1 day',
				 transaction_timestamp() - interval '1 day',
				 transaction_timestamp() - interval '1 day',
				 transaction_timestamp() - interval '2 days',
				 transaction_timestamp() - interval '1 day'
				)
				""").param("id", id).param("owner", OWNER)
				.param("session", UUID.randomUUID()).param("installation", UUID.randomUUID())
				.param("installation_generation", UUID.randomUUID()).update();
	}

	private static void insertJob(UUID id, int acceptedHoursAgo) {
		jdbc.sql("""
				insert into pinpop.extraction_jobs (
				 id, owner_id, client_request_id, operation,
				 caller_hmac_key_id, caller_hmac, effective_hmac_key_id, effective_hmac,
				 status, retryable, candidate_count, revision, notification_revision,
				 url_key_id, url_nonce, url_ciphertext,
				 accepted_at, processing_deadline_at, expires_at, tombstone_expires_at,
				 completed_at, created_at, updated_at
				) values (
				 :id, :owner, :request, 'HOST_CREATE',
				 'digest-v1', decode(repeat('66', 32), 'hex'),
				 'digest-v1', decode(repeat('77', 32), 'hex'),
				 'READY', false, 1, 2, 2,
				 'data-v1', decode(repeat('88', 12), 'hex'), decode(repeat('99', 16), 'hex'),
				 transaction_timestamp() - cast(:age as interval),
				 transaction_timestamp() - cast(:age as interval) + interval '15 minutes',
				 transaction_timestamp() - cast(:age as interval) + interval '24 hours',
				 transaction_timestamp() - cast(:age as interval) + interval '48 hours',
				 transaction_timestamp() - cast(:age as interval) + interval '1 hour',
				 transaction_timestamp() - cast(:age as interval),
				 transaction_timestamp() - cast(:age as interval) + interval '1 hour'
				)
				""").param("id", id).param("owner", OWNER).param("request", UUID.randomUUID())
				.param("age", acceptedHoursAgo + " hours").update();
		jdbc.sql("""
				insert into pinpop.extraction_job_notifications (
				 job_id, owner_id, notification_revision, kind, read_revision,
				 occurred_at, created_at, expires_at
				) select id, owner_id, 2, 'READY', 0, completed_at, accepted_at,
				         tombstone_expires_at
				  from pinpop.extraction_jobs where id = :id
				""").param("id", id).update();
	}

	private static UUID insertRetryableFailedJob() {
		UUID id = UUID.randomUUID();
		UUID request = UUID.randomUUID();
		String normalizedUrl = "https://www.instagram.com/p/RetryParent1/";
		ExtractionDataCipher.Envelope url = cipher.encrypt(
				normalizedUrl.getBytes(java.nio.charset.StandardCharsets.UTF_8),
				ExtractionEnvelopeAad.jobUrl(
						OWNER, id, ExtractionJobOperation.HOST_CREATE, request));
		jdbc.sql("""
				insert into pinpop.extraction_jobs (
				 id, owner_id, client_request_id, operation,
				 caller_hmac_key_id, caller_hmac, effective_hmac_key_id, effective_hmac,
				 status, failure_code, retryable, candidate_count, revision,
				 notification_revision, url_key_id, url_nonce, url_ciphertext,
				 accepted_at, processing_deadline_at, expires_at, tombstone_expires_at,
				 completed_at, created_at, updated_at
				) values (
				 :id, :owner, :request, 'HOST_CREATE',
				 'digest-v1', decode(repeat('55', 32), 'hex'),
				 'digest-v1', decode(repeat('66', 32), 'hex'),
				 'FAILED', 'INFRASTRUCTURE_UNAVAILABLE', true, null, 2, 2,
				 :key, :nonce, :ciphertext,
				 transaction_timestamp() - interval '2 minutes',
				 transaction_timestamp() + interval '13 minutes',
				 transaction_timestamp() + interval '23 hours 58 minutes',
				 transaction_timestamp() + interval '47 hours 58 minutes',
				 transaction_timestamp() - interval '1 minute',
				 transaction_timestamp() - interval '2 minutes',
				 transaction_timestamp() - interval '1 minute'
				)
				""").param("id", id).param("owner", OWNER).param("request", request)
				.param("key", url.keyId()).param("nonce", url.nonce())
				.param("ciphertext", url.ciphertext()).update();
		return id;
	}

	private static UUID insertQueuedJob() {
		UUID id = UUID.randomUUID();
		UUID request = UUID.randomUUID();
		String normalizedUrl = "https://www.instagram.com/p/AbCdEf12345/";
		ExtractionDataCipher.Envelope url = cipher.encrypt(
				normalizedUrl.getBytes(java.nio.charset.StandardCharsets.UTF_8),
				ExtractionEnvelopeAad.jobUrl(OWNER, id, ExtractionJobOperation.HOST_CREATE,
						request));
		byte[] effective = ExtractionJobRequestDigests.effective(
				digestKeys.key(digestKeys.activeKeyId()),
				new ExtractionJobRequestDigests.EffectiveInput(
						OWNER, request, ExtractionJobOperation.HOST_CREATE, null,
						normalizedUrl, null, null, null, null));
		jdbc.sql("""
				insert into pinpop.extraction_jobs (
				 id, owner_id, client_request_id, operation,
				 caller_hmac_key_id, caller_hmac, effective_hmac_key_id, effective_hmac,
				 status, retryable, candidate_count, revision, notification_revision,
				 url_key_id, url_nonce, url_ciphertext,
				 accepted_at, processing_deadline_at, expires_at, tombstone_expires_at,
				 created_at, updated_at
				) values (
				 :id, :owner, :request, 'HOST_CREATE',
				 :digest_key, decode(repeat('aa', 32), 'hex'), :digest_key, :effective,
				 'QUEUED', false, null, 1, 1, :url_key, :url_nonce, :url_ciphertext,
				 transaction_timestamp() - interval '1 minute',
				 transaction_timestamp() + interval '14 minutes',
				 transaction_timestamp() + interval '23 hours 59 minutes',
				 transaction_timestamp() + interval '47 hours 59 minutes',
				 transaction_timestamp() - interval '1 minute', transaction_timestamp()
				)
				""").param("id", id).param("owner", OWNER).param("request", request)
				.param("digest_key", digestKeys.activeKeyId()).param("effective", effective)
				.param("url_key", url.keyId()).param("url_nonce", url.nonce())
				.param("url_ciphertext", url.ciphertext()).update();
		jdbc.sql("""
				insert into pinpop.extraction_job_notifications (
				 job_id, owner_id, notification_revision, kind, read_revision,
				 occurred_at, created_at, expires_at
				) values (:id, :owner, 1, 'PROCESSING', 0,
				 transaction_timestamp() - interval '1 minute',
				 transaction_timestamp() - interval '1 minute',
				 transaction_timestamp() + interval '23 hours 59 minutes')
				""").param("id", id).param("owner", OWNER).update();
		jdbc.sql("""
				insert into pinpop.extraction_job_outbox (
				 id, job_id, event_type, due_at, attempt_count, created_at, updated_at
				) values (:event, :job, 'RUN', transaction_timestamp() - interval '1 minute',
				 0, transaction_timestamp() - interval '1 minute', transaction_timestamp())
				""").param("event", UUID.randomUUID()).param("job", id).update();
		return id;
	}

	private static String status(UUID jobId) {
		return jdbc.sql("select status from pinpop.extraction_jobs where id = :id")
				.param("id", jobId).query(String.class).single();
	}

	private static long count(String table, String column, UUID id) {
		if (!List.of("native_share_ingestion_grants", "native_notification_devices",
				"extraction_jobs", "extraction_job_notifications", "extraction_job_results",
				"extraction_job_push_deliveries").contains(table)) {
			throw new IllegalArgumentException("unapproved table");
		}
		if (!List.of("id", "job_id").contains(column)) {
			throw new IllegalArgumentException("unapproved column");
		}
		return jdbc.sql("select count(*) from pinpop." + table + " where " + column + " = :id")
				.param("id", id).query(Long.class).single();
	}

	private static final class CompetingWriteCipher implements ExtractionDataCipher {

		private final ExtractionDataCipher delegate;
		private final java.util.ArrayDeque<Runnable> writes;

		private CompetingWriteCipher(ExtractionDataCipher delegate, List<Runnable> writes) {
			this.delegate = delegate;
			this.writes = new java.util.ArrayDeque<>(writes);
		}

		@Override public String activeKeyId() { return this.delegate.activeKeyId(); }

		@Override public java.util.Set<String> keyIds() { return this.delegate.keyIds(); }

		@Override
		public Envelope encrypt(byte[] plaintext, byte[] aad) {
			return this.delegate.encrypt(plaintext, aad);
		}

		@Override
		public byte[] decrypt(Envelope envelope, byte[] aad) {
			byte[] plaintext = this.delegate.decrypt(envelope, aad);
			Runnable write = this.writes.pollFirst();
			if (write == null) throw new IllegalStateException("unexpected rekey candidate");
			write.run();
			return plaintext;
		}

		int remaining() { return this.writes.size(); }
	}
}
