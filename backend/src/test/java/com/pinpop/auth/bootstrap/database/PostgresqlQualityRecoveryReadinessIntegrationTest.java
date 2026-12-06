package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import com.pinpop.extractionjob.bootstrap.ExtractionJobSchemaRequirement;
import com.pinpop.paidadmission.bootstrap.PaidAdmissionSchemaRequirement;
import com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2RoutinePrivilegeRequirement;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Exercises the same runtime-role health check that gates API startup and Worker readiness. */
class PostgresqlQualityRecoveryReadinessIntegrationTest {
    @Test
    void legacyAndQualitySchemasStayReadyButAnUnknownRetentionCheckFailsClosed() throws Exception {
        String runtimePassword = UUID.randomUUID().toString();
        try (var postgres = new PostgreSQLContainer("postgres:18.4-trixie")
                .withDatabaseName("pinpop").withUsername("pinpop_migrator")
                .withPassword(UUID.randomUUID().toString())
                .withEnv("PINPOP_AUTH_DB_PASSWORD", runtimePassword)) {
            postgres.start();
            var migrator = new DriverManagerDataSource(postgres.getJdbcUrl(),
                    postgres.getUsername(), postgres.getPassword());
            var jdbc = JdbcClient.create(migrator);
            jdbc.sql("create table public.flyway_schema_history (version varchar(50), success boolean not null)").update();
            postgres.copyFileToContainer(MountableFile.forHostPath(Path.of(
                    "..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")),
                    "/tmp/provision-auth-runtime.sql");
            // Match the UTC container runtime rather than the developer JVM's local time zone.
            var runtime = new DriverManagerDataSource(postgres.getJdbcUrl(),
                    "pinpop_auth_runtime", runtimePassword) {
                @Override public java.sql.Connection getConnection() throws java.sql.SQLException {
                    var connection = super.getConnection();
                    try (var statement = connection.createStatement()) { statement.execute("set time zone 'UTC'"); }
                    return connection;
                }
            };
            List<AuthSchemaRequirement> requirements = new ArrayList<>(List.of(
                    new ExtractionJobSchemaRequirement(), new SavedPlaceLibraryV2RoutinePrivilegeRequirement()));
            try (var files = Files.list(Path.of("..", "infra", "postgresql", "sql"));
                    var connection = migrator.getConnection()) {
                for (Path path : files.filter(p -> p.getFileName().toString().matches("V[0-9]+__.*\\.sql"))
                        .sorted(Comparator.comparingInt(PostgresqlQualityRecoveryReadinessIntegrationTest::version)).toList()) {
                    int version = version(path);
                    if (version > 13) break;
                    try (var statement = connection.createStatement()) {
                        statement.execute(Files.readString(path));
                    }
                    jdbc.sql("insert into public.flyway_schema_history values (:version, true)")
                            .param("version", Integer.toString(version)).update();
                    if (version < 11) continue;
                    var provision = postgres.execInContainer("psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1",
                            "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision-auth-runtime.sql");
                    assertThat(provision.getExitCode()).withFailMessage(provision.getStderr()).isZero();
                    if (version == 12) requirements.add(new PaidAdmissionSchemaRequirement());
                    for (var requirement : requirements) {
                        for (var check : requirement.requiredCheckConstraints()) {
                            String actual = JdbcClient.create(runtime).sql("select encode(sha256(convert_to(pg_get_constraintdef(oid,true),'UTF8')),'hex') from pg_constraint where conrelid=to_regclass(:relation) and conname=:name")
                                    .param("relation", check.relation()).param("name", check.constraint()).query(String.class).single();
                            assertThat(List.of(check.acceptedDefinitionSha256Token().split(","))).as("V%s %s actual %s", version, check.constraint(), actual).contains(actual);
                        }
                    }
                    var health = new PostgresqlAuthHealthIndicator(runtime, requirements).health();
                    assertThat(health.getStatus()).as("V%s readiness: %s", version, health.getDetails()).isEqualTo(Status.UP);
                }
            }
            String approvedDefinition = jdbc.sql("select pg_get_constraintdef(oid, true) from pg_constraint "
                    + "where conrelid='pinpop.extraction_jobs'::regclass and conname='extraction_jobs_retention_overlay_check'")
                    .query(String.class).single();
            jdbc.sql("alter table pinpop.extraction_jobs drop constraint extraction_jobs_retention_overlay_check").update();
            jdbc.sql("alter table pinpop.extraction_jobs add constraint extraction_jobs_retention_overlay_check check (true)").update();
            var health = new PostgresqlAuthHealthIndicator(runtime, requirements).health();
            assertThat(health.getStatus()).isEqualTo(Status.DOWN);
            assertThat(health.getDetails()).containsEntry("reason", "required-check-constraint-unavailable");
            jdbc.sql("alter table pinpop.extraction_jobs drop constraint extraction_jobs_retention_overlay_check").update();
            jdbc.sql("alter table pinpop.extraction_jobs add constraint extraction_jobs_retention_overlay_check " + approvedDefinition).update();
            assertThat(new PostgresqlAuthHealthIndicator(runtime, requirements).health().getStatus()).isEqualTo(Status.UP);
        }
    }

    private static int version(Path path) {
        return Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1));
    }
}
