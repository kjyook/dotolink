package com.pinpop.savedplacecard.bootstrap.database.mappreviewv2;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;

/** Exact map-only inventory layered on the existing Auth database readiness. */
public final class SavedPlaceMapPreviewReadiness {

	private static final String MIGRATION_SQL =
			"select count(distinct version) filter "
					+ "(where version = any (?::text[]) and success), "
					+ "count(*) filter (where not success), "
					+ "coalesce(array_agg(distinct version) filter "
					+ "(where success and version is not null), "
					+ "array[]::varchar[]) "
					+ "from public.flyway_schema_history";

	private static final String RELATION_SQL =
			"select count(*) from unnest(?::text[]) as required(name) "
					+ "where to_regclass(required.name) is null";

	private static final String INDEX_SQL = """
			select count(*)
			from unnest(?::text[]) as required(token)
			where not exists (
			  select 1 from pg_catalog.pg_index index_entry
			  where index_entry.indexrelid =
			      to_regclass(split_part(required.token, '|', 1))
			    and index_entry.indrelid =
			      to_regclass(split_part(required.token, '|', 2))
			    and index_entry.indisvalid and index_entry.indisready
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
			      and attribute_entry.attnum > 0 and not attribute_entry.attisdropped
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
			      and attribute_entry.attnum > 0 and not attribute_entry.attisdropped
			  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = current_user
			  cross join lateral pg_catalog.aclexplode(attribute_entry.attacl) exploded_acl
			  where exploded_acl.grantee in (0, runtime_role.oid)
			    and exploded_acl.is_grantable
			), unexpected_role_membership(relation_name, column_name, privilege_type) as (
			  select '', '', 'MEMBERSHIP'
			  from pg_catalog.pg_auth_members membership
			  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = current_user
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

	private final ObjectProvider<HealthIndicator> authReadiness;
	private final ObjectProvider<DataSource> dataSources;
	private final SavedPlaceMapPreviewSchemaRequirement requirement;

	public SavedPlaceMapPreviewReadiness(
			ObjectProvider<HealthIndicator> authReadiness,
			ObjectProvider<DataSource> dataSources,
			SavedPlaceMapPreviewSchemaRequirement requirement) {
		this.authReadiness = authReadiness;
		this.dataSources = dataSources;
		this.requirement = requirement;
	}

	public boolean isReady() {
		try {
			HealthIndicator auth = this.authReadiness.getIfAvailable();
			DataSource dataSource = this.dataSources.getIfUnique();
			if (auth == null || dataSource == null
					|| !Status.UP.equals(auth.health().getStatus())) {
				return false;
			}
			try (Connection connection = dataSource.getConnection()) {
				MigrationHistory migrations = migrationHistory(connection);
				return migrations.ready() && relationsReady(connection)
						&& indexesReady(connection)
						&& privilegesReady(connection, migrations.successfulVersions());
			}
		}
		catch (RuntimeException | SQLException unavailable) {
			return false;
		}
	}

	private MigrationHistory migrationHistory(Connection connection) throws SQLException {
		List<String> versions = this.requirement.requiredMigrationVersions();
		Array required = connection.createArrayOf("text", versions.toArray(String[]::new));
		try (PreparedStatement statement = connection.prepareStatement(MIGRATION_SQL)) {
			statement.setArray(1, required);
			try (ResultSet result = statement.executeQuery()) {
				if (!result.next() || result.getLong(1) != versions.size()
						|| result.getLong(2) != 0) {
					return MigrationHistory.unavailable();
				}
				Array successful = result.getArray(3);
				if (successful == null) {
					return MigrationHistory.unavailable();
				}
				try {
					if (!(successful.getArray() instanceof Object[] values)) {
						return MigrationHistory.unavailable();
					}
					Set<String> successfulVersions = new LinkedHashSet<>();
					for (Object value : values) {
						if (!(value instanceof String version)
								|| !version.matches("[1-9][0-9]*")) {
							return MigrationHistory.unavailable();
						}
						successfulVersions.add(version);
					}
					return new MigrationHistory(true, Set.copyOf(successfulVersions));
				}
				finally {
					successful.free();
				}
			}
		}
		finally {
			required.free();
		}
	}

	private boolean relationsReady(Connection connection) throws SQLException {
		return zero(connection, RELATION_SQL, java.util.Collections.singletonList(
				this.requirement.requiredRelations().toArray(String[]::new)));
	}

	private boolean indexesReady(Connection connection) throws SQLException {
		String[] indexes = this.requirement.requiredIndexes().stream()
				.map(index -> index.index() + "|" + index.relation()).toArray(String[]::new);
		return zero(connection, INDEX_SQL,
				java.util.Collections.singletonList(indexes));
	}

	private boolean privilegesReady(
			Connection connection, Set<String> successfulMigrationVersions)
			throws SQLException {
		String[] relations = this.requirement.requiredRelations().toArray(String[]::new);
		String[] tables = this.requirement.requiredTablePrivileges().stream()
				.map(value -> value.relation() + "|" + value.privilege())
				.toArray(String[]::new);
		Set<String> expectedColumns = new LinkedHashSet<>();
		this.requirement.requiredColumnPrivileges().stream()
				.map(SavedPlaceMapPreviewReadiness::columnPrivilegeToken)
				.forEach(expectedColumns::add);
		this.requirement.requiredMigrationVersionedColumnPrivileges().stream()
				.filter(value -> successfulMigrationVersions.contains(
						value.activationMigrationVersion()))
				.map(value -> columnPrivilegeToken(value.columnPrivilege()))
				.forEach(expectedColumns::add);
		String[] columns = expectedColumns.toArray(String[]::new);
		return zero(connection, PRIVILEGE_SQL, List.of(relations, tables, columns));
	}

	private static String columnPrivilegeToken(
			SavedPlaceMapPreviewSchemaRequirement.ColumnPrivilege value) {
		return value.relation() + "|" + value.column() + "|" + value.privilege();
	}

	private static boolean zero(
			Connection connection, String sql, List<String[]> parameters) throws SQLException {
		List<Array> arrays = new java.util.ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			for (int index = 0; index < parameters.size(); index++) {
				Array array = connection.createArrayOf("text", parameters.get(index));
				arrays.add(array);
				statement.setArray(index + 1, array);
			}
			try (ResultSet result = statement.executeQuery()) {
				return result.next() && result.getLong(1) == 0;
			}
		}
		finally {
			for (Array array : arrays) {
				array.free();
			}
		}
	}

	private record MigrationHistory(boolean ready, Set<String> successfulVersions) {
		private MigrationHistory {
			successfulVersions = Set.copyOf(successfulVersions);
		}

		private static MigrationHistory unavailable() {
			return new MigrationHistory(false, Set.of());
		}
	}
}
