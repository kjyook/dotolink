package com.pinpop.savedplacecard.bootstrap.database.visitv1;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Exact V3 owner-card prerequisite and V7 catalog verifier for capability-on startup. */
public final class SavedPlaceVisitCatalogReadiness {

	private static final Map<String, List<String>> COLUMNS = columns();

	private static final Set<String> V3_PREREQUISITES = Set.of(
			"c|0|0|1|1|CHECK (storage_state = 'ACTIVE'::text)",
			"u|0|0|1|1|UNIQUE (id, user_id)");

	private static final Set<String> V9_PREREQUISITES = Set.of(
			"c|0|0|1|1|CHECK (storage_state = 'ACTIVE'::text AND removed_at IS NULL OR storage_state = 'REMOVED'::text AND removed_at IS NOT NULL AND is_favorite = false)",
			"c|0|0|1|1|CHECK (removed_at IS NULL OR isfinite(removed_at) AND removed_at >= '1970-01-01 00:00:00+00'::timestamp with time zone AND removed_at <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone)",
			"u|0|0|1|1|UNIQUE (id, user_id)");

	private static final Set<String> CONSTRAINTS = Set.of(
			"user_place_visit_mutation_requests|c|0|0|1|1|CHECK (action = ANY (ARRAY['UPSERT_PLAN'::text, 'CANCEL_PLAN'::text, 'MARK_VISITED'::text]))",
			"user_place_visit_mutation_requests|c|0|0|1|1|CHECK (isfinite(created_at) AND created_at >= '1970-01-01 00:00:00+00'::timestamp with time zone AND created_at <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone)",
			"user_place_visit_mutation_requests|c|0|0|1|1|CHECK (octet_length(idempotency_key_digest) = 32 AND octet_length(request_digest) = 32)",
			"user_place_visit_mutation_requests|f|0|0|1|1|FOREIGN KEY (card_id, user_id) REFERENCES pinpop.user_place_cards(id, user_id) ON DELETE CASCADE",
			"user_place_visit_mutation_requests|p|0|0|1|1|PRIMARY KEY (id)",
			"user_place_visit_mutation_requests|u|0|0|1|1|UNIQUE (id, user_id, card_id, action)",
			"user_place_visit_mutation_requests|u|0|0|1|1|UNIQUE (user_id, idempotency_key_digest)",
			"user_place_visit_mutation_results|c|0|0|1|1|CHECK (isfinite(created_at) AND created_at >= '1970-01-01 00:00:00+00'::timestamp with time zone AND created_at <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone AND (last_visited_at IS NULL OR isfinite(last_visited_at) AND last_visited_at >= '1970-01-01 00:00:00+00'::timestamp with time zone AND last_visited_at <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone))",
			"user_place_visit_mutation_results|c|0|0|1|1|CHECK (planned_for_date IS NULL OR isfinite(planned_for_date) AND planned_for_date >= '1970-01-01'::date AND planned_for_date <= '9999-12-31'::date)",
			"user_place_visit_mutation_results|c|0|0|1|1|CHECK (request_action = 'UPSERT_PLAN'::text AND result_kind = 'PLAN_SAVED'::text AND response_schema_version = 'pinpop-saved-place-visit-plan.v1'::text AND plan_id IS NOT NULL AND plan_status IS NOT NULL AND plan_status = 'SCHEDULED'::text AND planned_for_date IS NOT NULL AND plan_revision IS NOT NULL AND plan_revision >= 1 AND plan_revision <= '9007199254740991'::bigint AND num_nonnulls(visit_record_id, visit_count, last_visited_at, execution_status, completed_plan_id, completed_plan_revision) = 0 OR request_action = 'CANCEL_PLAN'::text AND result_kind = 'PLAN_CANCELLED'::text AND response_schema_version = 'pinpop-saved-place-visit-plan.v1'::text AND plan_id IS NOT NULL AND plan_status IS NOT NULL AND plan_status = 'CANCELLED'::text AND planned_for_date IS NOT NULL AND plan_revision IS NOT NULL AND plan_revision >= 2 AND plan_revision <= '9007199254740991'::bigint AND num_nonnulls(visit_record_id, visit_count, last_visited_at, execution_status, completed_plan_id, completed_plan_revision) = 0 OR request_action = 'MARK_VISITED'::text AND result_kind = 'VISIT_RECORDED'::text AND response_schema_version = 'pinpop-saved-place-visit-record.v1'::text AND num_nonnulls(plan_id, plan_status, planned_for_date, plan_revision) = 0 AND visit_record_id IS NOT NULL AND visit_count IS NOT NULL AND visit_count >= 1 AND visit_count <= '9007199254740991'::bigint AND last_visited_at IS NOT NULL AND execution_status IS NOT NULL AND execution_status = 'VISITED'::text AND (completed_plan_id IS NULL AND completed_plan_revision IS NULL OR completed_plan_id IS NOT NULL AND completed_plan_revision IS NOT NULL AND completed_plan_revision >= 2 AND completed_plan_revision <= '9007199254740991'::bigint))",
			"user_place_visit_mutation_results|f|0|0|1|1|FOREIGN KEY (card_id, user_id) REFERENCES pinpop.user_place_cards(id, user_id) ON DELETE CASCADE",
			"user_place_visit_mutation_results|f|0|0|1|1|FOREIGN KEY (request_id, user_id, card_id, request_action) REFERENCES pinpop.user_place_visit_mutation_requests(id, user_id, card_id, action) ON DELETE CASCADE",
			"user_place_visit_mutation_results|f|1|1|1|1|FOREIGN KEY (completed_plan_id, user_id, card_id) REFERENCES pinpop.user_place_visit_plans(id, user_id, card_id) DEFERRABLE INITIALLY DEFERRED",
			"user_place_visit_mutation_results|f|1|1|1|1|FOREIGN KEY (plan_id, user_id, card_id) REFERENCES pinpop.user_place_visit_plans(id, user_id, card_id) DEFERRABLE INITIALLY DEFERRED",
			"user_place_visit_mutation_results|f|1|1|1|1|FOREIGN KEY (visit_record_id, user_id, card_id, request_id) REFERENCES pinpop.user_place_visit_records(id, user_id, card_id, mutation_request_id) DEFERRABLE INITIALLY DEFERRED",
			"user_place_visit_mutation_results|p|0|0|1|1|PRIMARY KEY (request_id)",
			"user_place_visit_plans|c|0|0|1|1|CHECK (isfinite(created_at) AND isfinite(updated_at) AND created_at >= '1970-01-01 00:00:00+00'::timestamp with time zone AND updated_at >= created_at AND created_at <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone AND updated_at <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone)",
			"user_place_visit_plans|c|0|0|1|1|CHECK (isfinite(planned_for_date) AND planned_for_date >= '1970-01-01'::date AND planned_for_date <= '9999-12-31'::date)",
			"user_place_visit_plans|c|0|0|1|1|CHECK (revision >= 1 AND revision <= '9007199254740991'::bigint AND (status = 'SCHEDULED'::text OR revision >= 2))",
			"user_place_visit_plans|c|0|0|1|1|CHECK (status = ANY (ARRAY['SCHEDULED'::text, 'COMPLETED'::text, 'CANCELLED'::text]))",
			"user_place_visit_plans|f|0|0|1|1|FOREIGN KEY (card_id, user_id) REFERENCES pinpop.user_place_cards(id, user_id) ON DELETE CASCADE",
			"user_place_visit_plans|p|0|0|1|1|PRIMARY KEY (id)",
			"user_place_visit_plans|u|0|0|1|1|UNIQUE (id, user_id, card_id)",
			"user_place_visit_records|c|0|0|1|1|CHECK (completion_method = 'USER_CONFIRMED'::text)",
			"user_place_visit_records|c|0|0|1|1|CHECK (mutation_action = 'MARK_VISITED'::text)",
			"user_place_visit_records|c|0|0|1|1|CHECK (visited_at = created_at AND isfinite(visited_at) AND visited_at >= '1970-01-01 00:00:00+00'::timestamp with time zone AND visited_at <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone)",
			"user_place_visit_records|f|0|0|1|1|FOREIGN KEY (card_id, user_id) REFERENCES pinpop.user_place_cards(id, user_id) ON DELETE CASCADE",
			"user_place_visit_records|f|1|1|1|1|FOREIGN KEY (mutation_request_id, user_id, card_id, mutation_action) REFERENCES pinpop.user_place_visit_mutation_requests(id, user_id, card_id, action) DEFERRABLE INITIALLY DEFERRED",
			"user_place_visit_records|p|0|0|1|1|PRIMARY KEY (id)",
			"user_place_visit_records|u|0|0|1|1|UNIQUE (id, user_id, card_id, mutation_request_id)",
			"user_place_visit_records|u|0|0|1|1|UNIQUE (mutation_request_id)");

