package com.pinpop.placeenrichment.bootstrap.outbox;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.placeenrichment.bootstrap.database.PlaceEnrichmentSchemaRequirement;
import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Existing V27/legacy readiness and exact additive V28, using only disposable PostgreSQL. */
class DescriptionRuntimeReadinessIntegrationTest {
    private static DisposableNaverDatabase database;
    private static JdbcClient admin, runtime;
    @BeforeAll static void setup() throws Exception {
        database = new DisposableNaverDatabase(); database.migrate(27); database.provision();
        admin = database.admin; runtime = JdbcClient.create(database.runtime);
        var legacy = new PlaceEnrichmentRuntimeReadiness(runtime, () -> true);
        assertThat(legacy.mapFirstReady()).isTrue(); assertThat(legacy.descriptionReady()).isFalse();
        database.migrate(28);
    }
    @AfterAll static void stop() { if (database != null) database.close(); }
    private static PlaceEnrichmentRuntimeReadiness readiness() { return new PlaceEnrichmentRuntimeReadiness(runtime, () -> true); }
    @Test void exactV28IsReadyAndPinIsNotRuntimeMutable() {
        var signatures = PlaceEnrichmentRuntimeReadiness.constraintSignatures(runtime, PlaceEnrichmentSchemaRequirement.mapFirst());
        String fingerprint;
        try { fingerprint = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(String.join("\n", signatures).getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        assertThat(signatures.size() + ":" + fingerprint).as("runtime-role description signature")
                .isEqualTo("89:c7f43c8a078d2ae2712ce3872a961447b6fa831c8c7359c4561825a1d3e297ee");
        assertThat(readiness().descriptionReady()).as("%s", readiness().check()).isTrue();
        assertThat(runtime.sql("select has_column_privilege(current_user,'pinpop.place_enrichment_jobs','description_policy_version','UPDATE')").query(Boolean.class).single()).isFalse();
        assertThat(runtime.sql("select has_table_privilege(current_user,'pinpop.place_enrichment_jobs','INSERT')").query(Boolean.class).single()).isTrue();
        assertThat(PlaceEnrichmentRuntimeReadiness.constraintSignatures(runtime, PlaceEnrichmentSchemaRequirement.mapFirst())).hasSize(89);
    }
    @Test void historyDefaultConstraintAndGrantDriftFailClosed() {
        int checksum = admin.sql("select checksum from public.flyway_schema_history where version='28'").query(Integer.class).single();
        try {
            admin.sql("delete from public.flyway_schema_history where version='28'").update();
            assertThat(readiness().isReady()).isFalse(); assertThat(readiness().descriptionReady()).isFalse();
        } finally { admin.sql("insert into public.flyway_schema_history(version,script,checksum,success) values ('28','V28__add_map_first_natural_description.sql',:checksum,true)").param("checksum", checksum).update(); }
        try {
            admin.sql("alter table pinpop.place_enrichment_jobs alter description_policy_version set default 'map-first-description.v1'").update();
            assertThat(readiness().isReady()).isFalse();
        } finally { admin.sql("alter table pinpop.place_enrichment_jobs alter description_policy_version drop default").update(); }
        String definition = admin.sql("select pg_get_constraintdef(oid) from pg_constraint where conrelid='pinpop.place_enrichment_jobs'::regclass and conname='place_enrichment_jobs_description_policy_check'").query(String.class).single();
        try {
            admin.sql("alter table pinpop.place_enrichment_jobs drop constraint place_enrichment_jobs_description_policy_check").update();
            admin.sql("alter table pinpop.place_enrichment_jobs add constraint place_enrichment_jobs_description_policy_check check (description_policy_version is null or enrichment_version=2)").update();
            assertThat(readiness().isReady()).isFalse();
        } finally {
            admin.sql("alter table pinpop.place_enrichment_jobs drop constraint place_enrichment_jobs_description_policy_check").update();
            admin.sql("alter table pinpop.place_enrichment_jobs add constraint place_enrichment_jobs_description_policy_check " + definition).update();
        }
        try {
            admin.sql("grant update(description_policy_version) on pinpop.place_enrichment_jobs to pinpop_auth_runtime").update();
            assertThat(readiness().isReady()).isFalse();
        } finally { admin.sql("revoke update(description_policy_version) on pinpop.place_enrichment_jobs from pinpop_auth_runtime").update(); }
        assertThat(readiness().descriptionReady()).isTrue();
    }
}
