package com.pinpop.apifycapacity.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import javax.sql.DataSource;
import com.pinpop.auth.application.port.in.readiness.AuthRoutinePrivilegeReadiness;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2RoutinePrivilegeRequirement;
import org.junit.jupiter.api.Test;

/** Actual shared checker and source-bound Flyway DB verify the production contribution. */
class CapacityRoutineReadinessDiagnosticTest {
    @Test void actualV23ContributionRestoresExactReadinessWithoutRelaxingDriftRejection() throws Exception {
        try(var db=new CapacityDatabaseFixture()) {
            db.start();
            var library=new SavedPlaceLibraryV2RoutinePrivilegeRequirement();
            assertThat(checker(db.runtime,List.of(library)).isReady()).as("current undeclared V23 EXECUTE").isFalse();
            var contribution = new CapacityRoutinePrivilegeConfiguration.Api().apifyCapacityRoutinePrivilegeRequirement();
            var readiness=checker(db.runtime,List.of(library,contribution));
            assertThat(readiness.isReady()).as("exact production data-only contribution").isTrue();
            db.admin.sql("grant execute on function pinpop.prune_released_apify_run_permits() to public").update();
            try { assertThat(readiness.isReady()).as("PUBLIC remains forbidden").isFalse(); }
            finally { db.admin.sql("revoke execute on function pinpop.prune_released_apify_run_permits() from public").update(); }
            assertThat(readiness.isReady()).isTrue();
            assertDrift(db, readiness,
                    List.of("revoke execute on function pinpop.prune_released_apify_run_permits() from pinpop_auth_runtime"),
                    List.of("grant execute on function pinpop.prune_released_apify_run_permits() to pinpop_auth_runtime"));
            assertDrift(db, readiness,
                    List.of("grant execute on function pinpop.prune_released_apify_run_permits() to pinpop_auth_runtime with grant option"),
                    List.of("revoke grant option for execute on function pinpop.prune_released_apify_run_permits() from pinpop_auth_runtime"));
            for (String signature : List.of("w2_readiness_unexpected()", "prune_released_apify_run_permits(text)")) {
                assertDrift(db, readiness,
                        List.of("create function pinpop." + signature + " returns boolean language sql as 'select true'",
                                "revoke all on function pinpop." + signature + " from public",
                                "grant execute on function pinpop." + signature + " to pinpop_auth_runtime"),
                        List.of("drop function if exists pinpop." + signature));
            }
            assertDrift(db, readiness,
                    List.of("update public.flyway_schema_history set success=false where version='23'"),
                    List.of("update public.flyway_schema_history set success=true where version='23'"));
        }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = { 21, 22 })
    void predecessorDoesNotGainAV23FunctionOrMigrationPrerequisite(int version) throws Exception {
        try (var db = new CapacityDatabaseFixture()) {
            db.start(version);
            var contribution = new CapacityRoutinePrivilegeConfiguration.Api().apifyCapacityRoutinePrivilegeRequirement();
            assertThat(contribution.requiredMigrationVersions()).isEmpty();
            assertThat(db.admin.sql("select to_regprocedure('pinpop.prune_released_apify_run_permits()') is null")
                    .query(Boolean.class).single()).isTrue();
            var readiness = checker(db.runtime, List.of(new SavedPlaceLibraryV2RoutinePrivilegeRequirement(), contribution));
            assertThat(readiness.isReady()).as("routine gate only; not whole V21 Auth health").isTrue();
        }
    }
    private static void assertDrift(CapacityDatabaseFixture db, AuthRoutinePrivilegeReadiness readiness,
            List<String> mutation, List<String> restoration) {
        try {
            mutation.forEach(sql -> db.admin.sql(sql).update());
            assertThat(readiness.isReady()).as("routine ACL or migration drift remains closed").isFalse();
        } finally {
            restoration.forEach(sql -> db.admin.sql(sql).update());
        }
        assertThat(readiness.isReady()).as("exact authority restored").isTrue();
    }
    private static AuthRoutinePrivilegeReadiness checker(DataSource source,List<AuthSchemaRequirement> requirements) throws Exception {
        // The existing checker is package-private. Reflection is test-only and never production wiring.
        var constructor=Class.forName("com.pinpop.auth.bootstrap.database.PostgresqlRoutinePrivilegeReadiness")
                .getDeclaredConstructor(DataSource.class,List.class);
        constructor.setAccessible(true);
        return (AuthRoutinePrivilegeReadiness)constructor.newInstance(source,requirements);
    }
}
