package com.pinpop.apifycapacity.infrastructure.persistence;

import java.util.HashSet;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Frozen canonical Flyway source; ADR 0006 permits only the exact RDS V8 variant. */
final class PredecessorHistory {
    private static final int RDS_V8_CHECKSUM = 2057563601;
    private static final List<Migration> EXPECTED = List.of(
            new Migration("1", "V1__initialize_pinpop_schema.sql", -801342651),
            new Migration("2", "V2__create_auth_session_lifecycle.sql", 85499588),
            new Migration("3", "V3__create_saved_place_card_persistence.sql", -801130686),
            new Migration("4", "V4__add_saved_place_card_query_indexes.sql", 882047273),
            new Migration("5", "V5__add_source_context_snapshot_cache.sql", 914507487),
            new Migration("6", "V6__add_place_enrichment_pipeline.sql", 1294806341),
            new Migration("7", "V7__add_user_place_visit_plan_and_records.sql", -592899087),
            new Migration("8", "V8__add_saved_place_library_search_terms.sql", 211821368),
            new Migration("9", "V9__add_saved_place_library_user_state.sql", 1141978046),
            new Migration("10", "V10__add_tavily_research_checkpoint_and_provenance.sql", -215035701),
            new Migration("11", "V11__create_native_async_extraction_jobs.sql", -1705296139),
            new Migration("12", "V12__add_paid_extraction_budget.sql", 2131517244),
            new Migration("13", "V13__add_place_candidate_recovery.sql", -157216788),
            new Migration("14", "V14__add_user_confirmed_saved_places.sql", 1519231503),
            new Migration("15", "V15__add_saved_place_source_information_selection.sql", 719095229),
            new Migration("16", "V16__create_my_home_customization_and_economy.sql", 569034402),
            new Migration("17", "V17__create_saved_place_courses_and_schedules.sql", 1672737559),
            new Migration("18", "V18__add_map_first_enrichment_profile.sql", 476751821),
            new Migration("19", "V19__add_map_sources_and_location_visits.sql", -1031046446),
            new Migration("20", "V20__allow_manual_source_context_links.sql", 1970496131),
            new Migration("21", "V21__add_extraction_job_progress.sql", 1091429085),
            new Migration("22", "V22__add_native_apple_auth.sql", -1418030308));
    private PredecessorHistory() { }
    static boolean valid(JdbcClient jdbc) {
        var history = jdbc.sql("select version, script, checksum, success from public.flyway_schema_history")
                .query((rs, n) -> new Installed(rs.getString(1), rs.getString(2),
                        rs.getObject(3, Integer.class), rs.getObject(4, Boolean.class))).list();
        if (history.size() != 21 && history.size() != 22) return false;
        var seen = new HashSet<String>();
        for (var row : history) {
            if (!Boolean.TRUE.equals(row.success()) || row.checksum() == null || !seen.add(row.version())) return false;
            var expected = EXPECTED.stream().filter(m -> m.version().equals(row.version())).findFirst().orElse(null);
            if (expected == null || !expected.script().equals(row.script())
                    || !(row.checksum() == expected.checksum()
                        || expected.version().equals("8") && row.checksum() == RDS_V8_CHECKSUM)) return false;
        }
        return EXPECTED.subList(0, history.size()).stream().allMatch(m -> seen.contains(m.version()));
    }
    private record Migration(String version, String script, int checksum) { }
    private record Installed(String version, String script, Integer checksum, Boolean success) { }
}
