package com.pinpop.savedplacecard.bootstrap.database.visitv2;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Separate V19 write readiness; existing read/replay readiness remains independent. */
public final class MapPlaceVisitCatalogReadiness {
    private static final List<String> COLUMNS = List.of("user_id|uuid|1|", "place_kind|text|1|", "place_key|uuid|1|", "visit_day|date|1|",
        "card_id|uuid|1|", "visit_id|uuid|1|", "provider_place_fk|uuid|0|", "created_at|timestamp(6) with time zone|1|");
    private static final Set<String> CONSTRAINTS = Set.of(
        "user_place_visit_daily_claims|user_place_visit_daily_claims_card_origin_fk|f|0|0|1|1|FOREIGN KEY (card_id, user_id, place_kind) REFERENCES pinpop.user_place_cards(id, user_id, place_origin) ON DELETE CASCADE",
        "user_place_visit_daily_claims|user_place_visit_daily_claims_card_place_fk|f|0|0|1|1|FOREIGN KEY (card_id, user_id, provider_place_fk) REFERENCES pinpop.user_place_cards(id, user_id, provider_place_fk) ON DELETE CASCADE",
        "user_place_visit_daily_claims|user_place_visit_daily_claims_date_check|c|0|0|1|1|CHECK (isfinite(created_at) AND visit_day = (created_at AT TIME ZONE 'Asia/Seoul'::text)::date)",
        "user_place_visit_daily_claims|user_place_visit_daily_claims_pk|p|0|0|1|1|PRIMARY KEY (user_id, place_kind, place_key, visit_day)",
        "user_place_visit_daily_claims|user_place_visit_daily_claims_place_check|c|0|0|1|1|CHECK (place_kind = 'KAKAO'::text AND provider_place_fk IS NOT NULL AND place_key = provider_place_fk OR place_kind = 'USER_CONFIRMED'::text AND provider_place_fk IS NULL AND place_key = card_id)",
        "user_place_visit_daily_claims|user_place_visit_daily_claims_user_id_fkey|f|0|0|1|1|FOREIGN KEY (user_id) REFERENCES pinpop.auth_users(id) ON DELETE CASCADE",
        "user_place_visit_daily_claims|user_place_visit_daily_claims_visit_owner_fk|f|0|0|1|1|FOREIGN KEY (visit_id, user_id, card_id) REFERENCES pinpop.user_place_visit_records(id, user_id, card_id) ON DELETE CASCADE",
        "user_place_visit_daily_claims|user_place_visit_daily_claims_visit_uq|u|0|0|1|1|UNIQUE (visit_id)",
        "user_sources|user_sources_content_type_check|c|0|0|1|1|CHECK (platform = 'INSTAGRAM'::text AND (resolved_content_type = ANY (ARRAY['POST'::text, 'REEL'::text, 'UNKNOWN'::text])) OR platform = 'KAKAO_MAP'::text AND resolved_content_type = 'PLACE'::text)",
        "user_sources|user_sources_normalized_url_check|c|0|0|1|1|CHECK (platform = 'INSTAGRAM'::text AND octet_length(normalized_url) >= 1 AND octet_length(normalized_url) <= 256 AND normalized_url !~ '^[[:space:]]*$'::text OR platform = 'KAKAO_MAP'::text AND normalized_url ~ '^https://place[.]map[.]kakao[.]com/[1-9][0-9]{0,31}$'::text)",
        "user_sources|user_sources_platform_check|c|0|0|1|1|CHECK (platform = ANY (ARRAY['INSTAGRAM'::text, 'KAKAO_MAP'::text]))",
        "user_sources|user_sources_preview_shape_check|c|0|0|1|1|CHECK (platform = 'KAKAO_MAP'::text AND num_nonnulls(preview_url, preview_observed_at, retention_class) = 0 OR platform = 'INSTAGRAM'::text AND (num_nonnulls(preview_url, preview_observed_at, retention_class) = 0 OR num_nonnulls(preview_url, preview_observed_at, retention_class) = 3 AND octet_length(preview_url) >= 1 AND octet_length(preview_url) <= 4096 AND preview_url !~ '^[[:space:]]*$'::text AND isfinite(preview_observed_at) AND preview_observed_at >= '1970-01-01 00:00:00+00'::timestamp with time zone AND date_trunc('second'::text, preview_observed_at) = preview_observed_at AND retention_class = 'PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1'::text))");
    // Frozen V26 definitions already owned by PlaceIdentitySchemaRequirement; no live expected-value generation.
    private static final Set<String> V26_CONSTRAINTS = Set.of(
        "user_place_visit_daily_claims|user_place_visit_daily_claims_card_origin_fk|f|0|0|1|1|sha256:086bb48368a6b562567940be2fb07dcbd68e9e704980c03b8625a32718859a02",
        "user_place_visit_daily_claims|user_place_visit_daily_claims_neutral_card_fk|f|0|0|1|1|sha256:abdcbb4941053d776621af0b9dc345b3952b23af494fc2d9990c827c7788e044",
        "user_place_visit_daily_claims|user_place_visit_daily_claims_neutral_reward_fk|f|0|0|1|1|sha256:23a810053bc27c0c56657acb2c1842d7bd10b7d31a100c56b508230572826c9c",
        "user_place_visit_daily_claims|user_place_visit_daily_claims_place_check|c|0|0|1|1|sha256:655160c3f6a42ba428af633f9bd1b695974e100480a7eaba8fc642196c1ac8df",
        "user_sources|user_sources_content_type_check|c|0|0|1|1|sha256:5eabc0c9c13bf679de68f877ef86da86fbe6c9860857a152afd77edee70287f9",
        "user_sources|user_sources_normalized_url_check|c|0|0|1|1|sha256:7e37221c425a3bab61349c0a7ea7a9f0bd497ee2d180d4801c85d7f663e64823",
        "user_sources|user_sources_platform_check|c|0|0|1|1|sha256:386f23e089cf104be241fe25e4d2c5ce9faef79e8fc70016c336f46c3c1d2025",
        "user_sources|user_sources_preview_shape_check|c|0|0|1|1|sha256:8ede8d376d73d07e312b7cf18cc766f8d856f48f6b9616224ba503c9b9b3839f");
    private static final Map<String, String> V55_SOURCE_CHECK_HASHES = Map.of(
        "user_sources_content_type_check", "e933a9eda798e6e0346c3632b8fd44554c3151b5c2f6b456d1328f429bc73d5d",
        "user_sources_normalized_url_check", "9259c1b4c38c5daeda8182534776015902bd9c5f5cccfa5ded918e115f2967ff",
        "user_sources_platform_check", "386f6d87ab7ff7c2c7dc2e2cff1590aaf6aed5b750123a0a7621328e21f0b4c6",
        "user_sources_preview_shape_check", "2a4cf18caab46a3e389c765caca37c46c5c8d868795be841275995d7029f2c8c");
    private static final Map<String, String> V63_SOURCE_CHECK_HASHES = Map.of(
        "user_sources_content_type_check", "db7212323898b63446a57e158d1f9bbff215abb54c175993fe667ce3d1cefb12",
        "user_sources_normalized_url_check", "431fe29379a5063a3c7b0736cffd502efba07284792f493ffc55ca8de95c5f29",
        "user_sources_platform_check", "e5225c9b20c57a6b88ed61c4e4b163ac90d6e5c70f8cc5b6cc9526622837c5e2",
        "user_sources_preview_shape_check", "9c9d52c5697910e94b4008a362f7e2d90100e6c0d464b3f7127b5897f2c811fc");
    private static final Set<String> V26_CHANGED_NAMES = V26_CONSTRAINTS.stream()
        .map(value -> value.split("\\|", 3)[1]).collect(java.util.stream.Collectors.toUnmodifiableSet());
    private final JdbcClient jdbc;
    public MapPlaceVisitCatalogReadiness(JdbcClient jdbc) { this.jdbc = java.util.Objects.requireNonNull(jdbc); }
    public boolean isReady() { return ready(true); }
    /** State reads require the compatible catalog and SELECT, independently of write ACLs. */
    public boolean isReadReady() { return ready(false); }
    private boolean ready(boolean writes) {
        try {
            if (!jdbc.sql("select to_regclass('pinpop.user_place_visit_daily_claims') is not null and to_regclass('public.flyway_schema_history') is not null").query(Boolean.class).single()) return false;
            if (!jdbc.sql("select count(*) filter(where version='19' and success)=1 and count(*) filter(where not success)=0 from public.flyway_schema_history").query(Boolean.class).single()) return false;
            boolean neutral = jdbc.sql("select count(*) filter(where version='26' and success)=1 from public.flyway_schema_history").query(Boolean.class).single();
            var expectedColumns = new java.util.ArrayList<>(COLUMNS.stream().map(value -> value + "|").toList());
            if (neutral) expectedColumns.addAll(List.of("neutral_place_id|uuid|0||", "neutral_reward_group_id|uuid|0||",
                "card_origin|text|0|\nCASE\n    WHEN (place_kind = 'NEUTRAL'::text) THEN 'NAVER'::text\n    ELSE place_kind\nEND|s"));
            var columns = jdbc.sql("""
                select a.attname||'|'||pg_catalog.format_type(a.atttypid,a.atttypmod)||'|'||a.attnotnull::int||'|'||coalesce(pg_catalog.pg_get_expr(d.adbin,d.adrelid),'')||'|'||a.attgenerated::text
                from pg_catalog.pg_attribute a left join pg_catalog.pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
                where a.attrelid='pinpop.user_place_visit_daily_claims'::regclass and a.attnum>0 and not a.attisdropped order by a.attnum
                """).query(String.class).list();
            if (!columns.equals(expectedColumns)) return false;
            var constraints = jdbc.sql("""
                with settings as materialized (select pg_catalog.set_config('search_path','pg_catalog',true),pg_catalog.set_config('TimeZone','UTC',true))
                select r.relname||'|'||c.conname||'|'||c.contype::text||'|'||c.condeferrable::int||'|'||c.condeferred::int||'|'||c.convalidated::int||'|'||c.conenforced::int||'|'||case when :neutral and c.conname in ('user_place_visit_daily_claims_card_origin_fk','user_place_visit_daily_claims_neutral_card_fk','user_place_visit_daily_claims_neutral_reward_fk','user_place_visit_daily_claims_place_check','user_sources_content_type_check','user_sources_normalized_url_check','user_sources_platform_check','user_sources_preview_shape_check') then 'sha256:'||encode(sha256(convert_to(pg_catalog.pg_get_constraintdef(c.oid,true),'UTF8')),'hex') else pg_catalog.pg_get_constraintdef(c.oid,true) end
                from settings cross join pg_catalog.pg_constraint c join pg_catalog.pg_class r on r.oid=c.conrelid
                join pg_catalog.pg_namespace n on n.oid=r.relnamespace
                where n.nspname='pinpop' and c.contype<>'n' and (r.relname='user_place_visit_daily_claims'
                    or c.conname in ('user_sources_platform_check','user_sources_content_type_check','user_sources_normalized_url_check','user_sources_preview_shape_check'))
                """).param("neutral", neutral).query(String.class).list();
            var expectedConstraints = new HashSet<>(CONSTRAINTS);
            if (neutral) {
                expectedConstraints.removeIf(value -> V26_CHANGED_NAMES.contains(value.split("\\|", 3)[1]));
                int sourceVersion = jdbc.sql("""
                        select coalesce(max(version::int), 0) from public.flyway_schema_history
                        where version in ('55','63') and success
                        """).query(Integer.class).single();
                var hashes = switch (sourceVersion) {
                    case 63 -> V63_SOURCE_CHECK_HASHES;
                    case 55 -> V55_SOURCE_CHECK_HASHES;
                    default -> Map.<String, String>of();
                };
                for (String definition : V26_CONSTRAINTS) {
                    String hash = hashes.get(definition.split("\\|", 3)[1]);
                    expectedConstraints.add(hash == null ? definition
                            : definition.substring(0, definition.lastIndexOf(':') + 1) + hash);
                }
            }
            if (constraints.size()!=expectedConstraints.size() || !new HashSet<>(constraints).equals(expectedConstraints)) return false;
            if (!jdbc.sql("""
                select count(*)=2 and bool_and(i.indisunique and i.indisvalid and i.indisready and i.indislive and i.indpred is null and i.indexprs is null)
                from pg_catalog.pg_index i where i.indrelid='pinpop.user_place_visit_daily_claims'::regclass
                """).query(Boolean.class).single()) return false;
            if (!jdbc.sql("select has_table_privilege(current_user,'pinpop.user_place_visit_daily_claims','SELECT')").query(Boolean.class).single()) return false;
            if (writes && !jdbc.sql("""
                select has_table_privilege(current_user,'pinpop.user_place_visit_daily_claims','SELECT')
                  and has_table_privilege(current_user,'pinpop.user_place_visit_daily_claims','INSERT')
                  and not has_table_privilege(current_user,'pinpop.user_place_visit_daily_claims','UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER,MAINTAIN')
                  and not has_schema_privilege(current_user,'pinpop','CREATE')
                  and not exists(select 1 from pg_attribute where attrelid='pinpop.user_place_visit_daily_claims'::regclass and attnum>0
                    and has_column_privilege(current_user,attrelid,attnum,'UPDATE,REFERENCES'))
                  and not exists(select 1 from pg_trigger where tgrelid='pinpop.user_place_visit_daily_claims'::regclass and not tgisinternal)
                """).query(Boolean.class).single()) return false;
            return new com.pinpop.savedplacecard.bootstrap.database.visitv1.SavedPlaceVisitCatalogReadiness(jdbc).isReady();
        } catch (RuntimeException unavailable) { return false; }
    }
}
