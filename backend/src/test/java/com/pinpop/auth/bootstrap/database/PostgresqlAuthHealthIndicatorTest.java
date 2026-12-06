package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.extractionjob.bootstrap.ExtractionJobSchemaRequirement;
import com.pinpop.paidadmission.bootstrap.PaidAdmissionSchemaRequirement;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

/**
 * Readiness has to distinguish "the database answered" from "the right database answered", so every
 * identity axis gets its own failing case. A single mismatch test would pass against an indicator
 * that only checks one of them.
 */
class PostgresqlAuthHealthIndicatorTest {

	private static final AuthSchemaRequirement SAVED_PLACE_REQUIREMENT =
			new AuthSchemaRequirement() {
				@Override
				public List<String> requiredRelations() {
					return List.of("pinpop.provider_places");
				}

				@Override
				public List<String> requiredMigrationVersions() {
					return List.of("3");
				}

				@Override
				public List<TablePrivilege> requiredTablePrivileges() {
					return List.of(
							new TablePrivilege("pinpop.provider_places", "SELECT"),
							new TablePrivilege("pinpop.provider_places", "INSERT"));
				}

				@Override
				public List<ColumnPrivilege> requiredColumnPrivileges() {
					return List.of(new ColumnPrivilege(
							"pinpop.provider_places", "current_snapshot_id", "UPDATE"));
				}
			};

	private static final AuthSchemaRequirement INDEX_REQUIREMENT =
			new AuthSchemaRequirement() {
				@Override
				public List<String> requiredRelations() {
					return List.of();
				}

				@Override
				public List<IndexRequirement> requiredIndexes() {
					return List.of(new IndexRequirement(
							"pinpop.user_place_cards_owner_active_cursor_idx",
							"pinpop.user_place_cards"));
				}
			};

