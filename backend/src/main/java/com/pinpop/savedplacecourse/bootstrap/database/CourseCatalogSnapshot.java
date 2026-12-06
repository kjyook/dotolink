package com.pinpop.savedplacecourse.bootstrap.database;

import java.util.List;
import java.util.Map;

/** Closed PostgreSQL 18 V17 catalog, read from disposable V1 through V17 migrations. */
final class CourseCatalogSnapshot {
    private CourseCatalogSnapshot() { }
    static final List<String> COLUMNS = List.of(
        "user_place_course_request_results|request_id|uuid|1|0",
        "user_place_course_request_results|user_id|uuid|1|0",
        "user_place_course_request_results|action|text|1|0",
        "user_place_course_request_results|schema_version|text|1|0",
        "user_place_course_request_results|result_kind|text|1|0",
        "user_place_course_request_results|http_status|integer|1|0",
        "user_place_course_request_results|course_id|uuid|1|0",
        "user_place_course_request_results|schedule_id|uuid|0|0",
        "user_place_course_request_results|revision|bigint|0|0",
        "user_place_course_request_results|deleted_schedule_count|bigint|0|0",
        "user_place_course_request_results|recorded_at|timestamp(6) with time zone|1|0",
        "user_place_course_requests|id|uuid|1|0",
        "user_place_course_requests|user_id|uuid|1|0",
        "user_place_course_requests|action|text|1|0",
        "user_place_course_requests|target_id|uuid|0|0",
        "user_place_course_requests|expected_revision|bigint|0|0",
        "user_place_course_requests|expected_linked_schedule_count|bigint|0|0",
        "user_place_course_requests|key_digest|bytea|1|0",
        "user_place_course_requests|request_digest|bytea|1|0",
        "user_place_course_requests|created_at|timestamp(6) with time zone|1|0",
        "user_place_course_schedules|id|uuid|1|0",
        "user_place_course_schedules|user_id|uuid|1|0",
        "user_place_course_schedules|course_id|uuid|1|0",
        "user_place_course_schedules|planned_for_date|date|1|0",
        "user_place_course_schedules|start_time|time(0) without time zone|0|0",
        "user_place_course_schedules|revision|bigint|1|0",
        "user_place_course_schedules|created_at|timestamp(6) with time zone|1|0",
        "user_place_course_schedules|updated_at|timestamp(6) with time zone|1|0",
        "user_place_course_stops|course_id|uuid|1|0",
        "user_place_course_stops|user_id|uuid|1|0",
        "user_place_course_stops|card_id|uuid|1|0",
        "user_place_course_stops|ordinal|integer|1|0",
        "user_place_courses|id|uuid|1|0",
        "user_place_courses|user_id|uuid|1|0",
        "user_place_courses|name|text|1|0",
        "user_place_courses|revision|bigint|1|0",
        "user_place_courses|created_at|timestamp(6) with time zone|1|0",
        "user_place_courses|updated_at|timestamp(6) with time zone|1|0");
    static final List<String> CONSTRAINTS = List.of(
        "user_place_course_request_results|user_place_course_request_results_pkey|p|0|0|1|1|PRIMARY KEY (request_id)",
        "user_place_course_request_results|user_place_course_request_results_request_owner_fk|f|0|0|1|1|FOREIGN KEY (request_id, user_id, action) REFERENCES pinpop.user_place_course_requests(id, user_id, action) ON DELETE CASCADE",
        "user_place_course_request_results|user_place_course_request_results_schema_check|c|0|0|1|1|CHECK (schema_version = 'pinpop-saved-place-course-mutation.v1'::text)",
        "user_place_course_request_results|user_place_course_request_results_shape_check|c|0|0|1|1|CHECK (action = 'CREATE_COURSE'::text AND result_kind = 'COURSE_SAVED'::text AND http_status = 201 AND revision IS NOT NULL AND revision = 1 AND schedule_id IS NULL AND deleted_schedule_count IS NULL OR action = 'UPDATE_COURSE'::text AND result_kind = 'COURSE_SAVED'::text AND http_status = 200 AND revision IS NOT NULL AND revision >= 1 AND revision <= '9007199254740991'::bigint AND schedule_id IS NULL AND deleted_schedule_count IS NULL OR action = 'DELETE_COURSE'::text AND result_kind = 'COURSE_DELETED'::text AND http_status = 200 AND revision IS NULL AND schedule_id IS NULL AND deleted_schedule_count IS NOT NULL AND deleted_schedule_count >= 0 AND deleted_schedule_count <= '9007199254740991'::bigint OR action = 'CREATE_SCHEDULE'::text AND result_kind = 'SCHEDULE_SAVED'::text AND http_status = 201 AND schedule_id IS NOT NULL AND revision IS NOT NULL AND revision = 1 AND deleted_schedule_count IS NULL OR action = 'UPDATE_SCHEDULE'::text AND result_kind = 'SCHEDULE_SAVED'::text AND http_status = 200 AND schedule_id IS NOT NULL AND revision IS NOT NULL AND revision >= 1 AND revision <= '9007199254740991'::bigint AND deleted_schedule_count IS NULL OR action = 'DELETE_SCHEDULE'::text AND result_kind = 'SCHEDULE_DELETED'::text AND http_status = 200 AND schedule_id IS NOT NULL AND revision IS NULL AND deleted_schedule_count IS NULL)",
        "user_place_course_request_results|user_place_course_request_results_timestamp_check|c|0|0|1|1|CHECK (isfinite(recorded_at) AND recorded_at >= '0001-01-01 00:00:00+00'::timestamp with time zone AND recorded_at <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone)",
        "user_place_course_requests|user_place_course_requests_digest_check|c|0|0|1|1|CHECK (octet_length(key_digest) = 32 AND octet_length(request_digest) = 32)",
        "user_place_course_requests|user_place_course_requests_identity_uq|u|0|0|1|1|UNIQUE (id, user_id, action)",
        "user_place_course_requests|user_place_course_requests_owner_key_uq|u|0|0|1|1|UNIQUE (user_id, key_digest)",
        "user_place_course_requests|user_place_course_requests_pkey|p|0|0|1|1|PRIMARY KEY (id)",
        "user_place_course_requests|user_place_course_requests_shape_check|c|0|0|1|1|CHECK (action = 'CREATE_COURSE'::text AND target_id IS NULL AND expected_revision IS NULL AND expected_linked_schedule_count IS NULL OR (action = ANY (ARRAY['CREATE_SCHEDULE'::text, 'UPDATE_COURSE'::text, 'UPDATE_SCHEDULE'::text, 'DELETE_SCHEDULE'::text])) AND target_id IS NOT NULL AND expected_revision IS NOT NULL AND expected_revision >= 1 AND expected_revision <= '9007199254740991'::bigint AND expected_linked_schedule_count IS NULL OR action = 'DELETE_COURSE'::text AND target_id IS NOT NULL AND expected_revision IS NOT NULL AND expected_revision >= 1 AND expected_revision <= '9007199254740991'::bigint AND expected_linked_schedule_count IS NOT NULL AND expected_linked_schedule_count >= 0 AND expected_linked_schedule_count <= '9007199254740991'::bigint)",
        "user_place_course_requests|user_place_course_requests_timestamp_check|c|0|0|1|1|CHECK (isfinite(created_at) AND created_at >= '0001-01-01 00:00:00+00'::timestamp with time zone AND created_at <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone)",
        "user_place_course_requests|user_place_course_requests_user_id_fkey|f|0|0|1|1|FOREIGN KEY (user_id) REFERENCES pinpop.auth_users(id) ON DELETE CASCADE",
        "user_place_course_schedules|user_place_course_schedules_course_owner_fk|f|0|0|1|1|FOREIGN KEY (course_id, user_id) REFERENCES pinpop.user_place_courses(id, user_id) ON DELETE CASCADE",
        "user_place_course_schedules|user_place_course_schedules_date_check|c|0|0|1|1|CHECK (isfinite(planned_for_date) AND planned_for_date >= '0001-01-01'::date AND planned_for_date <= '9999-12-31'::date)",
        "user_place_course_schedules|user_place_course_schedules_owner_uq|u|0|0|1|1|UNIQUE (id, user_id)",
        "user_place_course_schedules|user_place_course_schedules_pkey|p|0|0|1|1|PRIMARY KEY (id)",
        "user_place_course_schedules|user_place_course_schedules_revision_check|c|0|0|1|1|CHECK (revision >= 1 AND revision <= '9007199254740991'::bigint)",
        "user_place_course_schedules|user_place_course_schedules_time_check|c|0|0|1|1|CHECK (start_time IS NULL OR start_time < '24:00:00'::time without time zone AND EXTRACT(second FROM start_time) = 0::numeric)",
        "user_place_course_schedules|user_place_course_schedules_timestamp_check|c|0|0|1|1|CHECK (isfinite(created_at) AND isfinite(updated_at) AND updated_at >= created_at AND created_at >= '0001-01-01 00:00:00+00'::timestamp with time zone AND updated_at <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone)",
        "user_place_course_schedules|user_place_course_schedules_user_id_fkey|f|0|0|1|1|FOREIGN KEY (user_id) REFERENCES pinpop.auth_users(id) ON DELETE CASCADE",
        "user_place_course_stops|user_place_course_stops_card_owner_fk|f|1|1|1|1|FOREIGN KEY (card_id, user_id) REFERENCES pinpop.user_place_cards(id, user_id) DEFERRABLE INITIALLY DEFERRED",
        "user_place_course_stops|user_place_course_stops_card_uq|u|0|0|1|1|UNIQUE (course_id, card_id)",
        "user_place_course_stops|user_place_course_stops_course_owner_fk|f|0|0|1|1|FOREIGN KEY (course_id, user_id) REFERENCES pinpop.user_place_courses(id, user_id) ON DELETE CASCADE",
        "user_place_course_stops|user_place_course_stops_ordinal_check|c|0|0|1|1|CHECK (ordinal >= 0 AND ordinal <= 9)",
        "user_place_course_stops|user_place_course_stops_pk|p|0|0|1|1|PRIMARY KEY (course_id, ordinal)",
        "user_place_courses|user_place_courses_name_check|c|0|0|1|1|CHECK (char_length(name) >= 1 AND char_length(name) <= 80 AND octet_length(name) <= 320 AND name !~ '^[[:space:]]*$'::text AND name !~ '[\u0001-\u001f\u007f]'::text)",
        "user_place_courses|user_place_courses_owner_uq|u|0|0|1|1|UNIQUE (id, user_id)",
        "user_place_courses|user_place_courses_pkey|p|0|0|1|1|PRIMARY KEY (id)",
        "user_place_courses|user_place_courses_revision_check|c|0|0|1|1|CHECK (revision >= 1 AND revision <= '9007199254740991'::bigint)",
        "user_place_courses|user_place_courses_timestamp_check|c|0|0|1|1|CHECK (isfinite(created_at) AND isfinite(updated_at) AND updated_at >= created_at AND created_at >= '0001-01-01 00:00:00+00'::timestamp with time zone AND updated_at <= '9999-12-31 23:59:59.999999+00'::timestamp with time zone)",
        "user_place_courses|user_place_courses_user_id_fkey|f|0|0|1|1|FOREIGN KEY (user_id) REFERENCES pinpop.auth_users(id) ON DELETE CASCADE");
    static final List<String> INDEXES = List.of(
        "user_place_course_request_results|user_place_course_request_results_pkey|1|1|CREATE UNIQUE INDEX user_place_course_request_results_pkey ON pinpop.user_place_course_request_results USING btree (request_id)",
        "user_place_course_requests|user_place_course_requests_identity_uq|1|1|CREATE UNIQUE INDEX user_place_course_requests_identity_uq ON pinpop.user_place_course_requests USING btree (id, user_id, action)",
        "user_place_course_requests|user_place_course_requests_owner_key_uq|1|1|CREATE UNIQUE INDEX user_place_course_requests_owner_key_uq ON pinpop.user_place_course_requests USING btree (user_id, key_digest)",
        "user_place_course_requests|user_place_course_requests_pkey|1|1|CREATE UNIQUE INDEX user_place_course_requests_pkey ON pinpop.user_place_course_requests USING btree (id)",
        "user_place_course_schedules|user_place_course_schedules_course_owner_idx|1|1|CREATE INDEX user_place_course_schedules_course_owner_idx ON pinpop.user_place_course_schedules USING btree (course_id, user_id)",
        "user_place_course_schedules|user_place_course_schedules_owner_date_idx|1|1|CREATE INDEX user_place_course_schedules_owner_date_idx ON pinpop.user_place_course_schedules USING btree (user_id, planned_for_date, start_time, id)",
        "user_place_course_schedules|user_place_course_schedules_owner_uq|1|1|CREATE UNIQUE INDEX user_place_course_schedules_owner_uq ON pinpop.user_place_course_schedules USING btree (id, user_id)",
        "user_place_course_schedules|user_place_course_schedules_pkey|1|1|CREATE UNIQUE INDEX user_place_course_schedules_pkey ON pinpop.user_place_course_schedules USING btree (id)",
        "user_place_course_stops|user_place_course_stops_card_owner_idx|1|1|CREATE INDEX user_place_course_stops_card_owner_idx ON pinpop.user_place_course_stops USING btree (card_id, user_id)",
        "user_place_course_stops|user_place_course_stops_card_uq|1|1|CREATE UNIQUE INDEX user_place_course_stops_card_uq ON pinpop.user_place_course_stops USING btree (course_id, card_id)",
        "user_place_course_stops|user_place_course_stops_pk|1|1|CREATE UNIQUE INDEX user_place_course_stops_pk ON pinpop.user_place_course_stops USING btree (course_id, ordinal)",
        "user_place_courses|user_place_courses_owner_updated_idx|1|1|CREATE INDEX user_place_courses_owner_updated_idx ON pinpop.user_place_courses USING btree (user_id, updated_at DESC, id DESC)",
        "user_place_courses|user_place_courses_owner_uq|1|1|CREATE UNIQUE INDEX user_place_courses_owner_uq ON pinpop.user_place_courses USING btree (id, user_id)",
        "user_place_courses|user_place_courses_pkey|1|1|CREATE UNIQUE INDEX user_place_courses_pkey ON pinpop.user_place_courses USING btree (id)");
    static final Map<String,String> SEOUL_CHECK_HASHES = Map.ofEntries(
        Map.entry("user_place_course_request_results_schema_check","2c7a41d48680c0433f3054d54c20d0c81461a6abc6439793039efa276102e429"),
        Map.entry("user_place_course_request_results_shape_check","453f48411341df13db16294507ced4cdc074c887c2421970e29ac7f9d4dd832c"),
        Map.entry("user_place_course_request_results_timestamp_check","cb3e4d23e56bcde93f70e03fe4b26671f5159ff0391481678fd71bb3e45c66a7"),
        Map.entry("user_place_course_requests_digest_check","d24be6bb894c32bca3493b2220f80adcea01ff84083a6f7e7ea4d6720c147b4c"),
        Map.entry("user_place_course_requests_shape_check","0eb0e6b32dbd4bb5274c3fbef2c0697514c27e4519fccc9d2567d149bcdb6eaa"),
        Map.entry("user_place_course_requests_timestamp_check","23039b1edf26a5388977a0d207e9578f03af80bfd41250498341a7b061b1071a"),
        Map.entry("user_place_course_schedules_date_check","07e02ca3fa5f04c327e2c1781d33c9a5cd8f6bdd500fa048dc04ae576a56d5d5"),
        Map.entry("user_place_course_schedules_revision_check","c51d276050ac5014ff88ccf09dfeb4dab6623b3f4e9a50c55f48f2bc2bccbceb"),
        Map.entry("user_place_course_schedules_time_check","cffed19acb9df4c4fcbd3c8f3a691146e755b3bdbbdf4cdeaa56ef9782743e7c"),
        Map.entry("user_place_course_schedules_timestamp_check","1ae3dae827fcb885cbd817d8cdbc7c355e7695be6d1c624b85836d2d5ab26718"),
        Map.entry("user_place_course_stops_ordinal_check","14690842cbe73645da72e9d433315871c7101c0554d14d420625576c9e3184d2"),
        Map.entry("user_place_courses_name_check","ab043a0fd2b941aa98da7525acc613cf37b091a5cbb7c2282e1ea66f36783eed"),
        Map.entry("user_place_courses_revision_check","c51d276050ac5014ff88ccf09dfeb4dab6623b3f4e9a50c55f48f2bc2bccbceb"),
        Map.entry("user_place_courses_timestamp_check","1ae3dae827fcb885cbd817d8cdbc7c355e7695be6d1c624b85836d2d5ab26718"));
    static final List<String> DAY_CONSTRAINTS = List.of(
        "user_place_course_request_results|user_place_course_request_results_schema_check|c|0|0|1|1|sha256:53c31660ffaf95f99dd780a1d0cd5d85f1ca4ae3cc202ffd1552e3192318add5",
        "user_place_course_request_results|user_place_course_request_results_shape_check|c|0|0|1|1|sha256:9c724dfb327c5070bb0e5107b4e83513c14f657df84c2458021d9888d2da1e34",
        "user_place_course_requests|user_place_course_requests_shape_check|c|0|0|1|1|sha256:3245d01c32f1f761c005236b4a5405f4d4dca94100c8098d258481816caeb144",
        "user_place_course_schedules|user_place_course_schedules_timetable_check|c|0|0|1|1|sha256:09f88b36fb8057d60b9a32b442444377ed42d0dadb7d813eda269a36505a8f8f",
        "user_place_courses|user_place_courses_usage_kind_check|c|0|0|1|1|sha256:8289539f71fad81e8ae444b87be232ffe042d022760dc01fc76ba68744030d3e");
    /** Additive course-only successor; the original V17 lists above remain frozen. */
    static List<String> columns(int version) {
        if(version<26)return COLUMNS;
        var result=new java.util.ArrayList<String>();
        for(String column:COLUMNS){result.add(column);if(column.equals("user_place_course_requests|created_at|timestamp(6) with time zone|1|0"))result.addAll(List.of(
            "user_place_course_requests|data_epoch|uuid|0|0",
            "user_place_course_requests|neutral_rights_id|uuid|0|0",
            "user_place_course_requests|contract_profile|text|1|1"));}
        if(version>=54){
            result.add(result.indexOf("user_place_course_schedules|updated_at|timestamp(6) with time zone|1|0")+1,"user_place_course_schedules|timetable|jsonb|0|0");
            result.add("user_place_courses|usage_kind|text|1|1");
        }
        return List.copyOf(result);
    }
    static List<String> constraints(int version) {
        if(version<26)return CONSTRAINTS;
        var result=new java.util.ArrayList<>(CONSTRAINTS);
        result.add("user_place_course_requests|user_place_course_requests_neutral_rights_fk|f|0|0|1|1|sha256:8cfdf8a83af8e4c46835c2dfe615a5b20e6f12cbc4c2149c208028f79f91ebb8");
        result.add("user_place_course_requests|user_place_course_requests_neutral_shape|c|0|0|1|1|sha256:"+(version>=29?"12fd2451958ef2e87242c07148e8f24355db5efcc369bf1e824a1aa4acb106c1":"bbd8470bcaeb1333c45b8d14574010451c4f19218f6dff0b7bac463a9a04a799"));
        if(version>=54){
            var names=DAY_CONSTRAINTS.stream().map(row->row.split("\\|",3)[1]).toList();
            result.removeIf(row->names.contains(row.split("\\|",3)[1]));result.addAll(DAY_CONSTRAINTS);
        }
        result.sort(String::compareTo);return List.copyOf(result);
    }
    static List<String> indexes(int version) {
        if(version<54)return INDEXES;
        var result=new java.util.ArrayList<>(INDEXES);
        result.add("user_place_course_schedules|user_place_course_schedules_day_course_uq|1|1|CREATE UNIQUE INDEX user_place_course_schedules_day_course_uq ON pinpop.user_place_course_schedules USING btree (course_id) WHERE (timetable IS NOT NULL)");
        result.sort(String::compareTo);return List.copyOf(result);
    }

}
