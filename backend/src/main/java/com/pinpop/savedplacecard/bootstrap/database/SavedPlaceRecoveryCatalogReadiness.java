package com.pinpop.savedplacecard.bootstrap.database;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Exact legacy or V26-compatible catalog and runtime grants. History alone never enables a writer. */
public final class SavedPlaceRecoveryCatalogReadiness {
    private static final Set<String> PRIVATE_CONSTRAINTS = Set.of(
            com.pinpop.savedplacecard.infrastructure.persistence.ManualSourceContextCatalog.LEGACY_ANNOTATION,
            "pinpop.user_place_card_sources|user_place_card_sources_card_owner_origin_fk|f|0|0|1|FOREIGN KEY (card_id, user_id, place_origin) REFERENCES pinpop.user_place_cards(id, user_id, place_origin) ON DELETE CASCADE",
            "pinpop.user_place_card_sources|user_place_card_sources_card_owner_unconditional_fk|f|0|0|1|FOREIGN KEY (card_id, user_id) REFERENCES pinpop.user_place_cards(id, user_id) ON DELETE CASCADE",
            "pinpop.user_place_card_sources|user_place_card_sources_origin_check|c|0|0|1|CHECK ((place_origin = 'KAKAO'::text AND provider_place_fk IS NOT NULL AND provider_snapshot_id IS NOT NULL OR place_origin = 'USER_CONFIRMED'::text AND provider_place_fk IS NULL AND provider_snapshot_id IS NULL AND source_context_snapshot_id IS NULL AND source_place_context_id IS NULL AND ai_annotation = '{\"origin\": \"USER_CONFIRMED\", \"schemaVersion\": \"saved-place-card-source-annotation.v3\"}'::jsonb) IS TRUE)",
            "pinpop.user_place_cards|user_place_cards_id_owner_origin_unique|u|0|0|1|UNIQUE (id, user_id, place_origin)",
            "pinpop.user_place_cards|user_place_cards_origin_check|c|0|0|1|CHECK ((place_origin = 'KAKAO'::text AND provider_place_fk IS NOT NULL AND num_nonnulls(user_confirmed_draft_id, user_confirmed_name, user_confirmed_address, user_confirmed_longitude, user_confirmed_latitude, user_confirmed_note, user_confirmed_at) = 0 OR place_origin = 'USER_CONFIRMED'::text AND provider_place_fk IS NULL AND num_nonnulls(user_confirmed_draft_id, user_confirmed_name, user_confirmed_address, user_confirmed_longitude, user_confirmed_latitude, user_confirmed_at) = 6 AND user_confirmed_draft_id::text ~ '^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$'::text AND octet_length(user_confirmed_name) >= 1 AND octet_length(user_confirmed_name) <= 1024 AND octet_length(user_confirmed_address) >= 1 AND octet_length(user_confirmed_address) <= 1024 AND user_confirmed_name !~ '^[[:space:]]*$'::text AND user_confirmed_address !~ '^[[:space:]]*$'::text AND user_confirmed_name !~ '[\u0001-\u001f\u007f-\u009f]'::text AND user_confirmed_address !~ '[\u0001-\u001f\u007f-\u009f]'::text AND (user_confirmed_note IS NULL OR octet_length(user_confirmed_note) >= 1 AND octet_length(user_confirmed_note) <= 4096 AND user_confirmed_note !~ '^[[:space:]]*$'::text AND replace(user_confirmed_note, chr(10), ''::text) !~ '[\u0001-\u001f\u007f-\u009f]'::text) AND CASE WHEN user_confirmed_longitude ~ '^-?(0|[1-9][0-9]{0,2})\\.[0-9]{15}$'::text THEN user_confirmed_longitude::numeric >= '-180'::integer::numeric AND user_confirmed_longitude::numeric <= 180::numeric AND user_confirmed_longitude <> '-0.000000000000000'::text ELSE false END AND CASE WHEN user_confirmed_latitude ~ '^-?(0|[1-9][0-9]{0,2})\\.[0-9]{15}$'::text THEN user_confirmed_latitude::numeric >= '-90'::integer::numeric AND user_confirmed_latitude::numeric <= 90::numeric AND user_confirmed_latitude <> '-0.000000000000000'::text ELSE false END AND user_confirmed_at = saved_at) IS TRUE)",
            "pinpop.user_place_cards|user_place_cards_owner_draft_unique|u|0|0|1|UNIQUE (user_id, user_confirmed_draft_id)");
    private static final Set<String> CHOICE_CONSTRAINTS = Set.of(
            "pinpop.user_place_cards|user_place_cards_selected_information_origin_check|c|0|0|1|CHECK (place_origin = 'KAKAO'::text OR selected_source_information_source_id IS NULL)",
            "pinpop.user_place_cards|user_place_cards_selected_information_source_fk|f|1|1|1|FOREIGN KEY (id, selected_source_information_source_id) REFERENCES pinpop.user_place_card_sources(card_id, source_id) DEFERRABLE INITIALLY DEFERRED");
    // Frozen V26 definitions also checked by PlaceIdentitySchemaRequirement and runtime provisioning.
    private static final Map<String, String> V26_CONSTRAINTS = Map.of(
            "user_place_card_sources_annotation_check", "pinpop.user_place_card_sources|user_place_card_sources_annotation_check|c|0|0|1|sha256:93d549103df0e3b9eb6d7e42d09d263c3367ae70fcd8162261f9680eb43039cd",
            "user_place_card_sources_origin_check", "pinpop.user_place_card_sources|user_place_card_sources_origin_check|c|0|0|1|sha256:ccd088b11845b8a11b03748453d4ee4e1627d910f845549aeecb5548079b5893",
            "user_place_cards_origin_check", "pinpop.user_place_cards|user_place_cards_origin_check|c|0|0|1|sha256:15d58ddafb7b34ebcb104324b9f5445481c65decaf46c5b196754b75161ff2b8",
            "user_place_cards_selected_information_origin_check", "pinpop.user_place_cards|user_place_cards_selected_information_origin_check|c|0|0|1|sha256:83174cca27a01f474509a76d70fd4120ff2d8b76753a6e0346ce7e0c13cd71d7");
    private static final Set<String> NEUTRAL_COLUMNS = Set.of(
            "data_epoch|uuid|0|", "neutral_place_id|uuid|0|", "neutral_observation_id|uuid|0|", "neutral_rights_id|uuid|0|");
    private final JdbcClient jdbc;
    public SavedPlaceRecoveryCatalogReadiness(JdbcClient jdbc) { this.jdbc = jdbc; }
    public boolean privateReady() { return ready(false); }
    public boolean selectionReady() { return ready(true); }
    private boolean ready(boolean selection) {
        try {
            if (!jdbc.sql("select exists(select 1 from public.flyway_schema_history where version=:version and success) and not exists(select 1 from public.flyway_schema_history where not success)")
                    .param("version", selection ? "15" : "14").query(Boolean.class).single()) return false;
            boolean neutral = jdbc.sql("select count(*) filter(where version='26' and success)=1 from public.flyway_schema_history").query(Boolean.class).single();
            var expected = new LinkedHashSet<>(PRIVATE_CONSTRAINTS);
            if (!neutral && com.pinpop.savedplacecard.infrastructure.persistence.ManualSourceContextCatalog.applied(jdbc)) {
                expected.remove(com.pinpop.savedplacecard.infrastructure.persistence.ManualSourceContextCatalog.LEGACY_ANNOTATION);
                expected.add(com.pinpop.savedplacecard.infrastructure.persistence.ManualSourceContextCatalog.MATCHED_ANNOTATION);
            }
            if (selection) expected.addAll(CHOICE_CONSTRAINTS);
            if (neutral) expected = expected.stream()
                    .map(value -> V26_CONSTRAINTS.getOrDefault(value.split("\\|", 3)[1], value))
                    .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
            var names = expected.stream().map(value -> value.split("\\|", 3)[1]).toList();
            var actual = jdbc.sql("""
                with settings as materialized (select pg_catalog.set_config('search_path','pg_catalog',true), pg_catalog.set_config('TimeZone','UTC',true))
                select n.nspname || '.' || r.relname || '|' || c.conname || '|' || c.contype::text || '|' || c.condeferrable::int || '|' || c.condeferred::int || '|' || c.convalidated::int || '|' ||
                    case when :neutral and c.conname in (:neutralNames) then 'sha256:' || encode(sha256(convert_to(pg_get_constraintdef(c.oid, true),'UTF8')),'hex')
                    when c.contype='f' then replace(pg_get_constraintdef(c.oid, true),
                        'REFERENCES ' || c.confrelid::regclass::text, 'REFERENCES ' || fn.nspname || '.' || fr.relname)
                    else pg_get_constraintdef(c.oid, true) end
                from settings cross join pg_constraint c join pg_class r on r.oid=c.conrelid join pg_namespace n on n.oid=r.relnamespace
                    left join pg_class fr on fr.oid=c.confrelid left join pg_namespace fn on fn.oid=fr.relnamespace
                where c.conrelid in ('pinpop.user_place_cards'::regclass,'pinpop.user_place_card_sources'::regclass)
                    and c.conname in (:names) and c.conenforced
                """).param("names", names).param("neutral", neutral).param("neutralNames", V26_CONSTRAINTS.keySet())
                    .query(String.class).list().stream().map(value -> value.replaceAll("[ \t\r\n]+", " ")).toList();
            if (actual.size() != expected.size() || !new LinkedHashSet<>(actual).equals(expected)) return false;
            var cardColumns = Set.of("place_origin|text|1|'KAKAO'::text", "user_confirmed_draft_id|uuid|0|", "user_confirmed_name|text|0|",
                "user_confirmed_address|text|0|", "user_confirmed_longitude|text|0|", "user_confirmed_latitude|text|0|", "user_confirmed_note|text|0|",
                "user_confirmed_at|timestamp with time zone|0|", "provider_place_fk|uuid|0|");
            if (!columns("user_place_cards", cardColumns)) return false;
            if (!columns("user_place_card_sources", Set.of("place_origin|text|1|'KAKAO'::text", "provider_place_fk|uuid|0|", "provider_snapshot_id|uuid|0|"))) return false;
            if (neutral && (!columns("user_place_cards", NEUTRAL_COLUMNS) || !columns("user_place_card_sources", NEUTRAL_COLUMNS))) return false;
            if (selection && !columns("user_place_cards", Set.of("selected_source_information_source_id|uuid|0|"))) return false;
            boolean hasPointer = jdbc.sql("select exists(select 1 from pg_attribute where attrelid='pinpop.user_place_cards'::regclass and attname='selected_source_information_source_id' and not attisdropped)").query(Boolean.class).single();
            var allowedUpdates = new LinkedHashSet<>(List.of("storage_state","is_favorite","removed_at","last_saved_at","updated_at","revision"));
            if (hasPointer) allowedUpdates.add("selected_source_information_source_id");
            if (neutral) allowedUpdates.addAll(List.of("neutral_observation_id", "neutral_rights_id"));
            var updates = jdbc.sql("""
                select attname from pg_attribute where attrelid='pinpop.user_place_cards'::regclass and attnum>0 and not attisdropped
                    and has_column_privilege(current_user,attrelid,attnum,'UPDATE')
                """).query(String.class).list();
            if (!new LinkedHashSet<>(updates).equals(allowedUpdates)) return false;
            for (String table : List.of("pinpop.user_sources","pinpop.user_place_card_sources","pinpop.source_context_snapshots","pinpop.source_place_contexts")) {
                if (!jdbc.sql("select has_table_privilege(current_user,:table,'SELECT') and not has_table_privilege(current_user,:table,'UPDATE') and not has_table_privilege(current_user,:table,'DELETE') and not has_table_privilege(current_user,:table,'TRUNCATE')")
                        .param("table", table).query(Boolean.class).single()) return false;
                if (jdbc.sql("select exists(select 1 from pg_attribute where attrelid=to_regclass(:table) and attnum>0 and not attisdropped and has_column_privilege(current_user,attrelid,attnum,'UPDATE'))")
                        .param("table", table).query(Boolean.class).single()) return false;
            }
            return !jdbc.sql("select has_schema_privilege(current_user,'pinpop','CREATE')").query(Boolean.class).single();
        } catch (RuntimeException unavailable) { return false; }
    }
    private boolean columns(String table, Set<String> expected) {
        var names = expected.stream().map(value -> value.split("\\|", 2)[0]).toList();
        var values = jdbc.sql("""
            select a.attname || '|' || format_type(a.atttypid,a.atttypmod) || '|' || a.attnotnull::int || '|' || coalesce(pg_get_expr(d.adbin,d.adrelid,true),'')
            from pg_attribute a left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
            where a.attrelid=to_regclass(:table) and a.attname in (:names) and not a.attisdropped
            """).param("table", "pinpop."+table).param("names", names).query(String.class).list();
        return values.size() == expected.size() && new LinkedHashSet<>(values).equals(expected);
    }
}
