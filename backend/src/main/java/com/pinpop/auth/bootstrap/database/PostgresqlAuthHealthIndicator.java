package com.pinpop.auth.bootstrap.database;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.sql.DataSource;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * Reports whether this process is talking to the database it was built for.
 *
 * <p>The check is deliberately about identity rather than reachability. A reachable PostgreSQL that
 * is the wrong database, reached as the wrong role, or resolving names through the wrong search
 * path will answer every query happily and corrupt the wrong schema, so a plain connectivity ping
 * would report UP for exactly the situation that matters most.
 *
 * <p>Migration state is asserted positively. A retained failed history row means DOWN, but its
 * absence is not treated as evidence that the migration succeeded: PostgreSQL runs DDL inside a
 * transaction, so a failed migration can roll back the history row that recorded it and leave a
 * table with no failures and no schema either. The successful row for the expected version is
 * therefore required, not merely the lack of a failed one.
 *
 * <p>Nothing configured is reported. The endpoint is private and sits beside the credential, so
 * mismatches surface as a reason and never as the observed or expected value.
 */
final class PostgresqlAuthHealthIndicator implements HealthIndicator {

	private static final String EXPECTED_DATABASE = "pinpop";

	private static final String EXPECTED_USER = "pinpop_auth_runtime";

	private static final String EXPECTED_SCHEMA = "pinpop";

	private static final String EXPECTED_SEARCH_PATH = "pinpop,public";

	private static final String EXPECTED_MIGRATION_VERSION = "2";

	private static final int STATEMENT_TIMEOUT_SECONDS = 2;

	private static final Duration TOTAL_BUDGET = Duration.ofSeconds(5);

	private static final String IDENTITY_SQL =
			"select current_database(), current_user, current_schema(), "
					+ "array_to_string(current_schemas(false), ',')";

	private static final String MIGRATION_SQL =
			"select count(distinct version) filter (where version = any (?::text[]) and success) "
					+ "as successful, count(*) filter (where not success) as retained_failures, "
					+ "coalesce(array_agg(distinct version) filter "
					+ "(where success and version is not null), "
					+ "array[]::varchar[]) as successful_versions "
					+ "from public.flyway_schema_history";

	private static final String RELATION_SQL =
			"select count(*) from unnest(?) as required(name) where to_regclass(required.name) is null";

    private static final String COLUMN_SQL = """
            select count(*) from unnest(?::text[]) as required(token) where not exists (
                select 1 from pg_catalog.pg_attribute a
                left join pg_catalog.pg_attrdef d on d.adrelid = a.attrelid and d.adnum = a.attnum
                where a.attrelid = to_regclass(split_part(required.token, '|', 1))
                    and a.attname = split_part(required.token, '|', 2) and a.attnum > 0 and not a.attisdropped
                    and format_type(a.atttypid, a.atttypmod) = split_part(required.token, '|', 3)
                    and a.attnotnull = split_part(required.token, '|', 4)::boolean
                    and pg_get_expr(d.adbin, d.adrelid) is not distinct from nullif(split_part(required.token, '|', 5), '')
            )
            """;
    private static final String RELATIONAL_CONSTRAINT_SQL = """
            with catalog_settings as materialized (
                select pg_catalog.set_config('TimeZone','UTC',true) as timezone
            )
            select count(*) from catalog_settings cross join unnest(?::text[]) as required(token) where not exists (
                select 1 from pg_catalog.pg_constraint c
                where c.conrelid = to_regclass(split_part(required.token, '|', 1))
                    and c.conname = split_part(required.token, '|', 2)
                    and c.contype::text = split_part(required.token, '|', 3)
                    and c.convalidated and c.conenforced
                    and encode(sha256(convert_to(case when catalog_settings.timezone = 'UTC' then pg_get_constraintdef(c.oid, true) end, 'UTF8')), 'hex') = any(string_to_array(split_part(required.token, '|', 4), ','))
            )
            """;

	private static final String INDEX_SQL = """
			select count(*)
			from unnest(?::text[]) as required(token)
			where not exists (
			  select 1
			  from pg_catalog.pg_index index_entry
			  where index_entry.indexrelid =
			      to_regclass(split_part(required.token, '|', 1))
			    and index_entry.indrelid =
			      to_regclass(split_part(required.token, '|', 2))
			    and index_entry.indisvalid
			    and index_entry.indisready
			)
			""";

