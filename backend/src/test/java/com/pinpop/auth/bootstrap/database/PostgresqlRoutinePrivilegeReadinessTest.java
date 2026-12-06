package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.RoutinePrivilege;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;

class PostgresqlRoutinePrivilegeReadinessTest {

	private static final RoutinePrivilege NORMALIZER = new RoutinePrivilege(
			"pinpop", "saved_place_library_normalize_v1", "text", "EXECUTE", "8");

	@Test
	void routineTupleRejectsNonCanonicalOrUnsupportedValues() {
		assertThatThrownBy(() -> new RoutinePrivilege(
				"PinPop", "saved_place_library_normalize_v1", "text", "EXECUTE", "8"))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new RoutinePrivilege(
				"pinpop", "normalize-v1", "text", "EXECUTE", "8"))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new RoutinePrivilege(
				"pinpop", "normalize_v1", "TEXT", "EXECUTE", "8"))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new RoutinePrivilege(
				"pinpop", "normalize_v1", "text", "SELECT", "8"))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new RoutinePrivilege(
				"pinpop", "normalize_v1", "text", "EXECUTE", "08"))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void emptyAndIdenticalContributionsProduceTheExactDeduplicatedSet() {
		StubJdbc.Recorder emptyRecorder = new StubJdbc.Recorder();
		assertThat(checker(emptyRecorder, List.of()).isReady()).isTrue();
		assertThat(emptyRecorder.arrays()).containsExactly(List.of());

		StubJdbc.Recorder singletonRecorder = new StubJdbc.Recorder();
		AuthSchemaRequirement first = requirement(NORMALIZER);
		AuthSchemaRequirement duplicate = requirement(NORMALIZER);
		assertThat(checker(singletonRecorder, List.of(first, duplicate)).isReady()).isTrue();
		assertThat(singletonRecorder.arrays()).containsExactly(List.of(
				"pinpop|saved_place_library_normalize_v1|text|EXECUTE|8"));
	}

	@Test
	void conflictingContributionsFailClosedBeforeQueryingTheCatalog() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		var requirements = List.of(
				requirement(NORMALIZER),
				requirement(new RoutinePrivilege(
						"pinpop", "saved_place_library_normalize_v1", "text", "EXECUTE", "7")));
		var dataSource = StubJdbc.dataSource(StubJdbc.Script.healthy(), recorder);
		PostgresqlRoutinePrivilegeReadiness readiness =
				new PostgresqlRoutinePrivilegeReadiness(dataSource, requirements);

		assertThat(readiness.isReady()).isFalse();
		assertThat(recorder.statements()).isEmpty();

		var health = new PostgresqlAuthHealthIndicator(
				dataSource, requirements, readiness).health();
		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails()).containsEntry("reason", "routine-requirement-conflict");
	}

	@Test
	void catalogDifferenceFailsBothPortAndPostgresqlAuthHealth() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		var dataSource = StubJdbc.dataSource(
				StubJdbc.Script.healthy().withRoutinePrivilegeDifferences(1), recorder);
		AuthSchemaRequirement requirement = requirement(NORMALIZER);
		PostgresqlRoutinePrivilegeReadiness readiness =
				new PostgresqlRoutinePrivilegeReadiness(dataSource, List.of(requirement));

		assertThat(readiness.isReady()).isFalse();
		var health = new PostgresqlAuthHealthIndicator(
				dataSource, List.of(requirement), readiness).health();
		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails()).containsEntry("reason", "routine-grant-mismatch");
	}

	@Test
	void queryCoversImplicitPublicAclExactSignaturesAndEffectiveRuntimeExecute() {
		StubJdbc.Recorder recorder = new StubJdbc.Recorder();
		assertThat(checker(recorder, List.of(requirement(NORMALIZER))).isReady()).isTrue();

		assertThat(recorder.statements()).singleElement().asString()
			.contains("namespace_entry.nspname in ('public', 'pinpop')")
			.contains("oidvectortypes")
			.contains("acldefault('f', managed_routine.proowner)")
			.contains("has_function_privilege")
			.contains("history.success")
			.contains("not declared_routine.migration_active");
	}

	private static PostgresqlRoutinePrivilegeReadiness checker(
			StubJdbc.Recorder recorder,
			List<AuthSchemaRequirement> requirements
	) {
		return new PostgresqlRoutinePrivilegeReadiness(
				StubJdbc.dataSource(StubJdbc.Script.healthy(), recorder), requirements);
	}

	private static AuthSchemaRequirement requirement(RoutinePrivilege routine) {
		return new AuthSchemaRequirement() {
			@Override
			public List<String> requiredRelations() {
				return List.of();
			}

			@Override
			public List<RoutinePrivilege> requiredRoutinePrivileges() {
				return List.of(routine);
			}
		};
	}

}
