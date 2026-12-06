package com.pinpop.savedplacecard.integration.visit;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import javax.sql.DataSource;

import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.CancelPlan;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.GetState;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.MarkVisited;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.PlanVersion;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.UpsertPlan;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitIdGenerator;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.ClaimResult;
import com.pinpop.savedplacecard.application.service.visit.SavedPlaceVisitMutationService;
import com.pinpop.savedplacecard.application.service.visit.SavedPlaceVisitStateService;
import com.pinpop.savedplacecard.bootstrap.visit.TransactionTemplateSavedPlaceVisitTransactions;
import com.pinpop.savedplacecard.infrastructure.visit.JdbcSavedPlaceVisitStore;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class JdbcSavedPlaceVisitStoreIntegrationTest {

	private static final UUID OWNER = uuid(19001);

	private static final UUID OTHER_OWNER = uuid(19002);

	private static final UUID CARD = uuid(19003);

	private static final UUID OTHER_CARD = uuid(19004);

	private static PostgreSQLContainer postgres;

	private static JdbcClient admin;

	private static TransactionTemplate adminTransactions;

	private CountingDataSource counting;

	private SavedPlaceVisitMutationService mutations;

	private SavedPlaceVisitStateService states;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		DataSource dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (Connection connection = dataSource.getConnection()) {

            try(var paths=java.nio.file.Files.list(Path.of("..","infra","postgresql","sql"))) {
                var migrations = paths
                        .filter(path -> path.getFileName().toString().matches("V[1-9][0-9]*__[A-Za-z0-9_]+\\.sql"))
                        .filter(path -> java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                        .filter(path -> Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1)) <= 22)
                        .sorted(java.util.Comparator.comparingInt(path -> Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1))))
                        .toList();
                var versions = migrations.stream()
                        .map(path -> Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1))).toList();
                if (!versions.equals(java.util.stream.IntStream.rangeClosed(1, 22).boxed().toList()))
                    throw new AssertionError("V1..V22 fixture requires the exact predecessor migration set");
                for (var path : migrations)
                    try(var statement=connection.createStatement()){statement.execute(java.nio.file.Files.readString(path));}
            }

		}
		admin = JdbcClient.create(dataSource);
		adminTransactions = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        admin.sql("create table public.flyway_schema_history(version text,success boolean)").update();
        admin.sql("insert into public.flyway_schema_history select n::text,true from generate_series(1,22)n").update();
        postgres.copyFileToContainer(org.testcontainers.utility.MountableFile.forHostPath(Path.of("../infra/postgresql/runtime/provision-auth-runtime.sql").toAbsolutePath()),"/tmp/provision.sql");
        var provision=postgres.execInContainer("env","PINPOP_AUTH_DB_PASSWORD=disposable-runtime-fixture","psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop","-f","/tmp/provision.sql");
        assertThat(provision.getExitCode()).withFailMessage(provision.getStderr()).isZero();
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@BeforeEach
	void reset() {
        fixes.clear();
		admin.sql("truncate table pinpop.auth_users, pinpop.provider_places cascade").update();
		insertOwner(OWNER);
		insertOwner(OTHER_OWNER);
		seedCard(OWNER, CARD, 19100);
		seedCard(OWNER, OTHER_CARD, 19200);

		DataSource raw = new DriverManagerDataSource(
				postgres.getJdbcUrl(), "pinpop_auth_runtime", "disposable-runtime-fixture");
		this.counting = new CountingDataSource(raw);
		JdbcSavedPlaceVisitStore store = new JdbcSavedPlaceVisitStore(
				JdbcClient.create(this.counting));
		this.mutations = mutationService(store, 20000);
		this.states = new SavedPlaceVisitStateService(store, transactions());
	}

	@Test
	void persistsCanonicalLifecycleAndReplaysCommittedResultWithoutReexecution() {
		UUID createKey = key("01900000-0000-4000-8000-000000000001");
		UpsertPlan create = new UpsertPlan(
				OWNER, CARD, createKey, LocalDate.parse("2099-01-02"), null);

		var created = (SavedPlaceVisitMutationResult.PlanSaved) this.mutations.upsert(create);
		long afterCreate = privateRows();
		assertThat(this.mutations.upsert(create)).isEqualTo(created);
		assertThat(privateRows()).isEqualTo(afterCreate);

		UUID updateKey = key("01900000-0000-4000-8000-000000000002");
		var updated = (SavedPlaceVisitMutationResult.PlanSaved) this.mutations.upsert(
				new UpsertPlan(OWNER, CARD, updateKey, LocalDate.parse("2099-01-03"),
						new PlanVersion(created.planId(), created.revision())));
		assertThat(updated.planId()).isEqualTo(created.planId());
		assertThat(updated.revision()).isEqualTo(2);

		UUID visitKey = key("01900000-0000-4000-8000-000000000003");
		var visited = (SavedPlaceVisitMutationResult.VisitRecorded) location(this.mutations,
				new MarkVisited(OWNER, CARD, visitKey));
		assertThat(visited.visitCount()).isEqualTo(1);
		assertThat(visited.completedPlanRevision()).isEqualTo(3);

		this.counting.reset();
		var found = (SavedPlaceVisitStateResult.Found) this.states.getState(
				new GetState(OWNER, CARD));
		assertThat(this.counting.statements()).isEqualTo(2);
		assertThat(found.state().visitCount()).isEqualTo(1);
		assertThat(found.state().lastVisitedAt()).isEqualTo(visited.lastVisitedAt());
		assertThat(found.state().activePlan()).isNull();
		assertThat(found.state().executionStatus())
				.isEqualTo(SavedPlaceVisitStateResult.ExecutionStatus.VISITED);
	}

	@Test
	void ownerAndIdempotencyBoundariesAreNonEnumeratingAndAtomic() {
		UUID invalidDateKey = key("01900000-0000-4000-8000-000000000011");
		var invalid = this.mutations.upsert(new UpsertPlan(
				OWNER, CARD, invalidDateKey, LocalDate.parse("1970-01-01"), null));
		assertThat(invalid).isEqualTo(new SavedPlaceVisitMutationResult.Failed(
				SavedPlaceVisitMutationResult.Reason.PLAN_DATE_INVALID));
		assertThat(admin.sql("select count(*) from pinpop.user_place_visit_mutation_requests")
				.query(Long.class).single()).isZero();

		UUID sharedKey = key("01900000-0000-4000-8000-000000000012");
		var first = this.mutations.upsert(new UpsertPlan(
				OWNER, CARD, sharedKey, LocalDate.parse("2099-02-01"), null));
		assertThat(first).isInstanceOf(SavedPlaceVisitMutationResult.PlanSaved.class);
		var conflict = this.mutations.upsert(new UpsertPlan(
				OWNER, OTHER_CARD, sharedKey, LocalDate.parse("2099-02-01"), null));
		assertThat(conflict).isEqualTo(new SavedPlaceVisitMutationResult.Failed(
				SavedPlaceVisitMutationResult.Reason.IDEMPOTENCY_CONFLICT));

		assertThat(this.states.getState(new GetState(OTHER_OWNER, CARD)))
				.isInstanceOf(SavedPlaceVisitStateResult.NotFound.class);
		assertThat(this.mutations.cancel(new CancelPlan(
				OTHER_OWNER, CARD, key("01900000-0000-4000-8000-000000000013"), null)))
				.isEqualTo(new SavedPlaceVisitMutationResult.Failed(
						SavedPlaceVisitMutationResult.Reason.NOT_FOUND));
	}

	@Test
	void sameCardConcurrentCreatesSerializeAndReplayWithoutReexecution() throws Exception {
		SavedPlaceVisitStore equalStore = coordinateInitialLookups(store(), 2);
		SavedPlaceVisitMutationService equalMutations = mutationService(equalStore, 21000);
		UpsertPlan equal = new UpsertPlan(
				OWNER, CARD, key("01900000-0000-4000-8000-000000000021"),
				LocalDate.parse("2099-03-01"), null);

		List<SavedPlaceVisitMutationResult> equalResults = concurrently(
				() -> equalMutations.upsert(equal), () -> equalMutations.upsert(equal));

		assertThat(equalResults).hasSize(2);
		assertThat(equalResults.get(0)).isInstanceOf(
				SavedPlaceVisitMutationResult.PlanSaved.class);
		assertThat(equalResults.get(1)).isEqualTo(equalResults.get(0));
		assertThat(count("user_place_visit_mutation_requests")).isEqualTo(1);
		assertThat(count("user_place_visit_mutation_results")).isEqualTo(1);
		assertThat(count("user_place_visit_plans")).isEqualTo(1);

		SavedPlaceVisitStore distinctStore = coordinateInitialLookups(store(), 2);
		SavedPlaceVisitMutationService distinctMutations =
				mutationService(distinctStore, 22000);
		List<SavedPlaceVisitMutationResult> distinctResults = concurrently(
				() -> distinctMutations.upsert(new UpsertPlan(
						OWNER, OTHER_CARD,
						key("01900000-0000-4000-8000-000000000022"),
						LocalDate.parse("2099-03-02"), null)),
				() -> distinctMutations.upsert(new UpsertPlan(
						OWNER, OTHER_CARD,
						key("01900000-0000-4000-8000-000000000023"),
						LocalDate.parse("2099-03-03"), null)));

		assertThat(distinctResults.stream()
				.filter(SavedPlaceVisitMutationResult.PlanSaved.class::isInstance))
				.hasSize(1);
		assertThat(distinctResults).contains(new SavedPlaceVisitMutationResult.Failed(
				SavedPlaceVisitMutationResult.Reason.PLAN_PRECONDITION_REQUIRED));
		assertThat(count("user_place_visit_mutation_requests")).isEqualTo(2);
		assertThat(count("user_place_visit_mutation_results")).isEqualTo(2);
		assertThat(count("user_place_visit_plans")).isEqualTo(2);
	}

	@Test
	void sameCardConcurrentUpdateCancelAndDuplicateVisitCannotReverseTerminalState()
			throws Exception {
		var created = (SavedPlaceVisitMutationResult.PlanSaved) this.mutations.upsert(
				new UpsertPlan(OWNER, CARD,
						key("01900000-0000-4000-8000-000000000031"),
						LocalDate.parse("2099-04-01"), null));
		PlanVersion expected = new PlanVersion(created.planId(), created.revision());
		UUID visitKey = key("01900000-0000-4000-8000-000000000034");
		SavedPlaceVisitMutationService raced = mutationService(
				coordinateInitialLookups(store(), 4), 23000);

		List<SavedPlaceVisitMutationResult> results = concurrently(List.of(
				() -> raced.upsert(new UpsertPlan(OWNER, CARD,
						key("01900000-0000-4000-8000-000000000032"),
						LocalDate.parse("2099-04-02"), expected)),
				() -> raced.cancel(new CancelPlan(OWNER, CARD,
						key("01900000-0000-4000-8000-000000000033"), expected)),
				() -> location(raced,new MarkVisited(OWNER, CARD, visitKey)),
				() -> location(raced,new MarkVisited(OWNER, CARD, visitKey))));

		List<SavedPlaceVisitMutationResult.VisitRecorded> visits = results.stream()
				.filter(SavedPlaceVisitMutationResult.VisitRecorded.class::isInstance)
				.map(SavedPlaceVisitMutationResult.VisitRecorded.class::cast)
				.toList();
		assertThat(visits).hasSize(2);
		assertThat(visits.get(1)).isEqualTo(visits.get(0));
		assertPermittedPlanRaceResult(
				results.get(0), SavedPlaceVisitMutationResult.PlanSaved.class);
		assertPermittedPlanRaceResult(
				results.get(1), SavedPlaceVisitMutationResult.PlanCancelled.class);
		long successfulTransitions = results.stream().filter(result ->
				result instanceof SavedPlaceVisitMutationResult.PlanSaved
						|| result instanceof SavedPlaceVisitMutationResult.PlanCancelled)
				.count();
		assertThat(successfulTransitions).isLessThanOrEqualTo(1);

		TerminalPlan terminal = admin.sql("""
				select status, revision
				from pinpop.user_place_visit_plans
				where user_id = :owner and card_id = :card
				""").param("owner", OWNER).param("card", CARD)
				.query((rows, rowNumber) -> new TerminalPlan(
						rows.getString("status"), rows.getLong("revision")))
				.single();
		assertThat(terminal.status()).isIn("COMPLETED", "CANCELLED");
		assertThat(terminal.revision()).isIn(2L, 3L);
		assertThat(count("user_place_visit_records")).isEqualTo(1);
		assertThat(count("user_place_visit_plans")).isEqualTo(1);
		assertThat(count("user_place_visit_mutation_requests"))
				.isEqualTo(2 + successfulTransitions);
		assertThat(count("user_place_visit_mutation_results"))
				.isEqualTo(2 + successfulTransitions);
	}

	@Test
	void differentCardsSameOwnerKeyCommittedWinnerIsVisibleToBlockedLoser()
			throws Exception {
		SavedPlaceVisitMutationService raced = mutationService(
				coordinateOwnerKeyClaims(store(), FirstClaim.COMMIT), 24000);
		UUID sharedKey = key("01900000-0000-4000-8000-000000000041");

		List<SavedPlaceVisitMutationResult> results = concurrently(
				() -> raced.upsert(new UpsertPlan(OWNER, CARD, sharedKey,
						LocalDate.parse("2099-05-01"), null)),
				() -> raced.upsert(new UpsertPlan(OWNER, OTHER_CARD, sharedKey,
						LocalDate.parse("2099-05-01"), null)));

		assertThat(results.stream()
				.filter(SavedPlaceVisitMutationResult.PlanSaved.class::isInstance))
				.hasSize(1);
		assertThat(results).contains(new SavedPlaceVisitMutationResult.Failed(
				SavedPlaceVisitMutationResult.Reason.IDEMPOTENCY_CONFLICT));
		assertThat(count("user_place_visit_mutation_requests")).isEqualTo(1);
		assertThat(count("user_place_visit_mutation_results")).isEqualTo(1);
		assertThat(count("user_place_visit_plans")).isEqualTo(1);
	}

	@Test
	void differentCardsSameOwnerKeyRolledBackWinnerLetsBlockedWaiterClaimOnce()
			throws Exception {
		SavedPlaceVisitMutationService raced = mutationService(
				coordinateOwnerKeyClaims(store(), FirstClaim.ROLLBACK), 25000);
		UUID sharedKey = key("01900000-0000-4000-8000-000000000051");

		List<SavedPlaceVisitMutationResult> results = concurrently(
				() -> raced.upsert(new UpsertPlan(OWNER, CARD, sharedKey,
						LocalDate.parse("2099-06-01"), null)),
				() -> raced.upsert(new UpsertPlan(OWNER, OTHER_CARD, sharedKey,
						LocalDate.parse("2099-06-01"), null)));

		assertThat(results.stream()
				.filter(SavedPlaceVisitMutationResult.PlanSaved.class::isInstance))
				.hasSize(1);
		assertThat(results).contains(new SavedPlaceVisitMutationResult.Failed(
				SavedPlaceVisitMutationResult.Reason.INTERNAL));
		assertThat(count("user_place_visit_mutation_requests")).isEqualTo(1);
		assertThat(count("user_place_visit_mutation_results")).isEqualTo(1);
		assertThat(count("user_place_visit_plans")).isEqualTo(1);
	}

	private SavedPlaceVisitStore store() {
		return new JdbcSavedPlaceVisitStore(JdbcClient.create(this.counting));
	}

    private final java.util.Map<MarkVisited,com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Fix> fixes=new ConcurrentHashMap<>();
    private SavedPlaceVisitMutationResult location(SavedPlaceVisitMutationService service,MarkVisited command) {
        var fix=fixes.computeIfAbsent(command,key->{
            var destination=store().destination(command.ownerId(),command.cardId()).orElseThrow();
            return new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Fix(
                java.math.BigDecimal.valueOf(destination.latitude()),java.math.BigDecimal.valueOf(destination.longitude()),java.math.BigDecimal.ONE,
                new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(Instant.now()));
        });
        var result=service.visit(new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Command(command.ownerId(),command.cardId(),command.idempotencyKey(),fix));
        return result instanceof com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Recorded done?done.visit():new SavedPlaceVisitMutationResult.Failed(((com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Failed)result).reason());
    }

	private SavedPlaceVisitMutationService mutationService(
			SavedPlaceVisitStore store, int firstId) {
		AtomicInteger sequence = new AtomicInteger(firstId);
		SavedPlaceVisitIdGenerator ids = kind -> uuid(sequence.incrementAndGet());
		return new SavedPlaceVisitMutationService(store, transactions(), ids).withLocationWrites(()->true);
	}

	private TransactionTemplateSavedPlaceVisitTransactions transactions() {
		JdbcTransactionManager manager = new JdbcTransactionManager(this.counting);
		TransactionTemplate mutationTemplate = new TransactionTemplate(manager);
		mutationTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
		mutationTemplate.setTimeout(3);
		TransactionTemplate readTemplate = new TransactionTemplate(manager);
		readTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
		readTemplate.setReadOnly(true);
		readTemplate.setTimeout(2);
		return new TransactionTemplateSavedPlaceVisitTransactions(
				mutationTemplate, readTemplate);
	}

	private static void assertPermittedPlanRaceResult(
			SavedPlaceVisitMutationResult result,
			Class<? extends SavedPlaceVisitMutationResult> successType) {
		if (successType.isInstance(result)) {
			return;
		}
		assertThat(result).isIn(
				new SavedPlaceVisitMutationResult.Failed(
						SavedPlaceVisitMutationResult.Reason.PLAN_NOT_SCHEDULED),
				new SavedPlaceVisitMutationResult.Failed(
						SavedPlaceVisitMutationResult.Reason.PLAN_REVISION_CONFLICT));
	}

	private SavedPlaceVisitStore coordinateInitialLookups(
			SavedPlaceVisitStore delegate, int participants) {
		return coordinated(delegate, participants, null);
	}

	private SavedPlaceVisitStore coordinateOwnerKeyClaims(
			SavedPlaceVisitStore delegate, FirstClaim firstClaim) {
		return coordinated(delegate, 2, firstClaim);
	}

	private SavedPlaceVisitStore coordinated(
			SavedPlaceVisitStore delegate, int participants, FirstClaim firstClaim) {
		CyclicBarrier initialLookups = new CyclicBarrier(participants);
		CyclicBarrier claimEntries = firstClaim == null ? null : new CyclicBarrier(2);
		AtomicInteger initialFinds = new AtomicInteger();
		AtomicBoolean firstClaimResolved = new AtomicBoolean();
		Set<Integer> claimPids = ConcurrentHashMap.newKeySet();
		JdbcClient transactionJdbc = JdbcClient.create(this.counting);
		return (SavedPlaceVisitStore) Proxy.newProxyInstance(
				SavedPlaceVisitStore.class.getClassLoader(),
				new Class<?>[] { SavedPlaceVisitStore.class },
				(proxy, method, arguments) -> {
					if (method.getName().equals("findMutation")) {
						Object found = invoke(delegate, method, arguments);
						if (initialFinds.incrementAndGet() <= participants) {
							assertThat((Optional<?>) found).isEmpty();
							initialLookups.await(2, TimeUnit.SECONDS);
						}
						return found;
					}
					if (method.getName().equals("claim") && firstClaim != null) {
						int backendPid = transactionJdbc.sql("select pg_backend_pid()")
								.query(Integer.class).single();
						claimPids.add(backendPid);
						claimEntries.await(2, TimeUnit.SECONDS);
						Object result = invoke(delegate, method, arguments);
						if (result == ClaimResult.CLAIMED
								&& firstClaimResolved.compareAndSet(false, true)) {
							int contenderPid = claimPids.stream()
									.filter(pid -> pid != backendPid)
									.findFirst().orElseThrow();
							awaitBlockedOwnerKeyClaim(contenderPid);
							if (firstClaim == FirstClaim.ROLLBACK) {
								throw new CoordinatedRollback();
							}
						}
						return result;
					}
					return invoke(delegate, method, arguments);
				});
	}

	private static Object invoke(
			SavedPlaceVisitStore delegate,
			java.lang.reflect.Method method,
			Object[] arguments) throws Throwable {
		try {
			return method.invoke(delegate, arguments);
		}
		catch (InvocationTargetException failure) {
			throw failure.getCause();
		}
	}

	private static void awaitBlockedOwnerKeyClaim(int contenderPid)
			throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
		do {
			long blocked = admin.sql("""
					select count(*)
					from pg_catalog.pg_stat_activity
					where pid = :pid
					  and wait_event_type = 'Lock'
					  and wait_event = 'transactionid'
					  and query like '%user_place_visit_mutation_requests%'
					""").param("pid", contenderPid).query(Long.class).single();
			if (blocked > 0) {
				return;
			}
			Thread.sleep(10);
		}
		while (System.nanoTime() < deadline);
		throw new AssertionError("owner-key loser did not block on the winner transaction");
	}

	private static List<SavedPlaceVisitMutationResult> concurrently(
			Supplier<SavedPlaceVisitMutationResult> first,
			Supplier<SavedPlaceVisitMutationResult> second) throws Exception {
		return concurrently(List.of(first, second));
	}

	private static List<SavedPlaceVisitMutationResult> concurrently(
			List<Supplier<SavedPlaceVisitMutationResult>> operations) throws Exception {
		CountDownLatch ready = new CountDownLatch(operations.size());
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(operations.size());
		List<Future<SavedPlaceVisitMutationResult>> futures = new ArrayList<>();
		try {
			for (Supplier<SavedPlaceVisitMutationResult> operation : operations) {
				futures.add(executor.submit(() -> {
					ready.countDown();
					if (!start.await(2, TimeUnit.SECONDS)) {
						throw new AssertionError("concurrent operation start timed out");
					}
					return operation.get();
				}));
			}
			assertThat(ready.await(2, TimeUnit.SECONDS)).isTrue();
			start.countDown();
			List<SavedPlaceVisitMutationResult> results = new ArrayList<>();
			for (Future<SavedPlaceVisitMutationResult> future : futures) {
				results.add(future.get(6, TimeUnit.SECONDS));
			}
			return List.copyOf(results);
		}
		finally {
			start.countDown();
			for (Future<SavedPlaceVisitMutationResult> future : futures) {
				if (!future.isDone()) {
					future.cancel(true);
				}
			}
			executor.shutdownNow();
			if (!executor.awaitTermination(4, TimeUnit.SECONDS)) {
				throw new AssertionError("concurrent visit operations did not terminate");
			}
		}
	}

	private static long count(String relation) {
		return admin.sql("select count(*) from pinpop." + relation)
				.query(Long.class).single();
	}

	private static void seedCard(UUID owner, UUID cardId, int seed) {
		UUID placeId = uuid(seed + 1L);
		UUID snapshotId = uuid(seed + 2L);
		UUID sourceId = uuid(seed + 3L);
		OffsetDateTime now = timestamp(Instant.parse("2026-09-01T00:00:00Z"));
		adminTransactions.executeWithoutResult(status -> {
			admin.sql("set constraints all deferred").update();
			admin.sql("""
					insert into pinpop.provider_places (
					  id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
					) values (:id, 'KAKAO', :provider_id, :snapshot_id, :now, :now)
					""")
					.param("id", placeId).param("provider_id", Integer.toString(seed))
					.param("snapshot_id", snapshotId).param("now", now).update();
			admin.sql("""
					insert into pinpop.provider_place_snapshots (
					  id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
					  observation_digest, recorded_at, place_name, longitude, latitude, place_url
					) values (
					  :id, :place_id, :now, 1, decode(repeat('01', 32), 'hex'), :now,
					  'Visit fixture', 127.0, 37.0, 'https://place.map.kakao.com/190'
					)
					""").param("id", snapshotId).param("place_id", placeId)
					.param("now", now).update();
			admin.sql("""
					insert into pinpop.user_sources (
					  id, user_id, platform, normalized_url, resolved_content_type
					) values (:id, :owner, 'INSTAGRAM', :url, 'POST')
					""").param("id", sourceId).param("owner", owner)
					.param("url", "https://www.instagram.com/p/" + seed + "/").update();
			admin.sql("""
					insert into pinpop.user_place_cards (
					  id, user_id, provider_place_fk, storage_state, representative_source_id,
					  saved_at, last_saved_at, updated_at, revision
					) values (:id, :owner, :place_id, 'ACTIVE', :source_id, :now, :now, :now, 1)
					""").param("id", cardId).param("owner", owner).param("place_id", placeId)
					.param("source_id", sourceId).param("now", now).update();
			admin.sql("""
					insert into pinpop.user_place_card_sources (
					  card_id, source_id, user_id, provider_place_fk, provider_snapshot_id,
					  linked_at, ai_annotation
					) values (
					  :card_id, :source_id, :owner, :place_id, :snapshot_id, :now,
					  cast(:annotation as jsonb)
					)
					""").param("card_id", cardId).param("source_id", sourceId)
					.param("owner", owner).param("place_id", placeId)
					.param("snapshot_id", snapshotId).param("now", now)
					.param("annotation", "{\"schemaVersion\":\"saved-place-card-source-annotation.v1\",\"captionPlaceName\":\"Visit fixture\"}")
					.update();
		});
	}

	private static void insertOwner(UUID owner) {
		admin.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', :now, :now)
				""").param("id", owner)
				.param("now", timestamp(Instant.parse("2026-09-01T00:00:00Z"))).update();
	}

	private static long privateRows() {
		return admin.sql("""
				select (select count(*) from pinpop.user_place_visit_mutation_requests)
				     + (select count(*) from pinpop.user_place_visit_mutation_results)
				     + (select count(*) from pinpop.user_place_visit_plans)
				     + (select count(*) from pinpop.user_place_visit_records)
				""").query(Long.class).single();
	}

	private static UUID uuid(long value) {
		return new UUID(0L, value);
	}

	private static UUID key(String value) {
		return UUID.fromString(value);
	}

	private static OffsetDateTime timestamp(Instant value) {
		return value.atOffset(ZoneOffset.UTC);
	}

	private enum FirstClaim {
		COMMIT,
		ROLLBACK
	}

	private record TerminalPlan(String status, long revision) {
	}

	private static final class CoordinatedRollback extends RuntimeException {

		private static final long serialVersionUID = 1L;

	}

	private static final class CountingDataSource extends DelegatingDataSource {

		private final AtomicInteger statements = new AtomicInteger();

		private CountingDataSource(DataSource targetDataSource) {
			super(targetDataSource);
		}

		@Override
		public Connection getConnection() throws java.sql.SQLException {
			return counted(super.getConnection());
		}

		@Override
		public Connection getConnection(String username, String password)
				throws java.sql.SQLException {
			return counted(super.getConnection(username, password));
		}

		int statements() {
			return this.statements.get();
		}

		void reset() {
			this.statements.set(0);
		}

		private Connection counted(Connection connection) {
			return (Connection) Proxy.newProxyInstance(
					Connection.class.getClassLoader(), new Class<?>[] { Connection.class },
					(proxy, method, arguments) -> {
						if (method.getName().equals("prepareStatement")
								|| method.getName().equals("createStatement")) {
							this.statements.incrementAndGet();
						}
						try {
							return method.invoke(connection, arguments);
						}
						catch (InvocationTargetException failure) {
							throw failure.getCause();
						}
					});
		}
	}
}
