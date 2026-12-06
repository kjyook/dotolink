package com.pinpop.runtime.isolation;

import static org.assertj.core.api.Assertions.assertThat;
import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import com.pinpop.savedplacecard.bootstrap.database.libraryux.SavedPlaceLibraryV9CatalogReadiness;
import com.pinpop.savedplacecard.bootstrap.database.visitv1.SavedPlaceVisitCatalogReadiness;
import com.pinpop.savedplacecard.bootstrap.database.visitv2.MapPlaceVisitCatalogReadiness;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Real, minimum-privilege legacy/neutral catalog checks; only owned disposable PostgreSQL. */
class NaverSavedPlaceCatalogReadinessIntegrationTest {
    static boolean library(JdbcClient jdbc) { return new SavedPlaceLibraryV9CatalogReadiness(jdbc).isReady(); }
    static boolean visit(JdbcClient jdbc) { return new SavedPlaceVisitCatalogReadiness(jdbc).isReady(); }
    static boolean map(JdbcClient jdbc) { return new MapPlaceVisitCatalogReadiness(jdbc).isReady(); }
    static boolean course(JdbcClient jdbc){return new com.pinpop.savedplacecourse.bootstrap.database.SavedPlaceCourseCatalogReadiness(jdbc).isReady();}
    static void ready(JdbcClient jdbc) {
        assertThat(course(jdbc)).as("Course V17/V26/V29 exact catalog").isTrue();
        assertThat(library(jdbc)).as("Library V9/neutral exact catalog").isTrue();
        assertThat(visit(jdbc)).as("Visit V7/neutral exact catalog").isTrue();
        assertThat(map(jdbc)).as("Map V19/neutral exact catalog").isTrue();
    }

    @Test void legacyV25AndEachNeutralUpgradeKeepAllThreeReadersAndWritesReady() throws Exception {
        try (var db = new DisposableNaverDatabase()) {
            for (int version : new int[] {25, 26, 27, 28, 29, 30}) {
                db.migrate(version); db.provision();
                ready(JdbcClient.create(db.runtime));
            }
        }
    }

    @Test void legacyV17AndNeutralCourseSuccessorsRejectUnprovenHistoryAndSchema() throws Exception {
        try(var db=new DisposableNaverDatabase()){
            for(int version:new int[]{17,26,29,30}){
                db.migrate(version);db.provision();assertThat(course(JdbcClient.create(db.runtime))).as("V"+version).isTrue();
                var transaction=new TransactionTemplate(new JdbcTransactionManager(db.migrator));
                var mutations=new java.util.ArrayList<>(java.util.List.of(
                    "ALTER TABLE pinpop.user_place_course_requests ADD COLUMN unreviewed text",
                    "GRANT TRUNCATE ON pinpop.user_place_courses TO pinpop_auth_runtime",
                    "UPDATE public.flyway_schema_history SET success=false WHERE version='17'"));
                if(version>=26)mutations.addAll(java.util.List.of(
                    "DELETE FROM public.flyway_schema_history WHERE version='26'",
                    "UPDATE public.flyway_schema_history SET success=false WHERE version='26'",
                    "ALTER TABLE pinpop.user_place_course_requests ALTER COLUMN contract_profile SET DEFAULT 'NAVER_V1'",
                    "ALTER TABLE pinpop.user_place_course_requests DROP CONSTRAINT user_place_course_requests_neutral_rights_fk",
                    "ALTER TABLE pinpop.user_place_course_requests DROP CONSTRAINT user_place_course_requests_neutral_shape; ALTER TABLE pinpop.user_place_course_requests ADD CONSTRAINT user_place_course_requests_neutral_shape CHECK (true) NOT VALID"));
                if(version>=29)mutations.add("DELETE FROM public.flyway_schema_history WHERE version='29'");
                for(String mutation:mutations){transaction.executeWithoutResult(status->{try{db.admin.sql(mutation).update();db.admin.sql("SET LOCAL ROLE pinpop_auth_runtime").update();assertThat(course(db.admin)).as(mutation).isFalse();}finally{status.setRollbackOnly();}});assertThat(course(JdbcClient.create(db.runtime))).isTrue();}
            }
        }
    }

