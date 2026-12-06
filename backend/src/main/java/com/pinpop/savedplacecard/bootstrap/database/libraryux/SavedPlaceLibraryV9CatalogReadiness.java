package com.pinpop.savedplacecard.bootstrap.database.libraryux;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Exact V9 state/receipt guard, including the approved V14/V15 card extensions. */
public final class SavedPlaceLibraryV9CatalogReadiness implements InitializingBean {

	private static final List<String> V9_CARD_TAIL = List.of(
			"is_favorite|boolean|1|false||", "removed_at|timestamp(6) with time zone|0|||");
	private static final List<String> V14_CARD_EXTENSION = List.of(
			"place_origin|text|1|'KAKAO'::text||", "user_confirmed_draft_id|uuid|0|||",
			"user_confirmed_name|text|0|||", "user_confirmed_address|text|0|||",
			"user_confirmed_longitude|text|0|||", "user_confirmed_latitude|text|0|||",
			"user_confirmed_note|text|0|||", "user_confirmed_at|timestamp with time zone|0|||");
	private static final String V15_CARD_EXTENSION =
			"selected_source_information_source_id|uuid|0|||";

    private static final List<String> V26_CARD_EXTENSION = List.of(
            "data_epoch|uuid|0|||", "neutral_place_id|uuid|0|||",
            "neutral_observation_id|uuid|0|||", "neutral_rights_id|uuid|0|||");
    private static final List<String> V26_REQUEST_EXTENSION = List.of(
            "data_epoch|uuid|0|||", "neutral_rights_id|uuid|0|||",
            "contract_profile|text|1|'LEGACY_V1'::text||");

	private static final Set<String> TABLES = Set.of(
			"saved_place_library_mutation_requests|p|0|0|pinpop_migrator",
			"saved_place_library_mutation_results|p|0|0|pinpop_migrator");
	private static final List<String> REQUEST_COLUMNS = List.of(
			"id|uuid|1|||", "user_id|uuid|1|||", "card_id|uuid|1|||",
			"action|text|1|||", "idempotency_key_digest|bytea|1|||",
			"request_digest|bytea|1|||", "expected_revision|bigint|1|||",
			"requested_favorite|boolean|0|||",
			"created_at|timestamp(6) with time zone|1|||");
	private static final List<String> RESULT_COLUMNS = List.of(
			"request_id|uuid|1|||", "user_id|uuid|1|||", "card_id|uuid|1|||",
			"request_action|text|1|||", "response_schema_version|text|1|||",
			"favorite_response_value|boolean|0|||",
			"removal_response_storage_state|text|0|||",
			"resulting_revision|bigint|1|||",
			"recorded_at|timestamp(6) with time zone|1|||");
	private static final Set<String> INDEXES = Set.of(
			"user_place_cards_owner_active_favorite_cursor_idx|user_place_cards|0|1|1|1|btree|3|3|1:user_id:ASC,2:last_saved_at:DESC,3:id:DESC|storage_state = 'ACTIVE'::text AND is_favorite = true",
			"saved_place_library_mutation_requests_card_owner_idx|saved_place_library_mutation_requests|0|1|1|1|btree|2|2|1:card_id:ASC,2:user_id:ASC|",
			"saved_place_library_mutation_results_card_owner_idx|saved_place_library_mutation_results|0|1|1|1|btree|2|2|1:card_id:ASC,2:user_id:ASC|");

	private final JdbcClient jdbc;

	public SavedPlaceLibraryV9CatalogReadiness(JdbcClient jdbc) {
		this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
	}

	@Override
	public void afterPropertiesSet() {
		String failure = catalogFailure();
		if (failure != null) {
			throw new IllegalStateException("saved-place library V9 catalog is not ready: " + failure);
		}
	}

	public boolean isReady() {
		return catalogFailure() == null;
	}

    /** Additive endpoint support: V9-only readiness remains valid for the existing Library. */
    public boolean supportsRecentVisits() {
        try {
            List<String> actual = columns("user_place_cards");
            int start = actual.indexOf(V14_CARD_EXTENSION.getFirst());
            return start >= 0 && actual.size() >= start + V14_CARD_EXTENSION.size()
                    && actual.subList(start, start + V14_CARD_EXTENSION.size()).equals(V14_CARD_EXTENSION);
        }
        catch (RuntimeException unavailable) { return false; }
    }

