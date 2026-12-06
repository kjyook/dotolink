package com.pinpop.placeenrichment.bootstrap.outbox;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.pinpop.auth.application.port.in.readiness.AuthRoutinePrivilegeReadiness;
import com.pinpop.placeenrichment.bootstrap.database.PlaceEnrichmentCatalogReadiness;
import com.pinpop.placeenrichment.bootstrap.database.PlaceEnrichmentSchemaRequirement;
import com.pinpop.placeenrichment.bootstrap.database.ResearchCheckpointConstraints;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Fail-closed V6 baseline or Research-enabled V6/V10 runtime readiness. */
public final class PlaceEnrichmentRuntimeReadiness {

	private static final String RUNTIME_ROLE = "pinpop_auth_runtime";

	private static final Set<String> PROVIDER_READ_RELATIONS = Set.of(
			"pinpop.provider_places", "pinpop.provider_place_snapshots");

	private static final Set<String> PROVIDER_READ_PRIVILEGES = Set.of(
			"pinpop.provider_places:pinpop_auth_runtime:SELECT:false",
			"pinpop.provider_place_snapshots:pinpop_auth_runtime:SELECT:false");

	private static final Map<String, String> INDEX_COLUMNS = Map.of(
			"pinpop.place_enrichment_jobs_claim_index",
			"status,next_attempt_at,processing_until,requested_at,id",
			"pinpop.place_enrichment_attempts_job_status_index",
			"job_id,status,attempt_no",
			"pinpop.place_enrichment_outbox_claim_index",
			"status,claim_until,created_at,id");

	private static final int CONSTRAINT_SIGNATURE_COUNT = 77;

	// PostgreSQL 18 runtime-role signature with constraint deparse fixed to UTC.
	private static final String CONSTRAINT_SIGNATURE_SHA256 =
			"07279c89b48d100685d9fab10d676eca1c4225b98f7699f8109bed531b33847e";

	private final JdbcClient jdbc;

	private final PlaceEnrichmentCatalogReadiness catalog;

	private final PlaceEnrichmentSchemaRequirement requirement;

	private final AuthRoutinePrivilegeReadiness routinePrivileges;

	private final boolean researchCheckpointRequired;
	private final boolean mapFirstSchema;
    private final boolean descriptionSchema;
	private static final int MAP_FIRST_CONSTRAINT_COUNT = 88;
	// Observed on disposable PostgreSQL 18 as the provisioned runtime role.
	private static final String MAP_FIRST_CONSTRAINT_SHA256 = "293a0ef1505c2e8710c95c556c153930032c716e6f18dfcba245b589f7e6760c";
    // Observed as the provisioned runtime role on isolated PostgreSQL18 V1-V28; never from the active DB.
    private static final int DESCRIPTION_CONSTRAINT_COUNT = 89;
    private static final String DESCRIPTION_CONSTRAINT_SHA256 = "c7f43c8a078d2ae2712ce3872a961447b6fa831c8c7359c4561825a1d3e297ee";

	public PlaceEnrichmentRuntimeReadiness(
			JdbcClient jdbc,
			AuthRoutinePrivilegeReadiness routinePrivileges
	) {
		this(jdbc, routinePrivileges, false);
	}

