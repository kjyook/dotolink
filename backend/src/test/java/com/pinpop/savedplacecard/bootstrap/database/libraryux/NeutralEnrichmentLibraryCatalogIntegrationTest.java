package com.pinpop.savedplacecard.bootstrap.database.libraryux;

import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.assertj.core.api.Assertions.assertThat;

/** Actual V26/V29 SQL and minimum-privilege runtime; V31 is deliberately absent. */
class NeutralEnrichmentLibraryCatalogIntegrationTest {
    @Test void supportsBothPredecessorsAndStillRejectsUnknownColumnsAndUnavailableHistory() throws Exception {
        try (var database = new DisposableNaverDatabase()) {
            var jdbc = JdbcClient.create(database.runtime);
            var readiness = new SavedPlaceLibraryV9CatalogReadiness(jdbc);
            for (int version : new int[]{26,29}) {
                database.migrate(version);
                database.provision();
                assertThat(readiness.catalogFailure()).as("V%d library",version).isNull();
                assertThat(database.admin.sql("select to_regclass('pinpop.neutral_place_enrichment_jobs') is null")
                        .query(Boolean.class).single()).isTrue();
                database.admin.sql("alter table pinpop.user_place_cards add column unexpected_enrichment_column text").update();
                try { assertThat(readiness.catalogFailure()).as("V%d unknown column",version).isEqualTo("card-columns"); }
                finally { database.admin.sql("alter table pinpop.user_place_cards drop column unexpected_enrichment_column").update(); }
                assertThat(readiness.isReady()).isTrue();
                database.admin.sql("revoke select on public.flyway_schema_history from pinpop_auth_runtime").update();
                try { assertThat(readiness.isReady()).as("V%d unavailable history privilege",version).isFalse(); }
                finally { database.admin.sql("grant select on public.flyway_schema_history to pinpop_auth_runtime").update(); }
                assertThat(readiness.isReady()).isTrue();
            }
        }
    }
}