	private static final String CHECK_CONSTRAINT_SQL = """
            with catalog_settings as materialized (
                select pg_catalog.set_config('TimeZone','UTC',true) as timezone
            )
			select count(*)
			from catalog_settings cross join unnest(?::text[]) as required(token)
			where not exists (
			  select 1
			  from pg_catalog.pg_constraint constraint_entry
			  where constraint_entry.conrelid =
			      to_regclass(split_part(required.token, '|', 1))
			    and constraint_entry.conname = split_part(required.token, '|', 2)
			    and constraint_entry.contype = 'c'
			    and constraint_entry.convalidated and constraint_entry.conenforced
			    and encode(sha256(convert_to(
			      case when catalog_settings.timezone = 'UTC' then pg_get_constraintdef(constraint_entry.oid, true) end, 'UTF8')), 'hex') = any(
			        string_to_array(split_part(required.token, '|', 3), ','))
			)
			""";

	private static final String PRIVILEGE_SQL = """
			with required_relation(name) as (
			  select unnest(?::text[])
			), expected_table(relation_name, privilege_type) as (
			  select split_part(token, '|', 1), split_part(token, '|', 2)
			  from unnest(?::text[]) as token
			), actual_table(relation_name, privilege_type) as (
			  select required_relation.name, privilege.privilege_type
			  from required_relation
			  cross join (values
			    ('SELECT'), ('INSERT'), ('UPDATE'), ('DELETE'), ('TRUNCATE'),
			    ('REFERENCES'), ('TRIGGER'), ('MAINTAIN')
			  ) as privilege(privilege_type)
			  where has_table_privilege(
			    current_user, to_regclass(required_relation.name), privilege.privilege_type)
			), expected_column(relation_name, column_name, privilege_type) as (
			  select split_part(token, '|', 1), split_part(token, '|', 2),
			    split_part(token, '|', 3)
			  from unnest(?::text[]) as token
			), actual_column(relation_name, column_name, privilege_type) as (
			  select required_relation.name, attribute_entry.attname,
			    exploded_acl.privilege_type
			  from required_relation
			  join pg_catalog.pg_class relation_entry
			    on relation_entry.oid = to_regclass(required_relation.name)
			  join pg_catalog.pg_attribute attribute_entry
			    on attribute_entry.attrelid = relation_entry.oid
			      and attribute_entry.attnum > 0
			      and not attribute_entry.attisdropped
			  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = current_user
			  cross join lateral pg_catalog.aclexplode(attribute_entry.attacl) exploded_acl
			  where exploded_acl.grantee in (0, runtime_role.oid)
			), unexpected_grant_option(relation_name, column_name, privilege_type) as (
			  select required_relation.name, '', exploded_acl.privilege_type
			  from required_relation
			  join pg_catalog.pg_class relation_entry
			    on relation_entry.oid = to_regclass(required_relation.name)
			  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = current_user
			  cross join lateral pg_catalog.aclexplode(relation_entry.relacl) exploded_acl
			  where exploded_acl.grantee in (0, runtime_role.oid)
			    and exploded_acl.is_grantable
			  union all
			  select required_relation.name, attribute_entry.attname,
			    exploded_acl.privilege_type
			  from required_relation
			  join pg_catalog.pg_class relation_entry
			    on relation_entry.oid = to_regclass(required_relation.name)
			  join pg_catalog.pg_attribute attribute_entry
			    on attribute_entry.attrelid = relation_entry.oid
			      and attribute_entry.attnum > 0
			      and not attribute_entry.attisdropped
			  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = current_user
			  cross join lateral pg_catalog.aclexplode(attribute_entry.attacl) exploded_acl
			  where exploded_acl.grantee in (0, runtime_role.oid)
			    and exploded_acl.is_grantable
			), unexpected_role_membership(relation_name, column_name, privilege_type) as (
			  select '', '', 'MEMBERSHIP'
			  from pg_catalog.pg_auth_members membership
			  join pg_catalog.pg_roles runtime_role
			    on runtime_role.rolname = current_user
			  where (membership.member = runtime_role.oid or membership.roleid = runtime_role.oid)
			    and not (runtime_role.rolname = 'pinpop_auth_runtime'
			      and membership.roleid = runtime_role.oid
			      and (select member_role.rolname from pg_catalog.pg_roles member_role
			        where member_role.oid = membership.member) = 'pinpop_migrator'
			      and membership.admin_option
			      and not membership.inherit_option and not membership.set_option)
			), difference(object_kind, relation_name, column_name, privilege_type) as (
			  (select 'table', relation_name, '', privilege_type from actual_table
			   except
			   select 'table', relation_name, '', privilege_type from expected_table)
			  union all
			  (select 'table', relation_name, '', privilege_type from expected_table
			   except
			   select 'table', relation_name, '', privilege_type from actual_table)
			  union all
			  (select 'column', relation_name, column_name, privilege_type from actual_column
			   except
			   select 'column', relation_name, column_name, privilege_type from expected_column)
			  union all
			  (select 'column', relation_name, column_name, privilege_type from expected_column
			   except
			   select 'column', relation_name, column_name, privilege_type from actual_column)
			  union all
			  select 'grant-option', relation_name, column_name, privilege_type
			  from unexpected_grant_option
			  union all
			  select 'role-membership', relation_name, column_name, privilege_type
			  from unexpected_role_membership
			)
			select count(*) from difference
			""";