	String catalogFailure() {
		String stage = "card-columns";
		try {
			boolean neutral = neutralSchema();
            if (!cardColumns(neutral)) return "card-columns";
			stage = "receipt-tables";
			if (!tables().equals(TABLES)) return "receipt-tables";
			stage = "request-columns";
			var requestColumns = new java.util.ArrayList<>(REQUEST_COLUMNS);
            if (neutral) requestColumns.addAll(V26_REQUEST_EXTENSION);
            if (!columns("saved_place_library_mutation_requests").equals(requestColumns)) {
				return "request-columns";
			}
			stage = "result-columns";
			if (!columns("saved_place_library_mutation_results").equals(RESULT_COLUMNS)) {
				return "result-columns";
			}
			stage = "constraints";
			if (!constraints(neutral)) return "constraints";
			stage = "indexes";
			if (!indexes().equals(INDEXES)) return "indexes";
			stage = "triggers";
			return noUserTriggers() ? null : "triggers";
		}
		catch (RuntimeException unavailable) { return stage + "-unavailable"; }
	}

	private boolean cardColumns(boolean neutral) {
		List<String> actual = columns("user_place_cards");
		int favorite = actual.indexOf(V9_CARD_TAIL.getFirst());
		if (favorite < 0) return false;
		List<String> tail = actual.subList(favorite, actual.size());
		if (!neutral && tail.equals(V9_CARD_TAIL)) return true;
		var expected = new java.util.ArrayList<>(V9_CARD_TAIL);
		expected.addAll(V14_CARD_EXTENSION);
		if (!neutral && tail.equals(expected)) return true;
		expected.add(V15_CARD_EXTENSION);
        if (neutral) expected.addAll(V26_CARD_EXTENSION);
		return tail.equals(expected);
	}

    private boolean neutralSchema() {
        if (!jdbc.sql("select to_regclass('public.flyway_schema_history') is not null").query(Boolean.class).single()) return false;
        return jdbc.sql("select count(*) filter(where version='26' and success) as applied, count(*) filter(where not success) as failed from public.flyway_schema_history")
            .query((row, index) -> {
                if (row.getLong("failed") != 0 || row.getLong("applied") > 1) throw new IllegalStateException("invalid migration history");
                return row.getLong("applied") == 1;
            }).single();
    }

	private Set<String> tables() {
		return new LinkedHashSet<>(this.jdbc.sql("""
				select relation_entry.relname || '|' || relation_entry.relpersistence::text || '|' ||
				  relation_entry.relrowsecurity::int || '|' || relation_entry.relforcerowsecurity::int || '|' ||
				  owner_entry.rolname
				from pg_catalog.pg_class relation_entry
				join pg_catalog.pg_namespace namespace_entry on namespace_entry.oid = relation_entry.relnamespace
				join pg_catalog.pg_roles owner_entry on owner_entry.oid = relation_entry.relowner
				where namespace_entry.nspname = 'pinpop' and relation_entry.relkind = 'r'
				  and relation_entry.relname in ('saved_place_library_mutation_requests',
				    'saved_place_library_mutation_results')
				""").query(String.class).list());
	}

	private List<String> columns(String relation) {
		return this.jdbc.sql("""
				select attribute_entry.attname || '|' ||
				  pg_catalog.format_type(attribute_entry.atttypid, attribute_entry.atttypmod) || '|' ||
				  attribute_entry.attnotnull::int || '|' ||
				  coalesce(pg_catalog.pg_get_expr(default_entry.adbin, default_entry.adrelid, true), '') || '|' ||
				  attribute_entry.attidentity::text || '|' ||
				  attribute_entry.attgenerated::text
				from pg_catalog.pg_attribute attribute_entry
				join pg_catalog.pg_class relation_entry on relation_entry.oid = attribute_entry.attrelid
				join pg_catalog.pg_namespace namespace_entry on namespace_entry.oid = relation_entry.relnamespace
				left join pg_catalog.pg_attrdef default_entry on default_entry.adrelid = attribute_entry.attrelid
				  and default_entry.adnum = attribute_entry.attnum
				where namespace_entry.nspname = 'pinpop' and relation_entry.relname = :relation
				  and attribute_entry.attnum > 0 and not attribute_entry.attisdropped
				order by attribute_entry.attnum
				""").param("relation", relation).query(String.class).list();
	}

