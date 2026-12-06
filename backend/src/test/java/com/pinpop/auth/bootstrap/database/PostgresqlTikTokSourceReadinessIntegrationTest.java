package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.extractionjob.bootstrap.ExtractionJobSchemaRequirement;
import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import com.pinpop.recommendation.bootstrap.RecommendationRoutinePrivilegeRequirement;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.utility.MountableFile;

/**
 * Startup readiness on the actual V55 TikTok source schema.
 *
 * <p>My Home activation and the readiness probe both require this health indicator to be UP, so a
 * requirement that cannot even be expressed on a V55 database stops the API and Worker from starting.
 */
class PostgresqlTikTokSourceReadinessIntegrationTest {

    /** Each drift is applied, must lower readiness and is then reverted to the migrated definition. */
    private record Drift(String name, String apply, String restore) {}

    private static final List<Drift> V55_DRIFTS = List.of(
            new Drift("source_platform default",
                    "alter table pinpop.extraction_jobs alter column source_platform set default 'TIKTOK'",
                    "alter table pinpop.extraction_jobs alter column source_platform set default 'INSTAGRAM'"),
            new Drift("source_platform nullability",
                    "alter table pinpop.extraction_jobs alter column source_platform drop not null",
                    "alter table pinpop.extraction_jobs alter column source_platform set not null"),
            new Drift("admission flag default",
                    "alter table pinpop.tiktok_admission_state alter column enabled set default true",
                    "alter table pinpop.tiktok_admission_state alter column enabled set default false"),
            new Drift("source_platform update grant",
                    "grant update(source_platform) on pinpop.extraction_jobs to pinpop_auth_runtime",
                    "revoke update(source_platform) on pinpop.extraction_jobs from pinpop_auth_runtime"),
            new Drift("V55 history marker",
                    "update public.flyway_schema_history set success=false where version='55'",
                    "update public.flyway_schema_history set success=true where version='55'"));

    @Test
    void actualV55AndV56SchemasAreReadyAndV55ColumnDriftFailsClosed() throws Exception {
        try (var db = new MapVisitPostgresFixture(55, MapVisitPostgresFixture.vectorImage())) {
            var health = healthIndicator(db);
            assertUp(health);

            for (var drift : V55_DRIFTS) {
                db.admin.sql(drift.apply()).update();
                assertThat(health.health().getStatus()).as(drift.name()).isEqualTo(Status.DOWN);
                db.admin.sql(drift.restore()).update();
                assertUp(health);
            }

            migrate(db, 56);
            assertUp(health);
        }
    }

    private static PostgresqlAuthHealthIndicator healthIndicator(MapVisitPostgresFixture db) {
        var requirements = new ArrayList<AuthSchemaRequirement>(DisposableNaverDatabase.routines());
        requirements.add(new ExtractionJobSchemaRequirement());
        requirements.add(new RecommendationRoutinePrivilegeRequirement());
        return new PostgresqlAuthHealthIndicator(db.runtimeData, requirements);
    }

    private static void assertUp(PostgresqlAuthHealthIndicator health) {
        var result = health.health();
        assertThat(result.getStatus()).as("%s", result.getDetails()).isEqualTo(Status.UP);
    }

    private static void migrate(MapVisitPostgresFixture db, int target) throws Exception {
        try (var flyway = new GenericContainer<>("flyway/flyway:13.0.0")
                .withNetworkMode("container:" + db.postgres.getContainerId())
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/sql").toAbsolutePath()), "/flyway/sql")
                .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop", "-user=pinpop_migrator",
                        "-password=naver-flow-disposable", "-target=" + target, "migrate")
                .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(90)))) {
            flyway.start();
        }
        var applied = db.admin.sql("select count(*) from public.flyway_schema_history where success and version = ?")
                .param(Integer.toString(target)).query(Integer.class).single();
        assertThat(applied).isEqualTo(1);
        var provision = db.postgres.execInContainer("env", "PINPOP_AUTH_DB_PASSWORD=disposable-runtime-fixture",
                "psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision.sql");
        assertThat(provision.getExitCode()).withFailMessage(provision.getStderr()).isZero();
    }
}