    private static final String PROBE_COUNT_SQL = """
            select (select count(*) from unnest(?::text[]) as requested(name) where to_regclass(name) is not null)
                + (select count(*) from unnest(?::text[]) as requested(token)
                    join pg_catalog.pg_attribute a on a.attrelid=to_regclass(split_part(token,'|',1))
                    and a.attname=split_part(token,'|',2) and a.attnum>0 and not a.attisdropped)
                + (select count(*) from unnest(?::text[]) as requested(token)
                    join pg_catalog.pg_constraint c on c.conrelid=to_regclass(split_part(token,'|',1))
                    and c.conname=split_part(token,'|',2))
            """;
    private static final String PROBE_RELATIONS_SQL = """
            select name,c.relkind::text,pg_get_userbyid(c.relowner),c.relrowsecurity,c.relforcerowsecurity,
                (select count(*) from pg_attribute a where a.attrelid=c.oid and a.attnum>0 and not a.attisdropped),
                (select count(*) from pg_constraint k where k.conrelid=c.oid),
                (select count(*) from pg_index i where i.indrelid=c.oid),
                (select count(*) from pg_index i where i.indrelid=c.oid and (not i.indisvalid or not i.indisready)),
                (select count(*) from pg_trigger t where t.tgrelid=c.oid and not t.tgisinternal)
            from unnest(?::text[]) as requested(name) join pg_class c on c.oid=to_regclass(name) order by name
            """;
    private static final String PROBE_COLUMNS_SQL = """
            select split_part(token,'|',1), a.attname, format_type(a.atttypid,a.atttypmod),
                a.attnotnull, pg_get_expr(d.adbin,d.adrelid),
                has_column_privilege(a.attrelid,a.attnum,'UPDATE')
            from unnest(?::text[]) as requested(token)
            join pg_catalog.pg_attribute a on a.attrelid=to_regclass(split_part(token,'|',1))
                and a.attname=split_part(token,'|',2) and a.attnum>0 and not a.attisdropped
            left join pg_catalog.pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
            order by token
            """;
    private static final String PROBE_CHECKS_SQL = """
            with catalog_settings as materialized (
                select pg_catalog.set_config('TimeZone','UTC',true) as timezone
            )
            select split_part(token,'|',1), c.conname, c.contype::text, c.convalidated, c.conenforced,
                encode(sha256(convert_to(case when catalog_settings.timezone = 'UTC' then pg_get_constraintdef(c.oid,true) end,'UTF8')),'hex')
            from catalog_settings cross join unnest(?::text[]) as requested(token)
            join pg_catalog.pg_constraint c on c.conrelid=to_regclass(split_part(token,'|',1))
                and c.conname=split_part(token,'|',2)
            order by token
            """;