	private PlaceEnrichmentRuntimeReadiness(
			JdbcClient jdbc,
			AuthRoutinePrivilegeReadiness routinePrivileges,
			boolean researchCheckpointRequired
	) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
		this.mapFirstSchema = mapFirstPresent(jdbc);
        this.descriptionSchema = this.mapFirstSchema && PlaceEnrichmentCatalogReadiness.hasDescriptionColumn(jdbc);
		researchCheckpointRequired = researchCheckpointRequired || this.mapFirstSchema;
		this.catalog = this.mapFirstSchema ? PlaceEnrichmentCatalogReadiness.mapFirst(jdbc) : researchCheckpointRequired
				? new PlaceEnrichmentCatalogReadiness(jdbc)
				: PlaceEnrichmentCatalogReadiness.baselinePipeline(jdbc);
		this.requirement = this.mapFirstSchema ? PlaceEnrichmentSchemaRequirement.mapFirst() : researchCheckpointRequired
				? new PlaceEnrichmentSchemaRequirement()
				: PlaceEnrichmentSchemaRequirement.baselinePipeline();
		this.routinePrivileges = Objects.requireNonNull(
				routinePrivileges, "routinePrivileges");
		this.researchCheckpointRequired = researchCheckpointRequired;
	}

	private static boolean mapFirstPresent(JdbcClient jdbc) {
		try { return PlaceEnrichmentCatalogReadiness.hasMapFirstColumns(jdbc); }
		catch (RuntimeException unavailable) { return false; }
	}
	public boolean mapFirstReady() { return this.mapFirstSchema && isReady(); }
    public boolean descriptionReady() { return this.descriptionSchema && mapFirstReady(); }

	public static PlaceEnrichmentRuntimeReadiness requiringResearchCheckpoint(
			JdbcClient jdbc,
			AuthRoutinePrivilegeReadiness routinePrivileges
	) {
		return new PlaceEnrichmentRuntimeReadiness(jdbc, routinePrivileges, true);
	}

	public boolean isReady() {
		return check().ready();
	}

	CheckResult check() {
		try {
			if (!this.catalog.isReady()) {
				return CheckResult.failed(Stage.CATALOG);
			}
			if (!RUNTIME_ROLE.equals(this.jdbc.sql("select current_user")
					.query(String.class).single())) {
				return CheckResult.failed(Stage.RUNTIME_ROLE);
			}
			if (!roleAndDdlReady()) {
				return CheckResult.failed(Stage.ROLE_DDL);
			}
			if (!defaultPrivilegesReady() || !this.routinePrivileges.isReady()) {
				return CheckResult.failed(Stage.DEFAULT_PRIVILEGES);
			}
			if (!migrationsReady()) {
				return CheckResult.failed(Stage.MIGRATIONS);
			}
			if (!constraintDefinitionsReady()) {
				return CheckResult.failed(Stage.CONSTRAINTS);
			}
			if (!indexesReady()) {
				return CheckResult.failed(Stage.INDEXES);
			}
			if (!providerPrivilegesReady()) {
				return CheckResult.failed(Stage.PROVIDER_PRIVILEGES);
			}
			if (!privilegesReady()) {
				return CheckResult.failed(Stage.RUNTIME_PRIVILEGES);
			}
			return CheckResult.passing();
		}
		catch (RuntimeException unavailableOrDrifted) {
			return CheckResult.failed(Stage.UNAVAILABLE);
		}
	}

	enum Stage {

		READY("ready"),
		CATALOG("catalog"),
		RUNTIME_ROLE("runtime-role"),
		ROLE_DDL("role-ddl"),
		DEFAULT_PRIVILEGES("default-privileges"),
		MIGRATIONS("migrations"),
		CONSTRAINTS("constraints"),
		INDEXES("indexes"),
		PROVIDER_PRIVILEGES("provider-privileges"),
		RUNTIME_PRIVILEGES("runtime-privileges"),
		UNAVAILABLE("unavailable");

		private final String label;

		Stage(String label) {
			this.label = label;
		}

		String label() {
			return this.label;
		}
	}

	record CheckResult(boolean ready, Stage stage) {

		private static CheckResult passing() {
			return new CheckResult(true, Stage.READY);
		}

		private static CheckResult failed(Stage stage) {
			return new CheckResult(false, stage);
		}
	}

	private boolean roleAndDdlReady() {
		return Boolean.TRUE.equals(this.jdbc.sql("""
				with runtime_role as (
				  select * from pg_catalog.pg_roles where rolname = current_user
				)
				select
				  (select count(*) = 1 from runtime_role)
				  and (select rolcanlogin and not rolsuper and not rolcreatedb
				    and not rolcreaterole and not rolinherit and not rolreplication
				    and not rolbypassrls and rolconnlimit = -1
				    and rolvaliduntil = 'infinity'::timestamptz
				    from runtime_role)
				  and not exists (
				    select 1 from pg_catalog.pg_auth_members membership
				    where (membership.roleid = (select oid from runtime_role)
				       or membership.member = (select oid from runtime_role))
				      and not (current_user = 'pinpop_auth_runtime'
				        and membership.roleid = (select oid from runtime_role)
				        and (select member_role.rolname from pg_catalog.pg_roles member_role
				          where member_role.oid = membership.member) = 'pinpop_migrator'
				        and membership.admin_option
				        and not membership.inherit_option and not membership.set_option))
				  and has_database_privilege(current_database(), 'CONNECT')
				  and not has_database_privilege(current_database(), 'CREATE')
				  and not has_database_privilege(current_database(), 'TEMPORARY')
				  and has_schema_privilege('public', 'USAGE')
				  and has_schema_privilege('pinpop', 'USAGE')
				  and not has_schema_privilege('public', 'CREATE')
				  and not has_schema_privilege('pinpop', 'CREATE')
				  and not exists (
				    select 1
				    from pg_catalog.pg_class relation_entry
				    join pg_catalog.pg_namespace namespace_entry
				      on namespace_entry.oid = relation_entry.relnamespace
				    where namespace_entry.nspname in ('public', 'pinpop')
				      and relation_entry.relowner = (select oid from runtime_role))
				  and not exists (
				    select 1
				    from pg_catalog.pg_proc routine_entry
				    join pg_catalog.pg_namespace namespace_entry
				      on namespace_entry.oid = routine_entry.pronamespace
				    where namespace_entry.nspname in ('public', 'pinpop')
				      and routine_entry.proowner = (select oid from runtime_role))
				""").query(Boolean.class).single());
	}

	private boolean defaultPrivilegesReady() {
		return Boolean.TRUE.equals(this.jdbc.sql("""
				with runtime_role as (
				  select oid from pg_catalog.pg_roles where rolname = current_user
				)
				select
				  not exists (
				    select 1
				    from pg_catalog.pg_default_acl default_acl
				    cross join lateral pg_catalog.aclexplode(default_acl.defaclacl) acl
				    where default_acl.defaclobjtype in ('r', 'S', 'f')
				      and (default_acl.defaclnamespace = 0
				        or default_acl.defaclnamespace in (
				          select oid from pg_catalog.pg_namespace
				          where nspname in ('public', 'pinpop')))
				      and acl.grantee in (0, (select oid from runtime_role)))
				  and not exists (
				    select 1
				    from pg_catalog.pg_parameter_acl parameter_acl
				    cross join lateral pg_catalog.aclexplode(parameter_acl.paracl) acl
				    where acl.grantee in (0, (select oid from runtime_role)))
				""").query(Boolean.class).single());
	}

	private boolean migrationsReady() {
        if (this.descriptionSchema && !Boolean.TRUE.equals(this.jdbc.sql("select count(*) = 1 from public.flyway_schema_history where version = '28' and success")
                .query(Boolean.class).single())) return false;
		for (String version : this.requirement.requiredMigrationVersions()) {
			boolean ready = Boolean.TRUE.equals(this.jdbc.sql("""
					select count(*) = 1
					from public.flyway_schema_history
					where version = :version and success
					""").param("version", version).query(Boolean.class).single());
			if (!ready) {
				return false;
			}
		}
		return true;
	}

	private boolean indexesReady() {
		Set<String> expected = new LinkedHashSet<>();
		for (var required : this.requirement.requiredIndexes()) {
			expected.add(required.index() + ":" + required.relation() + ":"
					+ INDEX_COLUMNS.get(required.index()));
		}
		String[] indexes = this.requirement.requiredIndexes().stream()
				.map(PlaceEnrichmentSchemaRequirement.IndexRequirement::index)
				.toArray(String[]::new);
		Set<String> actual = new LinkedHashSet<>(this.jdbc.sql("""
				select index_namespace.nspname || '.' || index_relation.relname || ':'
				  || table_namespace.nspname || '.' || table_relation.relname || ':'
				  || string_agg(attribute_entry.attname, ',' order by key_entry.ordinality)
				from pg_catalog.pg_index index_entry
				join pg_catalog.pg_class index_relation
				  on index_relation.oid = index_entry.indexrelid
				join pg_catalog.pg_am index_method
				  on index_method.oid = index_relation.relam
				 and index_method.amname = 'btree'
				join pg_catalog.pg_namespace index_namespace
				  on index_namespace.oid = index_relation.relnamespace
				join pg_catalog.pg_class table_relation
				  on table_relation.oid = index_entry.indrelid
				join pg_catalog.pg_namespace table_namespace
				  on table_namespace.oid = table_relation.relnamespace
				cross join lateral unnest(index_entry.indkey::smallint[])
				  with ordinality key_entry(attribute_number, ordinality)
				join pg_catalog.pg_attribute attribute_entry
				  on attribute_entry.attrelid = table_relation.oid
				 and attribute_entry.attnum = key_entry.attribute_number
				where index_namespace.nspname || '.' || index_relation.relname = any (:indexes)
				  and index_entry.indisvalid
				  and index_entry.indisready
				  and index_entry.indislive
				  and not index_entry.indisunique
				  and not index_entry.indisprimary
				  and index_entry.indpred is null
				  and index_entry.indexprs is null
				  and index_entry.indnatts = index_entry.indnkeyatts
				  and not exists (
				    select 1
				    from unnest(index_entry.indoption::smallint[]) option_entry(option_value)
				    where option_entry.option_value <> 0)
				  and not exists (
				    select 1
				    from unnest(index_entry.indclass::oid[]) class_entry(operator_class_oid)
				    join pg_catalog.pg_opclass operator_class
				      on operator_class.oid = class_entry.operator_class_oid
				    where operator_class.opcmethod <> index_relation.relam
				       or not operator_class.opcdefault)
				  and not exists (
				    select 1
				    from unnest(index_entry.indcollation::oid[]) with ordinality
				      collation_entry(collation_oid, ordinality)
				    join unnest(index_entry.indkey::smallint[]) with ordinality
				      indexed_key(attribute_number, ordinality)
				      using (ordinality)
				    join pg_catalog.pg_attribute indexed_attribute
				      on indexed_attribute.attrelid = table_relation.oid
				     and indexed_attribute.attnum = indexed_key.attribute_number
				    where collation_entry.collation_oid <> indexed_attribute.attcollation)
				group by index_namespace.nspname, index_relation.relname,
				  table_namespace.nspname, table_relation.relname
				order by index_namespace.nspname, index_relation.relname
				""").param("indexes", indexes).query(String.class).list());
		return actual.equals(expected);
	}

	private boolean constraintDefinitionsReady() {
		List<String> signatures = constraintSignatures(this.jdbc, this.requirement);
        if (this.descriptionSchema) return signatures.size() == DESCRIPTION_CONSTRAINT_COUNT
                && DESCRIPTION_CONSTRAINT_SHA256.equals(sha256(String.join("\n", signatures)));
		if (this.mapFirstSchema) return signatures.size() == MAP_FIRST_CONSTRAINT_COUNT
				&& MAP_FIRST_CONSTRAINT_SHA256.equals(sha256(String.join("\n", signatures)));
		List<String> legacy = this.researchCheckpointRequired
				? ResearchCheckpointConstraints.checkedV6Projection(signatures)
				: ResearchCheckpointConstraints.checkedV6CompatibleProjection(signatures);
		return legacy.size() == CONSTRAINT_SIGNATURE_COUNT
				&& CONSTRAINT_SIGNATURE_SHA256.equals(sha256(String.join("\n", legacy)));
	}

	static List<String> constraintSignatures(JdbcClient jdbc, PlaceEnrichmentSchemaRequirement requirement) {
		String[] relations = requirement.requiredRelations().stream()
				.map(relation -> relation.substring(relation.indexOf('.') + 1))
				.toArray(String[]::new);
		return jdbc.sql("""
				with previous_timezone as materialized (
				  select pg_catalog.current_setting('TimeZone') as value
				), constraint_signatures as materialized (
				  select relation_entry.relname as relation_name,
				    constraint_entry.conname as constraint_name,
				    previous_timezone.value as previous_timezone,
				    relation_entry.relname || ':' || constraint_entry.conname || ':'
				      || constraint_entry.contype::text || ':'
				      || constraint_entry.condeferrable::int || ':'
				      || constraint_entry.condeferred::int || ':'
				      || constraint_entry.convalidated::int || ':'
				      || constraint_entry.conenforced::int || ':'
				      || case when pg_catalog.set_config('TimeZone', 'UTC', true) = 'UTC'
				        then pg_catalog.pg_get_constraintdef(constraint_entry.oid, false)
				        end as signature
				  from pg_catalog.pg_constraint constraint_entry
				  join pg_catalog.pg_class relation_entry
				    on relation_entry.oid = constraint_entry.conrelid
				  join pg_catalog.pg_namespace namespace_entry
				    on namespace_entry.oid = relation_entry.relnamespace
				  cross join previous_timezone
				  where namespace_entry.nspname = 'pinpop'
				    and relation_entry.relname = any (:relations)
				    and constraint_entry.contype <> 'n'
				  order by relation_entry.relname, constraint_entry.conname
				), restored_timezone as materialized (
				  select pg_catalog.set_config(
				    'TimeZone', min(previous_timezone), true) as value
				  from constraint_signatures
				)
				select constraint_signatures.signature
				from constraint_signatures
				cross join restored_timezone
				order by constraint_signatures.relation_name,
				  constraint_signatures.constraint_name
				""").param("relations", relations).query(String.class).list();
	}

	private static String sha256(String value) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(value.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException("SHA-256 is unavailable", impossible);
		}
	}

	private boolean privilegesReady() {
		Set<String> expectedTables = new LinkedHashSet<>();
		for (var required : this.requirement.requiredTablePrivileges()) {
			expectedTables.add(required.relation() + ":" + RUNTIME_ROLE + ":"
					+ required.privilege() + ":false");
		}
		Set<String> expectedColumns = new LinkedHashSet<>();
		for (var required : this.requirement.requiredColumnPrivileges()) {
			expectedColumns.add(required.relation() + ":" + required.column() + ":"
					+ RUNTIME_ROLE + ":" + required.privilege() + ":false");
		}
		return actualTablePrivileges().equals(expectedTables)
				&& actualColumnPrivileges().equals(expectedColumns);
	}

	private boolean providerPrivilegesReady() {
		Set<String> actual = new LinkedHashSet<>(this.jdbc.sql("""
				with runtime_role as (
				  select oid from pg_catalog.pg_roles where rolname = current_user
				)
				select namespace_entry.nspname || '.' || relation_entry.relname || ':'
				  || case when acl.grantee = 0 then 'PUBLIC'
				     else pg_catalog.pg_get_userbyid(acl.grantee) end || ':'
				  || upper(acl.privilege_type) || ':' || acl.is_grantable
				from pg_catalog.pg_class relation_entry
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				cross join lateral pg_catalog.aclexplode(relation_entry.relacl) acl
				where namespace_entry.nspname || '.' || relation_entry.relname
				  = any (:relations)
				  and acl.grantee <> relation_entry.relowner
				  and (acl.grantee <> (select oid from runtime_role)
				    or upper(acl.privilege_type) = 'SELECT')
				order by namespace_entry.nspname, relation_entry.relname,
				  acl.grantee, acl.privilege_type
				""").param("relations", PROVIDER_READ_RELATIONS.toArray(String[]::new))
				.query(String.class).list());
		return actual.equals(PROVIDER_READ_PRIVILEGES);
	}

	private Set<String> actualTablePrivileges() {
		return new LinkedHashSet<>(this.jdbc.sql("""
				with runtime_role as (
				  select oid from pg_catalog.pg_roles where rolname = current_user
				)
				select namespace_entry.nspname || '.' || relation_entry.relname || ':'
				  || case when acl.grantee = 0 then 'PUBLIC'
				     else pg_catalog.pg_get_userbyid(acl.grantee) end || ':'
				  || upper(acl.privilege_type) || ':' || acl.is_grantable
				from pg_catalog.pg_class relation_entry
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				cross join lateral pg_catalog.aclexplode(relation_entry.relacl) acl
				where namespace_entry.nspname || '.' || relation_entry.relname
				  = any (:relations)
				  and acl.grantee <> relation_entry.relowner
				order by namespace_entry.nspname, relation_entry.relname,
				  acl.grantee, acl.privilege_type
				""")
				.param("relations", this.requirement.requiredRelations().toArray(String[]::new))
				.query(String.class).list());
	}

	private Set<String> actualColumnPrivileges() {
		String[] relations = this.requirement.requiredRelations().stream()
				.map(relation -> relation.substring(relation.indexOf('.') + 1))
				.toArray(String[]::new);
		return new LinkedHashSet<>(this.jdbc.sql("""
				with runtime_role as (
				  select oid from pg_catalog.pg_roles where rolname = current_user
				)
				select namespace_entry.nspname || '.' || relation_entry.relname || ':'
				  || attribute_entry.attname || ':'
				  || case when acl.grantee = 0 then 'PUBLIC'
				     else pg_catalog.pg_get_userbyid(acl.grantee) end || ':'
				  || upper(acl.privilege_type) || ':' || acl.is_grantable
				from pg_catalog.pg_class relation_entry
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				join pg_catalog.pg_attribute attribute_entry
				  on attribute_entry.attrelid = relation_entry.oid
				 and attribute_entry.attnum > 0
				 and not attribute_entry.attisdropped
				cross join lateral pg_catalog.aclexplode(attribute_entry.attacl) acl
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname = any (:relations)
				  and acl.grantee <> relation_entry.relowner
				order by relation_entry.relname, attribute_entry.attnum,
				  acl.grantee, acl.privilege_type
				""")
				.param("relations", relations)
				.query(String.class).list());
	}
}