	private static final Set<String> INDEXES = Set.of(
			"user_place_visit_mutation_requests_owner_card_idx|user_place_visit_mutation_requests|0|1|1|1|user_id:ASC,card_id:ASC,created_at:DESC,id:DESC|",
			"user_place_visit_mutation_results_completed_plan_fk_idx|user_place_visit_mutation_results|0|1|1|1|completed_plan_id:ASC,user_id:ASC,card_id:ASC|completed_plan_id IS NOT NULL",
			"user_place_visit_mutation_results_owner_card_idx|user_place_visit_mutation_results|0|1|1|1|user_id:ASC,card_id:ASC,request_id:ASC|",
			"user_place_visit_mutation_results_plan_fk_idx|user_place_visit_mutation_results|0|1|1|1|plan_id:ASC,user_id:ASC,card_id:ASC|plan_id IS NOT NULL",
			"user_place_visit_mutation_results_visit_record_fk_idx|user_place_visit_mutation_results|0|1|1|1|visit_record_id:ASC,user_id:ASC,card_id:ASC,request_id:ASC|visit_record_id IS NOT NULL",
			"user_place_visit_plans_one_scheduled_idx|user_place_visit_plans|1|1|1|1|user_id:ASC,card_id:ASC|status = 'SCHEDULED'::text",
			"user_place_visit_plans_owner_card_history_idx|user_place_visit_plans|0|1|1|1|user_id:ASC,card_id:ASC,created_at:DESC,id:DESC|",
			"user_place_visit_plans_owner_week_idx|user_place_visit_plans|0|1|1|1|user_id:ASC,planned_for_date:ASC,card_id:ASC,id:ASC|status = 'SCHEDULED'::text",
			"user_place_visit_records_owner_card_recent_idx|user_place_visit_records|0|1|1|1|user_id:ASC,card_id:ASC,visited_at:DESC,id:DESC|");