	private final DataSource dataSource;

	private final List<AuthSchemaRequirement> requirements;

	private final PostgresqlRoutinePrivilegeReadiness routinePrivileges;

	PostgresqlAuthHealthIndicator(DataSource dataSource, List<AuthSchemaRequirement> requirements) {
		this(dataSource, requirements,
				new PostgresqlRoutinePrivilegeReadiness(dataSource, requirements));
	}

	PostgresqlAuthHealthIndicator(
			DataSource dataSource,
			List<AuthSchemaRequirement> requirements,
			PostgresqlRoutinePrivilegeReadiness routinePrivileges
	) {
		this.dataSource = dataSource;
		this.requirements = List.copyOf(requirements);
		this.routinePrivileges = java.util.Objects.requireNonNull(
				routinePrivileges, "routinePrivileges");
	}

	@Override
	public Health health() {
		long deadline = System.nanoTime() + TOTAL_BUDGET.toNanos();
		try (Connection connection = this.dataSource.getConnection()) {
			String identityFailure = checkIdentity(connection, deadline);
			if (identityFailure != null) {
				return down(identityFailure);
			}
			MigrationHistory migration = checkMigrationHistory(connection, deadline);
			if (migration.failure() != null) {
				return down(migration.failure());
			}
            List<AuthSchemaRequirement> snapshots = new ArrayList<>();
            try (var context = new BoundedReadinessContext(connection, deadline, migration.successfulVersions())) {
                for (var requirement : this.requirements) {
                    var snapshot = requirement.snapshot(context);
                    if (!migration.successfulVersions().containsAll(snapshot.requiredMigrationVersions())) {
                        return down("expected-migration-missing");
                    }
                    snapshots.add(snapshot);
                }
            }
            String schemaFailure = checkRequiredRelations(connection, deadline, snapshots);
			if (schemaFailure != null) {
				return down(schemaFailure);
			}
            String columnFailure = checkCatalogTokens(connection, deadline, COLUMN_SQL,
                    snapshots.stream().flatMap(r -> r.requiredColumns().stream()).map(AuthSchemaRequirement.ColumnRequirement::token).toList(),
                    "required-column-unavailable");
            if (columnFailure != null) return down(columnFailure);
            String relationalFailure = checkCatalogTokens(connection, deadline, RELATIONAL_CONSTRAINT_SQL,
                    snapshots.stream().flatMap(r -> r.requiredRelationalConstraints().stream()).map(AuthSchemaRequirement.RelationalConstraintRequirement::token).toList(),
                    "required-relational-constraint-unavailable");
            if (relationalFailure != null) return down(relationalFailure);
			String indexFailure = checkRequiredIndexes(connection, deadline, snapshots);
			if (indexFailure != null) {
				return down(indexFailure);
			}
			String constraintFailure = checkRequiredCheckConstraints(connection, deadline, snapshots);
			if (constraintFailure != null) {
				return down(constraintFailure);
			}
			String privilegeFailure = checkRequiredPrivileges(
					connection, deadline, migration.successfulVersions(), snapshots);
			if (privilegeFailure != null) {
				return down(privilegeFailure);
			}
			String routineFailure = this.routinePrivileges.failure(connection, deadline);
			if (routineFailure != null) {
				return down(routineFailure);
			}
			return Health.up().build();
		}
        catch (AuthSchemaRequirement.SchemaProbeException unavailable) {
            return down("schema_requirement_unavailable");
        }
		catch (BudgetExhaustedException exhausted) {
			return down("readiness-budget-exhausted");
		}
		catch (SQLException failure) {
			// The pool's own checkout bound turns saturation into this path too, so an overloaded
			// process reports DOWN within the budget instead of blocking the probe.
			return Health.down().withDetail("reason", "unavailable")
				.withDetail("sqlState", String.valueOf(failure.getSQLState()))
				.build();
		}
	}

