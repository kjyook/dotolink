package com.pinpop.savedplacecard.bootstrap.database.libraryv2;

import java.util.Objects;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Exact V8 catalog and least-privilege verifier for capability-on startup. */
public final class SavedPlaceLibraryV2CatalogReadiness implements InitializingBean {

	private static final String MIGRATOR = "pinpop_migrator";

	private static final String RUNTIME = "pinpop_auth_runtime";

	private final JdbcClient jdbc;

	public SavedPlaceLibraryV2CatalogReadiness(JdbcClient jdbc) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
	}

	@Override
	public void afterPropertiesSet() {
		String reason = failureReason();
		if (reason != null) {
			throw new IllegalStateException(
					"saved-place library v2 catalog is not ready: " + reason);
		}
	}

	/** Returns false for every missing, additional, altered or over-privileged V8 object. */
	public boolean isReady() {
		return failureReason() == null;
	}

	String failureReason() {
		try {
			if (!serverEncoding()) {
				return "server-encoding";
			}
			if (!extension()) {
				return "extension";
			}
			if (!relationsAndColumns()) {
				return "relations-columns";
			}
			if (!constraints()) {
				return "constraints";
			}
			if (!routines()) {
				return "routines";
			}
			if (!triggers()) {
				return "triggers";
			}
			if (!indexes()) {
				return "indexes";
			}
			if (!privileges()) {
				return "privileges";
			}
			return null;
		}
		catch (RuntimeException unavailable) {
			return "unavailable";
		}
	}

	private boolean serverEncoding() {
		return "UTF8".equals(this.jdbc.sql(
				"select current_setting('server_encoding')")
				.query(String.class).single());
	}

	private boolean extension() {
		return one("""
				select count(*)
				from pg_catalog.pg_extension extension_entry
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = extension_entry.extnamespace
				join pg_catalog.pg_roles owner_entry
				  on owner_entry.oid = extension_entry.extowner
				where extension_entry.extname = 'pg_trgm'
				  and extension_entry.extversion = '1.6'
				  and namespace_entry.nspname = 'public'
				  and owner_entry.rolname in (:migrator, 'rdsadmin')
				  and exists (select 1 from public.flyway_schema_history where version = '8' and success)
				""");
	}

	private boolean relationsAndColumns() {
		return zero("""
				with expected_table(
				    relation_name, persistence, row_security, force_row_security) as (
				  values ('source_context_search_terms', 'p', false, false),
				    ('place_enrichment_summary_search_terms', 'p', false, false)
				), actual_table(
				    relation_name, persistence, row_security, force_row_security) as (
				  select relation_entry.relname::text,
				    relation_entry.relpersistence::text,
				    relation_entry.relrowsecurity,
				    relation_entry.relforcerowsecurity
				  from pg_catalog.pg_class relation_entry
				  join pg_catalog.pg_namespace namespace_entry
				    on namespace_entry.oid = relation_entry.relnamespace
				  join pg_catalog.pg_roles owner_entry
				    on owner_entry.oid = relation_entry.relowner
				  where namespace_entry.nspname = 'pinpop'
				    and relation_entry.relname in (
				      'source_context_search_terms',
				      'place_enrichment_summary_search_terms')
				    and relation_entry.relkind = 'r'
				    and owner_entry.rolname = :migrator
				), expected_column(
				    relation_name, ordinal, column_name, type_name, not_null,
				    generated_kind, collation_name, expression_text) as (
				  values
				    ('source_context_search_terms', 1, 'source_context_snapshot_id',
				      'uuid', true, '', '', ''),
				    ('source_context_search_terms', 2, 'place_context_id',
				      'text', false, '', 'default', ''),
				    ('source_context_search_terms', 3, 'place_context_key',
				      'text', true, 's', 'default',
				      'COALESCE(place_context_id, ''''::text)'),
				    ('source_context_search_terms', 4, 'scope',
				      'text', true, '', 'default', ''),
				    ('source_context_search_terms', 5, 'term_type',
				      'text', true, '', 'default', ''),
				    ('source_context_search_terms', 6, 'ordinal',
				      'smallint', true, '', '', ''),
				    ('source_context_search_terms', 7, 'normalized_term',
				      'text', true, '', 'C', ''),
				    ('place_enrichment_summary_search_terms', 1, 'snapshot_id',
				      'uuid', true, '', '', ''),
				    ('place_enrichment_summary_search_terms', 2, 'summary_item_id',
				      'uuid', true, '', '', ''),
				    ('place_enrichment_summary_search_terms', 3, 'keyword_ordinal',
				      'smallint', true, '', '', ''),
				    ('place_enrichment_summary_search_terms', 4, 'normalized_term',
				      'text', true, '', 'C', '')
				), actual_column(
				    relation_name, ordinal, column_name, type_name, not_null,
				    generated_kind, collation_name, expression_text) as (
				  select relation_entry.relname::text, attribute_entry.attnum::integer,
				    attribute_entry.attname::text,
				    pg_catalog.format_type(
				      attribute_entry.atttypid, attribute_entry.atttypmod),
				    attribute_entry.attnotnull,
				    attribute_entry.attgenerated::text,
				    coalesce(collation_entry.collname::text,
				      case when attribute_entry.attcollation <> 0 then 'default' else '' end),
				    coalesce(pg_catalog.pg_get_expr(
				      default_entry.adbin, default_entry.adrelid, true), '')
				  from pg_catalog.pg_attribute attribute_entry
				  join pg_catalog.pg_class relation_entry
				    on relation_entry.oid = attribute_entry.attrelid
				  join pg_catalog.pg_namespace namespace_entry
				    on namespace_entry.oid = relation_entry.relnamespace
				  left join pg_catalog.pg_attrdef default_entry
				    on default_entry.adrelid = attribute_entry.attrelid
				    and default_entry.adnum = attribute_entry.attnum
				  left join pg_catalog.pg_collation collation_entry
				    on collation_entry.oid = attribute_entry.attcollation
				    and collation_entry.collname = 'C'
				  where namespace_entry.nspname = 'pinpop'
				    and relation_entry.relname in (
				      'source_context_search_terms',
				      'place_enrichment_summary_search_terms')
				    and attribute_entry.attnum > 0
				    and not attribute_entry.attisdropped
				)
				select
				  (select count(*) from (
				    (select * from actual_table except all select * from expected_table)
				    union all
				    (select * from expected_table except all select * from actual_table)
				  ) table_difference)
				  +
				  (select count(*) from (
				    (select * from actual_column except all select * from expected_column)
				    union all
				    (select * from expected_column except all select * from actual_column)
				  ) column_difference)
				""");
	}

	private boolean constraints() {
		return zero("""
				with catalog_settings as materialized (
				  select pg_catalog.set_config('search_path', 'pg_catalog', true)
				), expected(
				    relation_name, constraint_name, constraint_type, definition_hash) as (
				  values
				    ('source_context_search_terms', 'source_context_search_terms_pk',
				      'p', '6a60041439b8c4d3b8fab9ad16d19fd8'),
				    ('source_context_search_terms', 'source_context_search_terms_snapshot_fk',
				      'f', '9ee8a2e005966de1868af5f02ecece5c'),
				    ('source_context_search_terms',
				      'source_context_search_terms_place_context_fk',
				      'f', 'fd939383dda6b81614a2ceb89f360a86'),
				    ('source_context_search_terms',
				      'source_context_search_terms_origin_shape_check',
				      'c', 'f9c58c24545d40b6f27c8b0609d08f4a'),
				    ('source_context_search_terms',
				      'source_context_search_terms_normalized_term_check',
				      'c', '0d587faa386ad0a37819648e61416cec'),
				    ('place_enrichment_summary_search_terms',
				      'place_enrichment_summary_search_terms_pk',
				      'p', '8ac37af0fb848ea2bd56fe797e6f1a3e'),
				    ('place_enrichment_summary_search_terms',
				      'place_enrichment_summary_search_terms_summary_item_fk',
				      'f', 'd5f33ba30068a20c0f96598fb2b2eebb'),
				    ('place_enrichment_summary_search_terms',
				      'place_enrichment_summary_search_terms_keyword_ordinal_check',
				      'c', '5e839107f21afcb91b1077d44dc26073'),
				    ('place_enrichment_summary_search_terms',
				      'place_enrichment_summary_search_terms_normalized_term_check',
				      'c', '0d587faa386ad0a37819648e61416cec')
				), actual(
				    relation_name, constraint_name, constraint_type, definition_hash) as (
				  select relation_entry.relname, constraint_entry.conname,
				    constraint_entry.contype::text,
				    pg_catalog.md5(pg_catalog.pg_get_constraintdef(
				      constraint_entry.oid, true))
				  from catalog_settings
				  cross join pg_catalog.pg_constraint constraint_entry
				  join pg_catalog.pg_class relation_entry
				    on relation_entry.oid = constraint_entry.conrelid
				  join pg_catalog.pg_namespace namespace_entry
				    on namespace_entry.oid = relation_entry.relnamespace
				  where namespace_entry.nspname = 'pinpop'
				    and relation_entry.relname in (
				      'source_context_search_terms',
				      'place_enrichment_summary_search_terms')
				    and constraint_entry.contype <> 'n'
				    and not constraint_entry.condeferrable
				    and not constraint_entry.condeferred
				    and constraint_entry.convalidated
				    and constraint_entry.conenforced
				    and (constraint_entry.contype <> 'f'
				      or (constraint_entry.confupdtype = 'a'
				        and constraint_entry.confdeltype = 'c'))
				), difference as (
				  (select * from actual except all select * from expected)
				  union all
				  (select * from expected except all select * from actual)
				  union all
				  select '', '', '', ''
				  where (select count(*)
				    from pg_catalog.pg_constraint constraint_entry
				    join pg_catalog.pg_class relation_entry
				      on relation_entry.oid = constraint_entry.conrelid
				    join pg_catalog.pg_namespace namespace_entry
				      on namespace_entry.oid = relation_entry.relnamespace
				    where namespace_entry.nspname = 'pinpop'
				      and relation_entry.relname in (
				        'source_context_search_terms',
				        'place_enrichment_summary_search_terms')
				      and constraint_entry.contype <> 'n') <> 9
				)
				select count(*) from difference
				""");
	}

	private boolean routines() {
		return zero("""
				with catalog_settings as materialized (
				  select pg_catalog.set_config('search_path', 'pg_catalog', true)
				), expected(
				    routine_name, identity_arguments, result_type, language_name,
				    volatility, parallel_mode, strict_input, security_definer,
				    source_hash) as (
				  values
				    ('saved_place_library_normalize_v1', 'text', 'text', 'sql',
				      'i', 's', true, false, 'c8854eea247b70910993505c29590f35'),
				    ('source_context_snapshots_library_search_terms_insert_v1', '',
				      'trigger', 'plpgsql', 'v', 'u', false, true,
				      '73491c59a3c86d91991758fa7df6d7c1'),
				    ('source_place_contexts_library_search_terms_insert_v1', '',
				      'trigger', 'plpgsql', 'v', 'u', false, true,
				      '1b945c570638adbb1d8b904363e5020e'),
				    ('place_enrichment_summary_items_library_search_terms_insert_v1', '',
				      'trigger', 'plpgsql', 'v', 'u', false, true,
				      'aa34dba201829fe73f21134cf44f77de')
				), actual(
				    routine_name, identity_arguments, result_type, language_name,
				    volatility, parallel_mode, strict_input, security_definer,
				    source_hash) as (
				  select routine_entry.proname,
				    pg_catalog.pg_get_function_identity_arguments(routine_entry.oid),
				    pg_catalog.pg_get_function_result(routine_entry.oid),
				    language_entry.lanname, routine_entry.provolatile::text,
				    routine_entry.proparallel::text, routine_entry.proisstrict,
				    routine_entry.prosecdef,
				    pg_catalog.md5(pg_catalog.pg_get_functiondef(routine_entry.oid))
				  from catalog_settings
				  cross join pg_catalog.pg_proc routine_entry
				  join pg_catalog.pg_namespace namespace_entry
				    on namespace_entry.oid = routine_entry.pronamespace
				  join pg_catalog.pg_roles owner_entry
				    on owner_entry.oid = routine_entry.proowner
				  join pg_catalog.pg_language language_entry
				    on language_entry.oid = routine_entry.prolang
				  where namespace_entry.nspname = 'pinpop'
				    and routine_entry.proname in (
				      'saved_place_library_normalize_v1',
				      'source_context_snapshots_library_search_terms_insert_v1',
				      'source_place_contexts_library_search_terms_insert_v1',
				      'place_enrichment_summary_items_library_search_terms_insert_v1')
				    and routine_entry.prokind = 'f'
				    and routine_entry.proconfig = array['search_path=pg_catalog']::text[]
				    and owner_entry.rolname = :migrator
				), difference as (
				  (select * from actual except all select * from expected)
				  union all
				  (select * from expected except all select * from actual)
				  union all
				  select '', '', '', '', '', '', false, false, ''
				  where (select count(*)
				    from pg_catalog.pg_proc routine_entry
				    join pg_catalog.pg_namespace namespace_entry
				      on namespace_entry.oid = routine_entry.pronamespace
				    where namespace_entry.nspname = 'pinpop'
				      and routine_entry.proname in (
				        'saved_place_library_normalize_v1',
				        'source_context_snapshots_library_search_terms_insert_v1',
				        'source_place_contexts_library_search_terms_insert_v1',
				        'place_enrichment_summary_items_library_search_terms_insert_v1')) <> 4
				)
				select count(*) from difference
				""");
	}

	private boolean triggers() {
		return zero("""
				with expected(
				    table_name, trigger_name, routine_name, enabled_mode, trigger_type) as (
				  values
				    ('source_context_snapshots',
				      'source_context_snapshots_library_search_terms_insert',
				      'source_context_snapshots_library_search_terms_insert_v1', 'O', 5),
				    ('source_place_contexts',
				      'source_place_contexts_library_search_terms_insert',
				      'source_place_contexts_library_search_terms_insert_v1', 'O', 5),
				    ('place_enrichment_summary_items',
				      'place_enrichment_summary_items_library_search_terms_insert',
				      'place_enrichment_summary_items_library_search_terms_insert_v1', 'O', 5)
				), actual(
				    table_name, trigger_name, routine_name, enabled_mode, trigger_type) as (
				  select relation_entry.relname, trigger_entry.tgname, routine_entry.proname,
				    trigger_entry.tgenabled::text, trigger_entry.tgtype::integer
				  from pg_catalog.pg_trigger trigger_entry
				  join pg_catalog.pg_class relation_entry
				    on relation_entry.oid = trigger_entry.tgrelid
				  join pg_catalog.pg_namespace namespace_entry
				    on namespace_entry.oid = relation_entry.relnamespace
				  join pg_catalog.pg_proc routine_entry
				    on routine_entry.oid = trigger_entry.tgfoid
				  where namespace_entry.nspname = 'pinpop'
				    and relation_entry.relname in (
				      'source_context_snapshots',
				      'source_place_contexts',
				      'place_enrichment_summary_items')
				    and not trigger_entry.tgisinternal
				), difference as (
				  (select * from actual except all select * from expected)
				  union all
				  (select * from expected except all select * from actual)
				)
				select count(*) from difference
				""");
	}

	private boolean indexes() {
		return zero("""
				with catalog_settings as materialized (
				  select pg_catalog.set_config('search_path', 'pg_catalog', true)
				), expected(
				    table_name, index_name, attribute_name, expression_hash) as (
				  values
				    ('source_context_search_terms',
				      'source_context_search_terms_normalized_trgm_idx',
				      'normalized_term', ''),
				    ('place_enrichment_summary_search_terms',
				      'place_enrichment_summary_search_terms_normalized_trgm_idx',
				      'normalized_term', ''),
				    ('provider_place_snapshots',
				      'provider_place_snapshots_library_place_name_trgm_idx',
				      '', 'cc33b514a2f51fca16d3e8ad82eb60b4')
				), actual(
				    table_name, index_name, attribute_name, expression_hash) as (
				  select table_entry.relname, index_class.relname,
				    coalesce(attribute_entry.attname, ''),
				    coalesce(pg_catalog.md5(pg_catalog.pg_get_expr(
				      index_entry.indexprs, index_entry.indrelid, true)), '')
				  from catalog_settings
				  cross join pg_catalog.pg_index index_entry
				  join pg_catalog.pg_class index_class
				    on index_class.oid = index_entry.indexrelid
				  join pg_catalog.pg_namespace namespace_entry
				    on namespace_entry.oid = index_class.relnamespace
				  join pg_catalog.pg_class table_entry
				    on table_entry.oid = index_entry.indrelid
				  join pg_catalog.pg_am access_method
				    on access_method.oid = index_class.relam
				  join pg_catalog.pg_opclass operator_class
				    on operator_class.oid = index_entry.indclass[0]
				  join pg_catalog.pg_namespace operator_namespace
				    on operator_namespace.oid = operator_class.opcnamespace
				  left join pg_catalog.pg_attribute attribute_entry
				    on attribute_entry.attrelid = table_entry.oid
				    and attribute_entry.attnum = index_entry.indkey[0]
				  join pg_catalog.pg_collation collation_entry
				    on collation_entry.oid = index_entry.indcollation[0]
				  where namespace_entry.nspname = 'pinpop'
				    and index_class.relname in (
				      'source_context_search_terms_normalized_trgm_idx',
				      'place_enrichment_summary_search_terms_normalized_trgm_idx',
				      'provider_place_snapshots_library_place_name_trgm_idx')
				    and access_method.amname = 'gin'
				    and operator_namespace.nspname = 'public'
				    and operator_class.opcname = 'gin_trgm_ops'
				    and collation_entry.collname = 'C'
				    and not index_entry.indisunique
				    and index_entry.indisvalid
				    and index_entry.indisready
				    and index_entry.indislive
				    and index_entry.indnkeyatts = 1
				    and index_entry.indnatts = 1
				    and index_entry.indpred is null
				), difference as (
				  (select * from actual except all select * from expected)
				  union all
				  (select * from expected except all select * from actual)
				)
				select count(*) from difference
				""");
	}

	private boolean privileges() {
		return zero("""
				with table_name(name) as (
				  values ('source_context_search_terms'),
				    ('place_enrichment_summary_search_terms')
				), privilege_name(name) as (
				  values ('SELECT'), ('INSERT'), ('UPDATE'), ('DELETE'), ('TRUNCATE'),
				    ('REFERENCES'), ('TRIGGER'), ('MAINTAIN')
				), expected_table(table_name, privilege_name) as (
				  select name, 'SELECT' from table_name
				), actual_table(table_name, privilege_name) as (
				  select table_name.name, privilege_name.name
				  from table_name cross join privilege_name
				  where pg_catalog.has_table_privilege(:runtime,
				    pg_catalog.to_regclass('pinpop.' || table_name.name), privilege_name.name)
				), library_table as (
				  select relation_entry.oid, relation_entry.relname,
				    relation_entry.relowner, relation_entry.relacl
				  from pg_catalog.pg_class relation_entry
				  join pg_catalog.pg_namespace namespace_entry
				    on namespace_entry.oid = relation_entry.relnamespace
				  where namespace_entry.nspname = 'pinpop'
				    and relation_entry.relname in (
				      'source_context_search_terms',
				      'place_enrichment_summary_search_terms')
				), unexpected_table_acl as (
				  select library_table.relname, acl.privilege_type
				  from library_table
				  cross join lateral pg_catalog.aclexplode(coalesce(
				    library_table.relacl,
				    pg_catalog.acldefault('r', library_table.relowner))) acl
				  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = :runtime
				  where acl.grantee in (0, runtime_role.oid)
				    and (acl.grantee = 0
				      or acl.privilege_type <> 'SELECT'
				      or acl.is_grantable)
				), unexpected_column_acl as (
				  select library_table.relname, attribute_entry.attname
				  from library_table
				  join pg_catalog.pg_attribute attribute_entry
				    on attribute_entry.attrelid = library_table.oid
				  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = :runtime
				  cross join lateral pg_catalog.aclexplode(attribute_entry.attacl) acl
				  where attribute_entry.attnum > 0
				    and not attribute_entry.attisdropped
				    and acl.grantee in (0, runtime_role.oid)
				), library_routine as (
				  select routine_entry.oid, routine_entry.proname
				  from pg_catalog.pg_proc routine_entry
				  join pg_catalog.pg_namespace namespace_entry
				    on namespace_entry.oid = routine_entry.pronamespace
				  where namespace_entry.nspname = 'pinpop'
				    and routine_entry.proname in (
				      'saved_place_library_normalize_v1',
				      'source_context_snapshots_library_search_terms_insert_v1',
				      'source_place_contexts_library_search_terms_insert_v1',
				      'place_enrichment_summary_items_library_search_terms_insert_v1')
				), extension_routine as (
				  select routine_entry.oid, routine_entry.proacl, routine_entry.proowner
				  from pg_catalog.pg_depend dependency_entry
				  join pg_catalog.pg_extension extension_entry
				    on extension_entry.oid = dependency_entry.refobjid
				  join pg_catalog.pg_namespace extension_namespace
				    on extension_namespace.oid = extension_entry.extnamespace
				  join pg_catalog.pg_proc routine_entry
				    on routine_entry.oid = dependency_entry.objid
				  join pg_catalog.pg_namespace routine_namespace
				    on routine_namespace.oid = routine_entry.pronamespace
				  where dependency_entry.classid = 'pg_catalog.pg_proc'::regclass
				    and dependency_entry.refclassid = 'pg_catalog.pg_extension'::regclass
				    and dependency_entry.deptype = 'e'
				    and extension_entry.extname = 'pg_trgm' and extension_entry.extversion = '1.6'
				    and extension_namespace.nspname = 'public' and routine_namespace.nspname = 'public'
				    and pg_catalog.pg_get_userbyid(extension_entry.extowner) in (:migrator, 'rdsadmin')
				    and exists (select 1 from public.flyway_schema_history where version = '8' and success)
				), extension_acl as (
				  select extension_routine.oid, extension_routine.proowner, acl.*
				  from extension_routine
				  cross join lateral pg_catalog.aclexplode(coalesce(
				    extension_routine.proacl, pg_catalog.acldefault('f', extension_routine.proowner))) acl
				), unexpected_public_execute as (
				  select library_routine.oid
				  from library_routine
				  cross join lateral pg_catalog.aclexplode(coalesce(
				    (select routine_entry.proacl from pg_catalog.pg_proc routine_entry
				      where routine_entry.oid = library_routine.oid),
				    pg_catalog.acldefault('f',
				      (select routine_entry.proowner from pg_catalog.pg_proc routine_entry
				        where routine_entry.oid = library_routine.oid)))) acl
				  where acl.grantee = 0 and acl.privilege_type = 'EXECUTE'
				), difference as (
				  (select * from actual_table except all select * from expected_table)
				  union all
				  (select * from expected_table except all select * from actual_table)
				  union all
				  select 'routine', proname from library_routine
				  where (proname = 'saved_place_library_normalize_v1') <>
				    pg_catalog.has_function_privilege(:runtime, oid, 'EXECUTE')
				  union all
				  select 'public-routine', oid::text from unexpected_public_execute
				  union all
				  select 'table-acl', relname || '|' || privilege_type
				  from unexpected_table_acl
				  union all
				  select 'column-acl', relname || '|' || attname
				  from unexpected_column_acl
				  union all
				  select 'routine-grant-option', library_routine.proname
				  from library_routine
				  join pg_catalog.pg_proc routine_entry
				    on routine_entry.oid = library_routine.oid
				  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = :runtime
				  cross join lateral pg_catalog.aclexplode(coalesce(
				    routine_entry.proacl,
				    pg_catalog.acldefault('f', routine_entry.proowner))) acl
				  where acl.grantee = runtime_role.oid and acl.is_grantable
				  union all
				  select 'extension-acl', oid::text from extension_acl
				  where grantee = (select oid from pg_catalog.pg_roles where rolname = :runtime)
				    or (grantee = 0 and (privilege_type <> 'EXECUTE' or is_grantable or grantor <> proowner))
				  union all
				  select 'extension-runtime', extension_routine.oid::text
				  from extension_routine
				  where pg_catalog.has_function_privilege(:runtime, extension_routine.oid, 'EXECUTE')
				    <> exists (select 1 from extension_acl where oid = extension_routine.oid
				      and grantee = 0 and privilege_type = 'EXECUTE'
				      and not is_grantable and grantor = proowner)
				  union all
				  select 'role-membership', ''
				  from pg_catalog.pg_auth_members membership
				  join pg_catalog.pg_roles runtime_role
				    on runtime_role.oid in (membership.member, membership.roleid)
				  where runtime_role.rolname = :runtime
				    and not (membership.roleid = runtime_role.oid
				      and (select member_role.rolname from pg_catalog.pg_roles member_role
				        where member_role.oid = membership.member) = :migrator
				      and membership.admin_option
				      and not membership.inherit_option
				      and not membership.set_option)
				  union all
				  select 'schema-create', ''
				  where pg_catalog.has_schema_privilege(:runtime, 'pinpop', 'CREATE')
				    or pg_catalog.has_schema_privilege(:runtime, 'public', 'CREATE')
				  union all
				  select 'object-owner', ''
				  where exists (select 1 from pg_catalog.pg_roles runtime_role
				    where runtime_role.rolname = :runtime and (
				      exists (select 1 from pg_catalog.pg_class relation_entry
				        where relation_entry.relowner = runtime_role.oid)
				      or exists (select 1 from pg_catalog.pg_proc routine_entry
				        where routine_entry.proowner = runtime_role.oid)
				      or exists (select 1 from pg_catalog.pg_extension extension_entry
				        where extension_entry.extowner = runtime_role.oid)))
				)
				select count(*) from difference
				""");
	}

	private boolean one(String sql) {
		return count(sql) == 1L;
	}

	private boolean zero(String sql) {
		return count(sql) == 0L;
	}

	private long count(String sql) {
		return this.jdbc.sql(sql)
				.param("migrator", MIGRATOR)
				.param("runtime", RUNTIME)
				.query(Long.class).single();
	}

}