	private boolean constraints(boolean neutral) {
		Set<String> actual = new LinkedHashSet<>(this.jdbc.sql("""
				with catalog_settings as materialized (
				  select pg_catalog.set_config('TimeZone', 'UTC', true),
				    pg_catalog.set_config('search_path', 'pg_catalog', true)
				)
				select relation_entry.relname || '|' || constraint_entry.conname || '|' ||
				  constraint_entry.contype::text || '|' ||
				  constraint_entry.condeferrable::int || '|' ||
				  constraint_entry.condeferred::int || '|' ||
				  constraint_entry.convalidated::int || '|' ||
				  constraint_entry.conenforced::int || '|' ||
				  pg_catalog.pg_get_constraintdef(constraint_entry.oid, true)
				from catalog_settings
				cross join pg_catalog.pg_constraint constraint_entry
				join pg_catalog.pg_class relation_entry on relation_entry.oid = constraint_entry.conrelid
				join pg_catalog.pg_namespace namespace_entry on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and constraint_entry.contype <> 'n' and (
				  relation_entry.relname in ('saved_place_library_mutation_requests',
				    'saved_place_library_mutation_results')
				  or relation_entry.relname = 'user_place_cards' and constraint_entry.conname in (
				    'user_place_cards_storage_state_check', 'user_place_cards_removed_at_check'))
				order by relation_entry.relname, constraint_entry.conname
				""").query(String.class).list());
		var expected = new LinkedHashSet<>(expectedConstraints());
        if (neutral) {
            String table = "saved_place_library_mutation_requests";
            expected.add(constraint(table, table + "_neutral_shape", "c",
                "CHECK ((contract_profile = 'LEGACY_V1'::text AND num_nonnulls(data_epoch, neutral_rights_id) = 0 OR contract_profile = 'NAVER_V1'::text AND num_nonnulls(data_epoch, neutral_rights_id) = 2) IS TRUE)"));
            expected.add(constraint(table, table + "_neutral_rights_fk", "f",
                "FOREIGN KEY (neutral_rights_id, user_id, data_epoch) REFERENCES pinpop.place_observation_rights(id, owner_id, data_epoch) ON DELETE CASCADE"));
        }
        return actual.equals(expected);
	}

	private Set<String> indexes() {
		return new LinkedHashSet<>(this.jdbc.sql("""
				select index_class.relname || '|' || table_class.relname || '|' ||
				  index_entry.indisunique::int || '|' || index_entry.indisvalid::int || '|' ||
				  index_entry.indisready::int || '|' || index_entry.indislive::int || '|' ||
				  access_method.amname || '|' || index_entry.indnkeyatts::text || '|' ||
				  index_entry.indnatts::text || '|' ||
				  pg_catalog.string_agg(key_entry.ordinality::text || ':' ||
				    coalesce(attribute_entry.attname, '#EXPR#') || ':' ||
				    case when key_entry.ordinality > index_entry.indnkeyatts then 'INCLUDE'
				      when (index_entry.indoption[key_entry.ordinality - 1] & 1) = 1 then 'DESC'
				      else 'ASC' end,
				    ',' order by key_entry.ordinality) || '|' ||
				  coalesce(pg_catalog.pg_get_expr(index_entry.indpred, index_entry.indrelid, true), '')
				from pg_catalog.pg_index index_entry
				join pg_catalog.pg_class index_class on index_class.oid = index_entry.indexrelid
				join pg_catalog.pg_class table_class on table_class.oid = index_entry.indrelid
				join pg_catalog.pg_namespace namespace_entry on namespace_entry.oid = index_class.relnamespace
				join pg_catalog.pg_am access_method on access_method.oid = index_class.relam
				cross join lateral unnest(index_entry.indkey) with ordinality key_entry(attnum, ordinality)
				left join pg_catalog.pg_attribute attribute_entry on attribute_entry.attrelid = table_class.oid
				  and attribute_entry.attnum = key_entry.attnum
				where namespace_entry.nspname = 'pinpop'
				  and not exists (select 1 from pg_catalog.pg_constraint constraint_entry
				    where constraint_entry.conindid = index_entry.indexrelid)
				  and (table_class.relname in ('saved_place_library_mutation_requests',
				      'saved_place_library_mutation_results')
				    or index_class.relname = 'user_place_cards_owner_active_favorite_cursor_idx')
				group by index_class.relname, table_class.relname, index_entry.indisunique,
				  index_entry.indisvalid, index_entry.indisready, index_entry.indislive,
				  access_method.amname, index_entry.indnkeyatts, index_entry.indnatts,
				  index_entry.indpred, index_entry.indrelid
				""").query(String.class).list());
	}