	private String checkIdentity(Connection connection, long deadline) throws SQLException {
		try (PreparedStatement statement = prepare(connection, IDENTITY_SQL, deadline);
				ResultSet rows = statement.executeQuery()) {
			if (!rows.next()) {
				return "identity-unreadable";
			}
			if (!EXPECTED_DATABASE.equals(rows.getString(1))) {
				return "database-mismatch";
			}
			if (!EXPECTED_USER.equals(rows.getString(2))) {
				return "role-mismatch";
			}
			if (!EXPECTED_SCHEMA.equals(rows.getString(3))) {
				return "schema-mismatch";
			}
			if (!EXPECTED_SEARCH_PATH.equals(rows.getString(4))) {
				return "search-path-mismatch";
			}
			return null;
		}
	}

	private MigrationHistory checkMigrationHistory(Connection connection, long deadline)
			throws SQLException {
		List<String> versions = requiredMigrationVersions();
		Array required = connection.createArrayOf("text", versions.toArray(String[]::new));
		try (PreparedStatement statement = prepare(connection, MIGRATION_SQL, deadline)) {
			statement.setArray(1, required);
			try (ResultSet rows = statement.executeQuery()) {
				if (!rows.next()) {
					return new MigrationHistory("migration-history-unreadable", Set.of());
				}
				if (rows.getLong("retained_failures") > 0) {
					return new MigrationHistory("retained-failed-migration", Set.of());
				}
				if (rows.getLong("successful") < versions.size()) {
					return new MigrationHistory("expected-migration-missing", Set.of());
				}
				Set<String> successfulVersions = new LinkedHashSet<>();
				Array successful = rows.getArray("successful_versions");
				if (successful == null || !(successful.getArray() instanceof Object[] values)) {
					return new MigrationHistory("migration-history-unreadable", Set.of());
				}
				try {
					for (Object value : values) {
						if (!(value instanceof String version)
								|| !version.matches("[1-9][0-9]*")) {
							return new MigrationHistory(
									"migration-history-unreadable", Set.of());
						}
						successfulVersions.add(version);
					}
				}
				finally {
					successful.free();
				}
				return new MigrationHistory(null, Set.copyOf(successfulVersions));
			}
		}
		finally {
			required.free();
		}
	}

	private String checkRequiredRelations(Connection connection, long deadline, List<AuthSchemaRequirement> snapshots) throws SQLException {
		List<String> relations = requiredRelations(snapshots);
		if (relations.isEmpty()) {
			return null;
		}
		Array names = connection.createArrayOf("text", relations.toArray(String[]::new));
		try (PreparedStatement statement = prepare(connection, RELATION_SQL, deadline)) {
			statement.setArray(1, names);
			try (ResultSet rows = statement.executeQuery()) {
				if (!rows.next()) {
					return "schema-inventory-unreadable";
				}
				return rows.getLong(1) > 0 ? "required-relation-missing" : null;
			}
		}
		finally {
			names.free();
		}
	}

	private List<String> requiredRelations(List<AuthSchemaRequirement> snapshots) {
		Set<String> relations = new LinkedHashSet<>();
		for (AuthSchemaRequirement requirement : snapshots) {
			relations.addAll(requirement.requiredRelations());
            requirement.requiredColumns().forEach(column -> relations.add(column.relation()));
            requirement.requiredRelationalConstraints().forEach(constraint -> relations.add(constraint.relation()));
			for (AuthSchemaRequirement.TablePrivilege privilege
					: requirement.requiredTablePrivileges()) {
				relations.add(privilege.relation());
			}
			for (AuthSchemaRequirement.ColumnPrivilege privilege
					: requirement.requiredColumnPrivileges()) {
				relations.add(privilege.relation());
			}
			for (AuthSchemaRequirement.CheckConstraintRequirement constraint
					: requirement.requiredCheckConstraints()) {
				relations.add(constraint.relation());
			}
		}
		return List.copyOf(relations);
	}

	private List<String> requiredMigrationVersions() {
		Set<String> versions = new LinkedHashSet<>();
		versions.add(EXPECTED_MIGRATION_VERSION);
		for (AuthSchemaRequirement requirement : this.requirements) {
			for (String version : requirement.requiredMigrationVersions()) {
				if (version == null || !version.matches("[1-9][0-9]*")) {
					throw new IllegalArgumentException("migration version must be a positive integer");
				}
				versions.add(version);
			}
		}
		return List.copyOf(versions);
	}

