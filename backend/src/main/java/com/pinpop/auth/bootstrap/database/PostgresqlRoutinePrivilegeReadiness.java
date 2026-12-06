package com.pinpop.auth.bootstrap.database;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import com.pinpop.auth.application.port.in.readiness.AuthRoutinePrivilegeReadiness;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.RoutinePrivilege;

/** Exact, migration-gated authority for runtime and PUBLIC routine privileges. */
final class PostgresqlRoutinePrivilegeReadiness implements AuthRoutinePrivilegeReadiness {

	private static final Duration STANDALONE_BUDGET = Duration.ofSeconds(5);

	private static final String ROUTINE_PRIVILEGE_SQL = """
			with declared(token) as (
			  select unnest(?::text[])
			), declared_routine(signature, privilege_type, migration_active) as (
			  select split_part(token, '|', 1) || '.' || split_part(token, '|', 2)
			      || '(' || split_part(token, '|', 3) || ')',
			    split_part(token, '|', 4),
			    exists (
			      select 1
			      from public.flyway_schema_history history
			      where history.version = split_part(token, '|', 5)
			        and history.success
			    )
			  from declared
			), activated(signature, privilege_type) as (
			  select signature, privilege_type
			  from declared_routine
			  where migration_active
			), runtime_role as (
			  select oid from pg_catalog.pg_roles where rolname = 'pinpop_auth_runtime'
			), managed_routine as (
			  select routine_entry.oid, routine_entry.proowner, routine_entry.proacl,
			    namespace_entry.nspname || '.' || routine_entry.proname || '('
			      || pg_catalog.oidvectortypes(routine_entry.proargtypes) || ')' as signature
			  from pg_catalog.pg_proc routine_entry
			  join pg_catalog.pg_namespace namespace_entry
			    on namespace_entry.oid = routine_entry.pronamespace
			  where namespace_entry.nspname in ('public', 'pinpop')
			), pg_trgm_extension as (
			  select extension_entry.oid
			  from pg_catalog.pg_extension extension_entry
			  join pg_catalog.pg_namespace namespace_entry
			    on namespace_entry.oid = extension_entry.extnamespace
			  where extension_entry.extname = 'pg_trgm' and extension_entry.extversion = '1.6'
			    and namespace_entry.nspname = 'public'
			    and pg_catalog.pg_get_userbyid(extension_entry.extowner) in ('pinpop_migrator', 'rdsadmin')
			), pg_trgm_routine as (
			  select managed_routine.*
			  from managed_routine
			  join pg_catalog.pg_proc routine_entry on routine_entry.oid = managed_routine.oid
			  join pg_catalog.pg_namespace namespace_entry on namespace_entry.oid = routine_entry.pronamespace
			  join pg_catalog.pg_depend dependency_entry on dependency_entry.objid = managed_routine.oid
			  join pg_trgm_extension on pg_trgm_extension.oid = dependency_entry.refobjid
			  where dependency_entry.classid = 'pg_catalog.pg_proc'::regclass
			    and dependency_entry.refclassid = 'pg_catalog.pg_extension'::regclass
			    and dependency_entry.deptype = 'e' and namespace_entry.nspname = 'public'
			    and exists (select 1 from public.flyway_schema_history where version = '8' and success)
			), pg_trgm_public(signature) as (
			  select pg_trgm_routine.signature
			  from pg_trgm_routine
			  cross join lateral pg_catalog.aclexplode(coalesce(
			    pg_trgm_routine.proacl, pg_catalog.acldefault('f', pg_trgm_routine.proowner))) acl
			  where acl.grantee = 0 and acl.privilege_type = 'EXECUTE'
			    and not acl.is_grantable and acl.grantor = pg_trgm_routine.proowner
			), expected_acl(token) as (
			  select signature || ':pinpop_auth_runtime:' || privilege_type || ':false'
			  from activated
			  union all
			  select signature || ':PUBLIC:EXECUTE:false' from pg_trgm_public
			), expected_effective(token) as (
			  select signature from activated
			  union all
			  select signature from pg_trgm_public
			), invalid_extension(token) as (
			  select 'pg_trgm-identity'
			  where exists (select 1 from public.flyway_schema_history where version = '8' and success)
			      <> exists (select 1 from pg_trgm_extension)
			    or exists (select 1 from pg_catalog.pg_extension where extname = 'pg_trgm'
			      and oid not in (select oid from pg_trgm_extension))
			), actual_acl(token) as (
			  select managed_routine.signature || ':'
			    || case when acl.grantee = 0 then 'PUBLIC'
			       else pg_catalog.pg_get_userbyid(acl.grantee) end || ':'
			    || upper(acl.privilege_type) || ':' || acl.is_grantable
			  from managed_routine
			  cross join lateral pg_catalog.aclexplode(coalesce(
			    managed_routine.proacl,
			    pg_catalog.acldefault('f', managed_routine.proowner))) acl
			  where upper(acl.privilege_type) = 'EXECUTE'
			    and acl.grantee in (0, (select oid from runtime_role))
			), actual_effective(token) as (
			  select managed_routine.signature
			  from managed_routine
			  where pg_catalog.has_function_privilege(
			    (select oid from runtime_role), managed_routine.oid, 'EXECUTE')
			), premature_declared(token) as (
			  select declared_routine.signature
			  from declared_routine
			  join managed_routine
			    on managed_routine.signature = declared_routine.signature
			  where not declared_routine.migration_active
			), difference(token) as (
			  (select token from actual_acl except select token from expected_acl)
			  union all
			  (select token from expected_acl except select token from actual_acl)
			  union all
			  (select token from actual_effective except select token from expected_effective)
			  union all
			  (select token from expected_effective except select token from actual_effective)
			  union all
			  select token from premature_declared
			  union all
			  select token from invalid_extension
			)
			select count(*) from difference
			""";