	private final JdbcClient jdbc;

	public SavedPlaceVisitCatalogReadiness(JdbcClient jdbc) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
	}

	/** Returns false on any missing, additional, invalid or non-enforced visit catalog object. */
	public boolean isReady() {
		try {
            boolean neutral = successfulVersion("26");
			for (Map.Entry<String, List<String>> relation : COLUMNS.entrySet()) {
				var expected = new java.util.ArrayList<>(relation.getValue());
                if (neutral && relation.getKey().equals("user_place_visit_mutation_requests")) expected.addAll(List.of(
                    "data_epoch|uuid|0|", "neutral_rights_id|uuid|0|", "contract_profile|text|1|'LEGACY_V1'::text"));
                if (!columnSignatures(relation.getKey()).equals(expected.stream().map(value -> value + "||").toList())) {
					return false;
				}
			}
			List<String> actualConstraints = constraintSignatures();
			Set<String> expectedConstraints = new LinkedHashSet<>(CONSTRAINTS);
            if (neutral) {
                expectedConstraints.add("user_place_visit_mutation_requests|c|0|0|1|1|CHECK ((contract_profile = 'LEGACY_V1'::text AND num_nonnulls(data_epoch, neutral_rights_id) = 0 OR contract_profile = 'NAVER_V1'::text AND num_nonnulls(data_epoch, neutral_rights_id) = 2) IS TRUE)");
                expectedConstraints.add("user_place_visit_mutation_requests|f|0|0|1|1|FOREIGN KEY (neutral_rights_id, user_id, data_epoch) REFERENCES pinpop.place_observation_rights(id, owner_id, data_epoch) ON DELETE CASCADE");
            }
            if (successfulVersion("19")) {
                expectedConstraints.remove("user_place_visit_records|c|0|0|1|1|CHECK (completion_method = 'USER_CONFIRMED'::text)");
                expectedConstraints.add("user_place_visit_records|c|0|0|1|1|CHECK (completion_method = ANY (ARRAY['USER_CONFIRMED'::text, 'LOCATION'::text]))");
                expectedConstraints.add("user_place_visit_records|u|0|0|1|1|UNIQUE (id, user_id, card_id)");
            }
			Set<String> prerequisites = successfulVersion("9")
					? V9_PREREQUISITES : V3_PREREQUISITES;
			return v3Prerequisites().containsAll(prerequisites)
					&& exactOwnerKeyConstraint()
					&& actualConstraints.size() == expectedConstraints.size()
					&& new LinkedHashSet<>(actualConstraints).equals(expectedConstraints)
					&& indexSignatures().equals(INDEXES);
		}
		catch (RuntimeException unavailable) {
			return false;
		}
	}

	private boolean successfulVersion(String version) {
		boolean historyAvailable = this.jdbc.sql(
				"select to_regclass('public.flyway_schema_history') is not null")
				.query(Boolean.class).single();
		if (!historyAvailable) return false;
		return this.jdbc.sql("""
				select count(*) filter (where version = :version and success) as successful,
				       count(*) filter (where not success) as retained_failures
				from public.flyway_schema_history
				""").param("version", version).query((rows, number) -> {
					if (rows.getLong("retained_failures") != 0 || rows.getLong("successful") > 1) {
						throw new IllegalStateException("retained failed migration");
					}
					return rows.getLong("successful") > 0;
				}).single();
	}

	private List<String> columnSignatures(String relation) {
		return this.jdbc.sql("""
				select attribute_entry.attname || '|' ||
				  pg_catalog.format_type(attribute_entry.atttypid, attribute_entry.atttypmod)
				  || '|' || attribute_entry.attnotnull::int || '|' ||
				  coalesce(pg_catalog.pg_get_expr(
				    default_entry.adbin, default_entry.adrelid, true), '') || '|' ||
				  attribute_entry.attidentity::text || '|' || attribute_entry.attgenerated::text
				from pg_catalog.pg_attribute attribute_entry
				join pg_catalog.pg_class relation_entry
				  on relation_entry.oid = attribute_entry.attrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				left join pg_catalog.pg_attrdef default_entry
				  on default_entry.adrelid = attribute_entry.attrelid
				  and default_entry.adnum = attribute_entry.attnum
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relkind = 'r'
				  and relation_entry.relname = :relation
				  and attribute_entry.attnum > 0
				  and not attribute_entry.attisdropped
				order by attribute_entry.attnum
				""").param("relation", relation).query(String.class).list();
	}

	private Set<String> v3Prerequisites() {
		return new LinkedHashSet<>(this.jdbc.sql("""
				with catalog_settings as materialized (
                  select pg_catalog.set_config('TimeZone','UTC',true), pg_catalog.set_config('search_path','pg_catalog',true)
                )
				select constraint_entry.contype::text || '|' ||
				  constraint_entry.condeferrable::int || '|' ||
				  constraint_entry.condeferred::int || '|' ||
				  constraint_entry.convalidated::int || '|' ||
				  constraint_entry.conenforced::int || '|' ||
				  pg_catalog.pg_get_constraintdef(constraint_entry.oid, true)
				from catalog_settings cross join pg_catalog.pg_constraint constraint_entry
				join pg_catalog.pg_class relation_entry
				  on relation_entry.oid = constraint_entry.conrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname = 'user_place_cards'
				  and constraint_entry.contype in ('c', 'u')
				""").query(String.class).list());
	}

	private boolean exactOwnerKeyConstraint() {
		return this.jdbc.sql("""
				select count(*)
				from pg_catalog.pg_constraint constraint_entry
				join pg_catalog.pg_class relation_entry
				  on relation_entry.oid = constraint_entry.conrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname = 'user_place_visit_mutation_requests'
				  and constraint_entry.conname =
				    'user_place_visit_mutation_requests_owner_key_uq'
				  and constraint_entry.contype = 'u'
				  and constraint_entry.convalidated
				  and constraint_entry.conenforced
				  and pg_catalog.pg_get_constraintdef(constraint_entry.oid, true) =
				    'UNIQUE (user_id, idempotency_key_digest)'
				""").query(Long.class).single() == 1L;
	}

	private List<String> constraintSignatures() {
		return this.jdbc.sql("""
				with catalog_settings as materialized (
				  select pg_catalog.set_config('TimeZone', 'UTC', true),
				    pg_catalog.set_config('search_path', 'pg_catalog', true)
				)
				select relation_entry.relname || '|' || constraint_entry.contype::text || '|' ||
				  constraint_entry.condeferrable::int || '|' ||
				  constraint_entry.condeferred::int || '|' ||
				  constraint_entry.convalidated::int || '|' ||
				  constraint_entry.conenforced::int || '|' ||
				  pg_catalog.pg_get_constraintdef(constraint_entry.oid, true)
				from catalog_settings
				cross join pg_catalog.pg_constraint constraint_entry
				join pg_catalog.pg_class relation_entry
				  on relation_entry.oid = constraint_entry.conrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname = any (:relations)
				  and constraint_entry.contype <> 'n'
				order by relation_entry.relname, constraint_entry.contype,
				  pg_catalog.pg_get_constraintdef(constraint_entry.oid, true)
				""").param("relations", COLUMNS.keySet().toArray(String[]::new))
				.query(String.class).list();
	}

	private Set<String> indexSignatures() {
		return new LinkedHashSet<>(this.jdbc.sql("""
				select index_class.relname || '|' || table_class.relname || '|' ||
				  index_entry.indisunique::int || '|' || index_entry.indisvalid::int || '|' ||
				  index_entry.indisready::int || '|' || index_entry.indislive::int || '|' ||
				  pg_catalog.string_agg(coalesce(attribute_entry.attname, '<expression>') || ':' ||
				    case when (index_entry.indoption[key_entry.ordinality - 1] & 1) = 1
				      then 'DESC' else 'ASC' end, ',' order by key_entry.ordinality) || '|' ||
				  coalesce(pg_catalog.pg_get_expr(
				    index_entry.indpred, index_entry.indrelid, true), '')
				from pg_catalog.pg_index index_entry
				join pg_catalog.pg_class index_class
				  on index_class.oid = index_entry.indexrelid
				join pg_catalog.pg_class table_class
				  on table_class.oid = index_entry.indrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = index_class.relnamespace
				cross join lateral unnest(index_entry.indkey)
				  with ordinality as key_entry(attnum, ordinality)
				left join pg_catalog.pg_attribute attribute_entry
				  on attribute_entry.attrelid = table_class.oid
				  and attribute_entry.attnum = key_entry.attnum
				where namespace_entry.nspname = 'pinpop'
				  and table_class.relname = any (:relations)
				  and not exists (
				    select 1 from pg_catalog.pg_constraint constraint_entry
				    where constraint_entry.conindid = index_entry.indexrelid)
				group by index_class.relname, table_class.relname, index_entry.indisunique,
				  index_entry.indisvalid, index_entry.indisready, index_entry.indislive,
				  index_entry.indpred, index_entry.indrelid
				order by index_class.relname
				""").param("relations", COLUMNS.keySet().toArray(String[]::new))
				.query(String.class).list());
	}

	private static Map<String, List<String>> columns() {
		Map<String, List<String>> expected = new LinkedHashMap<>();
		expected.put("user_place_visit_mutation_requests", List.of(
				"id|uuid|1|", "user_id|uuid|1|", "card_id|uuid|1|",
				"action|text|1|", "idempotency_key_digest|bytea|1|",
				"request_digest|bytea|1|", "created_at|timestamp(6) with time zone|1|"));
		expected.put("user_place_visit_plans", List.of(
				"id|uuid|1|", "user_id|uuid|1|", "card_id|uuid|1|",
				"status|text|1|", "planned_for_date|date|1|", "revision|bigint|1|",
				"created_at|timestamp(6) with time zone|1|",
				"updated_at|timestamp(6) with time zone|1|"));
		expected.put("user_place_visit_records", List.of(
				"id|uuid|1|", "user_id|uuid|1|", "card_id|uuid|1|",
				"visited_at|timestamp(6) with time zone|1|", "completion_method|text|1|",
				"mutation_request_id|uuid|1|", "mutation_action|text|1|",
				"created_at|timestamp(6) with time zone|1|"));
		expected.put("user_place_visit_mutation_results", List.of(
				"request_id|uuid|1|", "user_id|uuid|1|", "card_id|uuid|1|",
				"request_action|text|1|", "response_schema_version|text|1|",
				"result_kind|text|1|", "plan_id|uuid|0|", "plan_status|text|0|",
				"planned_for_date|date|0|", "plan_revision|bigint|0|",
				"visit_record_id|uuid|0|", "visit_count|bigint|0|",
				"last_visited_at|timestamp(6) with time zone|0|",
				"execution_status|text|0|", "completed_plan_id|uuid|0|",
				"completed_plan_revision|bigint|0|",
				"created_at|timestamp(6) with time zone|1|"));
		return Map.copyOf(expected);
	}

}