	private boolean noUserTriggers() {
		return this.jdbc.sql("""
				select count(*) from pg_catalog.pg_trigger trigger_entry
				join pg_catalog.pg_class relation_entry on relation_entry.oid = trigger_entry.tgrelid
				join pg_catalog.pg_namespace namespace_entry
				  on namespace_entry.oid = relation_entry.relnamespace
				where namespace_entry.nspname = 'pinpop'
				  and relation_entry.relname in ('saved_place_library_mutation_requests',
				    'saved_place_library_mutation_results')
				  and not trigger_entry.tgisinternal
				""").query(Long.class).single() == 0L;
	}

	private static Set<String> expectedConstraints() {
		String request = "saved_place_library_mutation_requests";
		String result = "saved_place_library_mutation_results";
		return Set.of(
				constraint(request, request + "_action_check", "c",
						"CHECK (action = ANY (ARRAY['SET_FAVORITE'::text, 'REMOVE_CARD'::text]))"),
				constraint(request, request + "_card_owner_fk", "f",
						"FOREIGN KEY (card_id, user_id) REFERENCES "
								+ "pinpop.user_place_cards(id, user_id) ON DELETE CASCADE"),
				constraint(request, request + "_digest_check", "c",
						"CHECK (octet_length(idempotency_key_digest) = 32 "
								+ "AND octet_length(request_digest) = 32)"),
				constraint(request, request + "_identity_uq", "u",
						"UNIQUE (id, user_id, card_id, action)"),
				constraint(request, request + "_owner_key_uq", "u",
						"UNIQUE (user_id, idempotency_key_digest)"),
				constraint(request, request + "_pk", "p", "PRIMARY KEY (id)"),
				constraint(request, request + "_revision_check", "c",
						"CHECK (expected_revision >= 1 "
								+ "AND expected_revision <= '9007199254740991'::bigint)"),
				constraint(request, request + "_shape_check", "c",
						"CHECK (action = 'SET_FAVORITE'::text "
								+ "AND requested_favorite IS NOT NULL OR action = 'REMOVE_CARD'::text "
								+ "AND requested_favorite IS NULL)"),
				constraint(request, request + "_timestamp_check", "c",
						timestampCheck("created_at")),
				constraint(result, result + "_card_owner_fk", "f",
						"FOREIGN KEY (card_id, user_id) REFERENCES "
								+ "pinpop.user_place_cards(id, user_id) ON DELETE CASCADE"),
				constraint(result, result + "_pk", "p", "PRIMARY KEY (request_id)"),
				constraint(result, result + "_request_owner_fk", "f",
						"FOREIGN KEY (request_id, user_id, card_id, request_action) REFERENCES "
								+ "pinpop.saved_place_library_mutation_requests"
								+ "(id, user_id, card_id, action) ON DELETE CASCADE"),
				constraint(result, result + "_revision_check", "c",
						"CHECK (resulting_revision >= 1 "
								+ "AND resulting_revision <= '9007199254740991'::bigint)"),
				constraint(result, result + "_shape_check", "c", resultShapeCheck()),
				constraint(result, result + "_timestamp_check", "c",
						timestampCheck("recorded_at")),
				constraint("user_place_cards", "user_place_cards_removed_at_check", "c",
						"CHECK (removed_at IS NULL OR isfinite(removed_at) "
								+ "AND removed_at >= '1970-01-01 00:00:00+00'::timestamp with time zone "
								+ "AND removed_at <= "
								+ "'9999-12-31 23:59:59.999999+00'::timestamp with time zone)"),
				constraint("user_place_cards", "user_place_cards_storage_state_check", "c",
						"CHECK (storage_state = 'ACTIVE'::text AND removed_at IS NULL "
								+ "OR storage_state = 'REMOVED'::text AND removed_at IS NOT NULL "
								+ "AND is_favorite = false)"));
	}

	private static String constraint(
			String relation, String name, String type, String definition) {
		return relation + "|" + name + "|" + type + "|0|0|1|1|" + definition;
	}

	private static String timestampCheck(String column) {
		return "CHECK (isfinite(" + column + ") AND " + column
				+ " >= '1970-01-01 00:00:00+00'::timestamp with time zone AND " + column
				+ " <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone)";
	}

	private static String resultShapeCheck() {
		return "CHECK (request_action = 'SET_FAVORITE'::text AND response_schema_version = "
				+ "'pinpop-saved-place-library-favorite.v1'::text "
				+ "AND favorite_response_value IS NOT NULL "
				+ "AND removal_response_storage_state IS NULL OR request_action = "
				+ "'REMOVE_CARD'::text AND response_schema_version = "
				+ "'pinpop-saved-place-library-removal.v1'::text "
				+ "AND favorite_response_value IS NULL "
				+ "AND removal_response_storage_state = 'REMOVED'::text)";
	}
}