    @Test void freshV29RejectsMissingExtraMalformedOrUnvalidatedNeutralObjectsAndBadHistory() throws Exception {
        try (var db = new DisposableNaverDatabase()) {
            db.migrate(29); db.provision();
            ready(JdbcClient.create(db.runtime));
            Object[][] cases = {
                {"ALTER TABLE pinpop.user_place_cards DROP COLUMN neutral_rights_id CASCADE", "library"},
                {"ALTER TABLE pinpop.saved_place_library_mutation_requests ADD COLUMN unreviewed text", "library"},
                {"ALTER TABLE pinpop.saved_place_library_mutation_requests ALTER COLUMN contract_profile DROP NOT NULL", "library"},
                {"ALTER TABLE pinpop.saved_place_library_mutation_requests DROP CONSTRAINT saved_place_library_mutation_requests_neutral_shape", "library"},
                {"ALTER TABLE pinpop.saved_place_library_mutation_requests DROP CONSTRAINT saved_place_library_mutation_requests_neutral_rights_fk", "library"},
                {"ALTER TABLE pinpop.user_place_visit_mutation_requests DROP COLUMN contract_profile CASCADE; ALTER TABLE pinpop.user_place_visit_mutation_requests ADD COLUMN contract_profile text GENERATED ALWAYS AS ('LEGACY_V1'::text) STORED NOT NULL; ALTER TABLE pinpop.user_place_visit_mutation_requests ADD CONSTRAINT user_place_visit_mutation_requests_neutral_shape CHECK (((contract_profile='LEGACY_V1' AND num_nonnulls(data_epoch,neutral_rights_id)=0) OR (contract_profile='NAVER_V1' AND num_nonnulls(data_epoch,neutral_rights_id)=2)) IS TRUE)", "visit"},
                {"ALTER TABLE pinpop.user_place_visit_mutation_requests ALTER COLUMN contract_profile SET DEFAULT 'NAVER_V1'", "visit"},
                {"ALTER TABLE pinpop.user_place_visit_mutation_requests DROP CONSTRAINT user_place_visit_mutation_requests_neutral_rights_fk", "visit"},
                {"ALTER TABLE pinpop.user_place_visit_mutation_requests DROP CONSTRAINT user_place_visit_mutation_requests_neutral_shape; ALTER TABLE pinpop.user_place_visit_mutation_requests ADD CONSTRAINT user_place_visit_mutation_requests_neutral_shape CHECK (true) NOT VALID", "visit"},
                {"ALTER TABLE pinpop.user_place_visit_daily_claims ALTER COLUMN card_origin SET EXPRESSION AS (place_kind)", "map"},
                {"ALTER TABLE pinpop.user_place_visit_daily_claims DROP CONSTRAINT user_place_visit_daily_claims_neutral_reward_fk", "map"},
                {"ALTER TABLE pinpop.user_sources DROP CONSTRAINT user_sources_platform_check; ALTER TABLE pinpop.user_sources ADD CONSTRAINT user_sources_platform_check CHECK (platform IN ('INSTAGRAM','KAKAO_MAP'))", "map"},
                {"ALTER TABLE pinpop.user_sources DROP CONSTRAINT user_sources_content_type_check; ALTER TABLE pinpop.user_sources ADD CONSTRAINT user_sources_content_type_check CHECK (true) NOT VALID", "map"},
                {"CREATE INDEX unreviewed_claim_index ON pinpop.user_place_visit_daily_claims(card_id)", "map"},
                {"DELETE FROM public.flyway_schema_history WHERE version='26'", "all"},
                {"UPDATE public.flyway_schema_history SET success=false WHERE version='26'", "all"}
            };
            var transaction = new TransactionTemplate(new JdbcTransactionManager(db.migrator));
            for (Object[] fixture : cases) {
                String mutation = (String) fixture[0], guard = (String) fixture[1];
                transaction.executeWithoutResult(status -> {
                    try {
                        db.admin.sql(mutation).update();
                        db.admin.sql("SET LOCAL ROLE pinpop_auth_runtime").update();
                        if (guard.equals("library") || guard.equals("all")) assertThat(library(db.admin)).as(mutation).isFalse();
                        if (guard.equals("visit") || guard.equals("all")) assertThat(visit(db.admin)).as(mutation).isFalse();
                        if (guard.equals("map") || guard.equals("all")) assertThat(map(db.admin)).as(mutation).isFalse();
                    } finally { status.setRollbackOnly(); }
                });
                ready(JdbcClient.create(db.runtime));
            }
        }
    }
}