	private String checkRequiredIndexes(Connection connection, long deadline, List<AuthSchemaRequirement> snapshots)
			throws SQLException {
		Set<String> indexes = new LinkedHashSet<>();
		for (AuthSchemaRequirement requirement : snapshots) {
			for (AuthSchemaRequirement.IndexRequirement index : requirement.requiredIndexes()) {
				indexes.add(index.index() + "|" + index.relation());
			}
		}
		if (indexes.isEmpty()) {
			return null;
		}

		Array required = connection.createArrayOf("text", indexes.toArray(String[]::new));
		try (PreparedStatement statement = prepare(connection, INDEX_SQL, deadline)) {
			statement.setArray(1, required);
			try (ResultSet rows = statement.executeQuery()) {
				if (!rows.next()) {
					return "index-inventory-unreadable";
				}
				return rows.getLong(1) > 0 ? "required-index-unavailable" : null;
			}
		}
		finally {
			required.free();
		}
	}

    private String checkCatalogTokens(Connection connection, long deadline, String sql, List<String> tokens, String reason) throws SQLException {
        if (tokens.isEmpty()) return null;
        Array required = connection.createArrayOf("text", tokens.toArray(String[]::new));
        try (PreparedStatement statement = prepare(connection, sql, deadline)) {
            statement.setArray(1, required);
            try (ResultSet rows = statement.executeQuery()) {
                return !rows.next() || rows.getLong(1) > 0 ? reason : null;
            }
        } finally { required.free(); }
    }

	private String checkRequiredCheckConstraints(Connection connection, long deadline, List<AuthSchemaRequirement> snapshots)
			throws SQLException {
		Set<String> constraints = new LinkedHashSet<>();
		for (AuthSchemaRequirement requirement : snapshots) {
			for (AuthSchemaRequirement.CheckConstraintRequirement constraint
					: requirement.requiredCheckConstraints()) {
				constraints.add(constraint.relation() + "|" + constraint.constraint() + "|"
						+ constraint.acceptedDefinitionSha256Token());
			}
		}
		if (constraints.isEmpty()) return null;
		Array required = connection.createArrayOf(
				"text", constraints.toArray(String[]::new));
		try (PreparedStatement statement = prepare(
				connection, CHECK_CONSTRAINT_SQL, deadline)) {
			statement.setArray(1, required);
			try (ResultSet rows = statement.executeQuery()) {
				if (!rows.next()) return "constraint-inventory-unreadable";
				return rows.getLong(1) > 0 ? "required-check-constraint-unavailable" : null;
			}
		}
		finally {
			required.free();
		}
	}

	private String checkRequiredPrivileges(
			Connection connection, long deadline, Set<String> successfulMigrationVersions, List<AuthSchemaRequirement> snapshots)
			throws SQLException {
		Set<String> relationNames = new LinkedHashSet<>();
		Set<String> tablePrivileges = new LinkedHashSet<>();
		Set<String> columnPrivileges = new LinkedHashSet<>();
		for (AuthSchemaRequirement requirement : snapshots) {
			for (AuthSchemaRequirement.TablePrivilege privilege
					: requirement.requiredTablePrivileges()) {
				relationNames.add(privilege.relation());
				tablePrivileges.add(privilege.relation() + "|" + privilege.privilege());
			}
			for (AuthSchemaRequirement.ColumnPrivilege privilege
					: requirement.requiredColumnPrivileges()) {
				relationNames.add(privilege.relation());
				columnPrivileges.add(privilege.relation() + "|" + privilege.column() + "|"
						+ privilege.privilege());
			}
			for (AuthSchemaRequirement.MigrationVersionedColumnPrivilege versioned
					: requirement.requiredMigrationVersionedColumnPrivileges()) {
				if (!successfulMigrationVersions.contains(
						versioned.activationMigrationVersion())) {
					continue;
				}
				AuthSchemaRequirement.ColumnPrivilege privilege = versioned.columnPrivilege();
				relationNames.add(privilege.relation());
				columnPrivileges.add(privilege.relation() + "|" + privilege.column() + "|"
						+ privilege.privilege());
			}
		}
		if (relationNames.isEmpty()) {
			return null;
		}

		List<Array> arrays = new ArrayList<>();
		try {
			arrays.add(connection.createArrayOf("text", relationNames.toArray(String[]::new)));
			arrays.add(connection.createArrayOf("text", tablePrivileges.toArray(String[]::new)));
			arrays.add(connection.createArrayOf("text", columnPrivileges.toArray(String[]::new)));
			try (PreparedStatement statement = prepare(connection, PRIVILEGE_SQL, deadline)) {
				statement.setArray(1, arrays.get(0));
				statement.setArray(2, arrays.get(1));
				statement.setArray(3, arrays.get(2));
				try (ResultSet rows = statement.executeQuery()) {
					if (!rows.next()) {
						return "runtime-grant-unreadable";
					}
					return rows.getLong(1) > 0 ? "runtime-grant-mismatch" : null;
				}
			}
		}
		finally {
			for (Array array : arrays) {
				array.free();
			}
		}
	}