	private final DataSource dataSource;

	private final List<RoutinePrivilege> declarations;

	private final boolean conflictingDeclarations;

	PostgresqlRoutinePrivilegeReadiness(
			DataSource dataSource,
			List<AuthSchemaRequirement> requirements
	) {
		this.dataSource = java.util.Objects.requireNonNull(dataSource, "dataSource");
		Map<String, RoutinePrivilege> exact = new LinkedHashMap<>();
		boolean conflict = false;
		for (AuthSchemaRequirement requirement : List.copyOf(requirements)) {
			for (RoutinePrivilege declaration : requirement.requiredRoutinePrivileges()) {
				RoutinePrivilege existing = exact.putIfAbsent(
						declaration.signature(), declaration);
				if (existing != null && !existing.equals(declaration)) {
					conflict = true;
				}
			}
		}
		this.declarations = List.copyOf(exact.values());
		this.conflictingDeclarations = conflict;
	}

	@Override
	public boolean isReady() {
		long deadline = System.nanoTime() + STANDALONE_BUDGET.toNanos();
		try (Connection connection = this.dataSource.getConnection()) {
			return failure(connection, deadline) == null;
		}
		catch (SQLException | RuntimeException unavailableOrDrifted) {
			return false;
		}
	}

	String failure(Connection connection, long deadline) throws SQLException {
		if (this.conflictingDeclarations) {
			return "routine-requirement-conflict";
		}
		String[] tokens = this.declarations.stream()
				.map(PostgresqlRoutinePrivilegeReadiness::token)
				.toArray(String[]::new);
		Array declared = connection.createArrayOf("text", tokens);
		try (PreparedStatement statement = PostgresqlAuthHealthIndicator.prepare(
				connection, ROUTINE_PRIVILEGE_SQL, deadline)) {
			statement.setArray(1, declared);
			try (ResultSet rows = statement.executeQuery()) {
				if (!rows.next()) {
					return "routine-grant-unreadable";
				}
				return rows.getLong(1) == 0 ? null : "routine-grant-mismatch";
			}
		}
		finally {
			declared.free();
		}
	}

	private static String token(RoutinePrivilege declaration) {
		return declaration.schema() + "|" + declaration.name() + "|"
				+ declaration.identityArguments() + "|" + declaration.privilege() + "|"
				+ declaration.activationMigrationVersion();
	}

}