	private static final AuthSchemaRequirement VERSIONED_COLUMN_REQUIREMENT =
			new AuthSchemaRequirement() {
				@Override
				public List<String> requiredRelations() {
					return List.of("pinpop.user_place_cards");
				}

				@Override
				public List<ColumnPrivilege> requiredColumnPrivileges() {
					return List.of(new ColumnPrivilege(
							"pinpop.user_place_cards", "revision", "UPDATE"));
				}

				@Override
				public List<MigrationVersionedColumnPrivilege>
						requiredMigrationVersionedColumnPrivileges() {
					return List.of(new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
							"pinpop.user_place_cards", "storage_state", "UPDATE"), "9"));
				}
			};

	private static final String CHECK_DEFINITION_SHA256 =
			"f29316d469b9556e25494da14e06fe121742ee6c92396d5f96c13d4c447e3500";

	private static final AuthSchemaRequirement CHECK_REQUIREMENT =
			new AuthSchemaRequirement() {
				@Override public List<String> requiredRelations() { return List.of(); }

				@Override
				public List<CheckConstraintRequirement> requiredCheckConstraints() {
					return List.of(new CheckConstraintRequirement(
							"extraction_jobs_hmac_check", "pinpop.extraction_jobs",
							CHECK_DEFINITION_SHA256));
				}
			};

	@Test
	void aMatchingDatabaseIsUp() {
		assertThat(health(StubJdbc.Script.healthy()).getStatus()).isEqualTo(Status.UP);
	}

	@Test
	void v11AndV12RuntimeRequirementsPassThroughTheProductionReadinessPath() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		StubJdbc.Script v12 = StubJdbc.Script.healthy()
				.withSuccessfulExpectedVersion(3)
				.withSuccessfulVersions("2", "11", "12");

		Health health = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(v12, recorder),
				List.of(new ExtractionJobSchemaRequirement(),
						new PaidAdmissionSchemaRequirement())).health();

		assertThat(health.getStatus()).isEqualTo(Status.UP);
		assertThat(flattenedArrays(recorder))
				.contains("2", "11", "12", "pinpop.extraction_jobs",
						"pinpop.paid_extraction_budget_windows")
				.anyMatch(value -> value.contains("extraction_jobs_hmac_check"))
				.anyMatch(value -> value.contains("paid_extraction_budget_windows_count_check"));
	}

	@Test
	void eachIdentityAxisFailsOnItsOwn() {
		assertThat(reason(StubJdbc.Script.healthy().withDatabase("other")))
			.describedAs("a different database answered and was accepted")
			.isEqualTo("database-mismatch");
		assertThat(reason(StubJdbc.Script.healthy().withUser("postgres")))
			.describedAs("a more privileged role was accepted")
			.isEqualTo("role-mismatch");
		assertThat(reason(StubJdbc.Script.healthy().withSchema("public")))
			.describedAs("unqualified names would resolve to the wrong schema")
			.isEqualTo("schema-mismatch");
		assertThat(reason(StubJdbc.Script.healthy().withSearchPath("public,pinpop")))
			.describedAs("search path order decides which schema wins and was not checked")
			.isEqualTo("search-path-mismatch");
	}

	@Test
	void theSuccessfulRowIsRequiredRatherThanTheAbsenceOfFailures() {
		// This script has no failures recorded either, which is what a rolled-back transactional
		// migration leaves behind. Requiring the successful row positively is the only thing that
		// separates that state from a healthy one.
		assertThat(reason(StubJdbc.Script.healthy().withSuccessfulExpectedVersion(0)))
			.describedAs("a clean history table was taken as proof the schema exists, but a"
					+ " transactional migration failure rolls back the row that recorded it")
			.isEqualTo("expected-migration-missing");
	}

	@Test
	void aRetainedFailedMigrationIsDown() {
		assertThat(reason(StubJdbc.Script.healthy().withRetainedFailures(1)))
			.describedAs("a recorded migration failure was ignored")
			.isEqualTo("retained-failed-migration");
	}

	@Test
	void activationOnlyColumnPrivilegeAppearsOnlyAfterItsSuccessfulHistoryRow() {
		StubJdbc.Recorder beforeRecorder = new StubJdbc.Recorder();
		Health before = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(StubJdbc.Script.healthy(), beforeRecorder),
				List.of(VERSIONED_COLUMN_REQUIREMENT)).health();
		assertThat(before.getStatus()).isEqualTo(Status.UP);
		assertThat(flattenedArrays(beforeRecorder)).contains(
				"pinpop.user_place_cards|revision|UPDATE")
				.doesNotContain("pinpop.user_place_cards|storage_state|UPDATE");

		StubJdbc.Recorder afterRecorder = new StubJdbc.Recorder();
		Health after = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(
						StubJdbc.Script.healthy().withSuccessfulVersions("2", "9"),
						afterRecorder),
				List.of(VERSIONED_COLUMN_REQUIREMENT)).health();
		assertThat(after.getStatus()).isEqualTo(Status.UP);
		assertThat(flattenedArrays(afterRecorder)).contains(
				"pinpop.user_place_cards|revision|UPDATE",
				"pinpop.user_place_cards|storage_state|UPDATE");
	}

	@Test
	void aContributedMigrationVersionIsRequiredOnlyWhenContributed() {
		Health missingV3 = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(StubJdbc.Script.healthy(), new StubJdbc.Recorder()),
				List.of(SAVED_PLACE_REQUIREMENT)).health();
		assertThat(missingV3.getStatus()).isEqualTo(Status.DOWN);
		assertThat(missingV3.getDetails()).containsEntry("reason", "expected-migration-missing");

		Health withV3 = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(
						StubJdbc.Script.healthy().withSuccessfulExpectedVersion(2),
						new StubJdbc.Recorder()),
				List.of(SAVED_PLACE_REQUIREMENT)).health();
		assertThat(withV3.getStatus()).isEqualTo(Status.UP);
	}

	@Test
	void contributedRelationPrivilegesAreExactAndFailClosed() {
		StubJdbc.Script mismatch = StubJdbc.Script.healthy()
			.withSuccessfulExpectedVersion(2)
			.withPrivilegeDifferences(1);
		Health health = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(mismatch, new StubJdbc.Recorder()),
				List.of(SAVED_PLACE_REQUIREMENT)).health();

		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails()).containsEntry("reason", "runtime-grant-mismatch");
	}

	@Test
	void aSlowDatabaseIsRefusedRatherThanRunPastTheTotalBudget() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		// Two seconds per statement against a five-second budget: the first two consume it and the
		// third is refused instead of starting.
		StubJdbc.Script slow = StubJdbc.Script.healthy().withStatementDelayMillis(2_000);
		long start = System.nanoTime();

		Health health = new PostgresqlAuthHealthIndicator(StubJdbc.dataSource(slow, recorder),
				List.of(() -> List.of("pinpop.auth_sessions"))).health();
		long elapsedMillis = (System.nanoTime() - start) / 1_000_000L;

		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails()).containsEntry("reason", "readiness-budget-exhausted");
		assertThat(elapsedMillis)
			.describedAs("readiness ran past its five-second bound, so a slow database blocks the"
					+ " probe for longer than the contract allows")
			.isLessThan(5_000L);
		// What this observes is the refusal, not the clamp. Seeing the clamp grant a shorter
		// timeout needs the remaining budget to land between one and two seconds at a prepare, and
		// with a sleeping stub that boundary is wall-clock luck rather than something to assert on.
		// The clamp arithmetic is therefore argued in the source comment and left uncovered here.
	}

	@Test
	void contributedRelationsAreCheckedAndCanFail() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		Health health = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(StubJdbc.Script.healthy().withMissingRelations(1), recorder),
				List.of(() -> List.of("pinpop.auth_sessions"))).health();

		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails()).containsEntry("reason", "required-relation-missing");
	}

	@Test
	void contributedIndexesMustBelongToTheExpectedRelationAndBeReadyAndValid() {
		Health healthy = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(StubJdbc.Script.healthy(), new StubJdbc.Recorder()),
				List.of(INDEX_REQUIREMENT)).health();
		assertThat(healthy.getStatus()).isEqualTo(Status.UP);

		Health unavailable = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(
						StubJdbc.Script.healthy().withMissingRelations(1),
						new StubJdbc.Recorder()),
				List.of(INDEX_REQUIREMENT)).health();
		assertThat(unavailable.getStatus()).isEqualTo(Status.DOWN);
		assertThat(unavailable.getDetails())
			.containsEntry("reason", "required-index-unavailable");
	}

	@Test
	void contributedChecksRequireTheExactCanonicalDefinitionFingerprint() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		Health health = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(StubJdbc.Script.healthy(), recorder),
				List.of(CHECK_REQUIREMENT)).health();

		assertThat(health.getStatus()).isEqualTo(Status.UP);
		assertThat(recorder.statements())
				.anyMatch(sql -> sql.contains("pg_get_constraintdef")
						&& sql.contains("sha256"));
		assertThat(flattenedArrays(recorder)).contains(
				"pinpop.extraction_jobs|extraction_jobs_hmac_check|"
						+ CHECK_DEFINITION_SHA256);
	}

	@Test
	void withoutContributedRelationsOnlyTheBaseCheckRuns() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		Health health = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(StubJdbc.Script.healthy(), recorder), List.of()).health();

		assertThat(health.getStatus()).isEqualTo(Status.UP);
		assertThat(recorder.statements())
			.describedAs("the schema inventory query ran with nothing to look for")
			.noneMatch(sql -> sql.contains("to_regclass"));
	}

	@Test
	void everyStatementCarriesTheApprovedTimeout() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(StubJdbc.Script.healthy(), recorder),
				List.of(() -> List.of("pinpop.auth_sessions"))).health();

		assertThat(recorder.queryTimeouts())
			.describedAs("a readiness statement could block past its bound")
			.isNotEmpty()
			.allMatch(timeout -> timeout == 2);
	}

	@Test
	void everyStatementBoundsTheSocketAndNotJustTheServer() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		new PostgresqlAuthHealthIndicator(StubJdbc.dataSource(StubJdbc.Script.healthy(), recorder),
				List.of(() -> List.of("pinpop.auth_sessions"))).health();

		assertThat(recorder.networkTimeouts())
			.describedAs("a statement ran without a socket deadline, so a blackholed connection"
					+ " leaves the probe inside the read with no cancellation ever arriving")
			.hasSameSizeAs(recorder.queryTimeouts());
		assertThat(recorder.networkTimeouts())
			.allSatisfy(bound -> assertThat(bound).isPositive().isLessThanOrEqualTo(5_000));
	}

	@Test
	void theSocketDeadlineTightensAsTheBudgetIsSpent() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		StubJdbc.Script slow = StubJdbc.Script.healthy().withStatementDelayMillis(1_200);
		new PostgresqlAuthHealthIndicator(StubJdbc.dataSource(slow, recorder),
				List.of(() -> List.of("pinpop.auth_sessions"))).health();

		List<Integer> bounds = recorder.networkTimeouts();
		assertThat(bounds).hasSizeGreaterThan(1);
		// Setting the deadline once at checkout would repeat the same value here, which is how a
		// probe that starts its last read just inside the budget can finish well outside it.
		assertThat(bounds.get(bounds.size() - 1))
			.describedAs("the last statement was handed the whole budget again instead of what was"
					+ " left of it")
			.isLessThan(bounds.get(0) - 1_000);
	}

	@Test
	void readinessUsesOneConnection() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(StubJdbc.Script.healthy(), recorder),
				List.of(() -> List.of("pinpop.auth_sessions"))).health();

		assertThat(recorder.connections())
			.describedAs("readiness took more than one connection from a five-connection pool")
			.isEqualTo(1);
	}

	@Test
	void anUnavailableDatabaseIsBoundedAndSanitized() {
		SQLException saturated =
				new SQLException("connection is not available from pool pinpop-auth", "08001");
		Health health = health(StubJdbc.Script.healthy().withFailure(saturated));

		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails()).containsEntry("reason", "unavailable")
			.containsEntry("sqlState", "08001");
		assertThat(health.getDetails().toString())
			.describedAs("the driver message reached the health payload and can name the endpoint")
			.doesNotContain("pinpop-auth");
	}

	@Test
	void theSameIndicatorRecoversWhenTheDatabaseDoes() {
		// The database has to change underneath one live indicator. Building a second indicator
		// would only show that a fresh object starts clean, which no contract is in doubt about.
		AtomicReference<StubJdbc.Script> script = new AtomicReference<>(
				StubJdbc.Script.healthy().withFailure(new SQLException("down", "08006")));
		PostgresqlAuthHealthIndicator indicator = new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(script::get, new StubJdbc.Recorder()), List.of());
		assertThat(indicator.health().getStatus()).isEqualTo(Status.DOWN);

		script.set(StubJdbc.Script.healthy());

		assertThat(indicator.health().getStatus())
			.describedAs("the indicator latched its failure instead of reporting the current state,"
					+ " so recovery would need the process restarted")
			.isEqualTo(Status.UP);
	}

	private static Health health(StubJdbc.Script script) {
		return new PostgresqlAuthHealthIndicator(
				StubJdbc.dataSource(script, new StubJdbc.Recorder()), List.of()).health();
	}

	private static Object reason(StubJdbc.Script script) {
		Health health = health(script);
		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		return health.getDetails().get("reason");
	}

	private static List<String> flattenedArrays(StubJdbc.Recorder recorder) {
		return recorder.arrays().stream().flatMap(List::stream)
				.map(Object::toString).toList();
	}

}