    private static final class BoundedReadinessContext implements AuthSchemaRequirement.ReadinessContext, AutoCloseable {
        private Connection connection;
        private final long deadline;
        private final Set<String> versions;
        private final Thread owner = Thread.currentThread();
        BoundedReadinessContext(Connection connection, long deadline, Set<String> versions) {
            this.connection = connection;
            this.deadline = deadline;
            this.versions = Set.copyOf(versions);
        }
        private void checkScope() {
            if (connection == null || Thread.currentThread() != owner) throw new AuthSchemaRequirement.SchemaProbeException();
            if (deadline - System.nanoTime() < 1_000_000_000L) throw new BudgetExhaustedException();
        }
        @Override public boolean migrationSucceeded(String version) {
            checkScope();
            if (version == null || !version.matches("[1-9][0-9]*")) throw new AuthSchemaRequirement.SchemaProbeException();
            return versions.contains(version);
        }
        @Override public AuthSchemaRequirement.CatalogProbeResult probe(AuthSchemaRequirement.CatalogProbeRequest request)
                throws SQLException {
            checkScope();
            long present = presenceCount(request);
            if (present == 0) return new AuthSchemaRequirement.CatalogProbeResult(List.of(), List.of(), List.of());
            List<String> relations = new ArrayList<>();
            List<AuthSchemaRequirement.ColumnMetadata> columns = new ArrayList<>();
            List<AuthSchemaRequirement.RelationMetadata> metadata = new ArrayList<>();
            List<AuthSchemaRequirement.CheckMetadata> checks = new ArrayList<>();
            if (!request.relations().isEmpty()) {
                query(PROBE_RELATIONS_SQL, request.relations(), rows -> {
                    String name=probeString(rows,1);relations.add(name);metadata.add(new AuthSchemaRequirement.RelationMetadata(name,probeString(rows,2),probeString(rows,3),rows.getBoolean(4),rows.getBoolean(5),rows.getLong(6),rows.getLong(7),rows.getLong(8),rows.getLong(9),rows.getLong(10)));
                });
            }
            if (!request.columns().isEmpty()) {
                query(PROBE_COLUMNS_SQL, request.columns().stream().map(AuthSchemaRequirement.ColumnKey::token).toList(),
                        rows -> columns.add(new AuthSchemaRequirement.ColumnMetadata(
                                new AuthSchemaRequirement.ColumnKey(probeString(rows,1), probeString(rows,2)),
                                probeString(rows,3), rows.getBoolean(4), rows.getString(5), rows.getBoolean(6))));
            }
            if (!request.checks().isEmpty()) {
                query(PROBE_CHECKS_SQL, request.checks().stream().map(AuthSchemaRequirement.CheckKey::token).toList(),
                        rows -> checks.add(new AuthSchemaRequirement.CheckMetadata(
                                new AuthSchemaRequirement.CheckKey(probeString(rows,1), probeString(rows,2)),
                                probeString(rows,3), rows.getBoolean(4), rows.getBoolean(5), probeString(rows,6))));
            }
            checkScope();
            if (present != relations.size() + columns.size() + checks.size()) {
                throw new AuthSchemaRequirement.SchemaProbeException();
            }
            return new AuthSchemaRequirement.CatalogProbeResult(relations, columns, checks,metadata);
        }
        private static String probeString(ResultSet rows,int index)throws SQLException {
            String value=rows.getString(index);if(value==null||value.isEmpty())throw new AuthSchemaRequirement.SchemaProbeException();return value;
        }
        private long presenceCount(AuthSchemaRequirement.CatalogProbeRequest request) throws SQLException {
            var arrays = new ArrayList<Array>();
            try {
                arrays.add(connection.createArrayOf("text", request.relations().toArray(String[]::new)));
                arrays.add(connection.createArrayOf("text", request.columns().stream().map(AuthSchemaRequirement.ColumnKey::token).toArray(String[]::new)));
                arrays.add(connection.createArrayOf("text", request.checks().stream().map(AuthSchemaRequirement.CheckKey::token).toArray(String[]::new)));
                try (PreparedStatement statement = prepare(connection, PROBE_COUNT_SQL, deadline)) {
                    for (int index = 0; index < arrays.size(); index++) statement.setArray(index + 1, arrays.get(index));
                    try (ResultSet rows = statement.executeQuery()) {
                        if (!rows.next()) throw new AuthSchemaRequirement.SchemaProbeException();
                        long count = rows.getLong(1);
                        if (rows.wasNull() || count < 0 || count > request.relations().size() + request.columns().size() + request.checks().size()) {
                            throw new AuthSchemaRequirement.SchemaProbeException();
                        }
                        return count;
                    }
                }
            } finally { for (var array : arrays) array.free(); }
        }
        private void query(String sql, List<String> tokens, RowConsumer consumer) throws SQLException {
            checkScope();
            Array names = connection.createArrayOf("text", tokens.toArray(String[]::new));
            try (PreparedStatement statement = prepare(connection, sql, deadline)) {
                statement.setArray(1, names);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) { checkScope(); consumer.accept(rows); }
                }
            } finally { names.free(); }
        }
        @Override public void close() { connection = null; }
        @FunctionalInterface private interface RowConsumer { void accept(ResultSet rows) throws SQLException; }
    }

	private record MigrationHistory(String failure, Set<String> successfulVersions) {
		private MigrationHistory {
			successfulVersions = Set.copyOf(successfulVersions);
		}
	}

	/**
	 * Bounds this statement twice: how long the server may take, and how long this thread may wait
	 * for an answer that may never come.
	 *
	 * <p>The two are not the same guarantee. A query timeout only asks the server to cancel, and
	 * that request needs a working network path to travel on. A connection whose peer has gone away
	 * without a reset, or whose path is blackholing, leaves the thread inside the read with no
	 * cancellation ever arriving, so only a socket deadline ends it.
	 *
	 * <p>Both are recomputed per statement from the budget that is actually left. Setting the socket
	 * deadline once at checkout would hand the last statement the whole remaining budget again,
	 * which is how a probe that starts its final read just inside the budget can finish well outside
	 * it.
	 *
	 * <p>The socket deadline goes on the checked-out connection rather than on the pool, because the
	 * pool is shared with the ordinary auth queries that later work adds and those carry their own
	 * time budgets. The pool restores the value when the connection goes back.
	 */
	static PreparedStatement prepare(Connection connection, String sql, long deadline)
			throws SQLException {
		long remainingNanos = deadline - System.nanoTime();
		long remainingMillis = remainingNanos / 1_000_000L;
		long remainingSeconds = remainingNanos / 1_000_000_000L;
		if (remainingSeconds < 1) {
			// setQueryTimeout takes whole seconds and reads zero as no limit at all, so less than a
			// second left is the end of the budget rather than one unbounded last statement.
			throw new BudgetExhaustedException();
		}
		connection.setNetworkTimeout(Runnable::run, (int) remainingMillis);
		PreparedStatement statement = connection.prepareStatement(sql);
		statement.setQueryTimeout((int) Math.min(STATEMENT_TIMEOUT_SECONDS, remainingSeconds));
		return statement;
	}

	private static Health down(String reason) {
		return Health.down().withDetail("reason", reason).build();
	}

	/** Signals that the total readiness budget ran out between statements. */
	private static final class BudgetExhaustedException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		BudgetExhaustedException() {
			super(null, null, false, false);
		}

	}

}
