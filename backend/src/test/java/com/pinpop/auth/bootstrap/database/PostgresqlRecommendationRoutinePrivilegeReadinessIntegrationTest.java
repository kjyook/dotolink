package com.pinpop.auth.bootstrap.database;

import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import com.pinpop.recommendation.bootstrap.RecommendationRoutinePrivilegeRequirement;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import static org.assertj.core.api.Assertions.assertThat;

/** Real Flyway/provisioner and the unchanged runtime checker; only owned disposable DBs. */
class PostgresqlRecommendationRoutinePrivilegeReadinessIntegrationTest {
    private static Fixture old;
    private static Fixture current;
    private static final List<String> ROUTINES = List.of("cosine_distance(vector, vector)",
            "vector_in(cstring, oid, integer)", "vector_out(vector)", "vector(vector, integer, boolean)");

    @BeforeAll
    static void start() throws Exception {
        String built = new ImageFromDockerfile("pinpop-postgres:18.4-pgvector0.8.2", false)
                .withFileFromPath("Dockerfile", Path.of("..", "infra", "postgresql", "Dockerfile")).get();
        var image = DockerImageName.parse(built).asCompatibleSubstituteFor("postgres");
        old = new Fixture(image);
        old.start(37);
        current = new Fixture(image);
        current.start(39);
    }

    @AfterAll
    static void close() {
        if (current != null) current.close();
        if (old != null) old.close();
    }

    @Test
    void oldSchemaStaysReadyAndV39RequiresExactlyTheMissingDeclaration() {
        assertThat(old.ready(false)).isTrue();
        assertThat(old.ready(true)).isTrue();
        assertThat(current.ready(false)).isFalse();
        assertThat(current.ready(true)).isTrue();
        assertThat(current.admin.sql("select extversion from pg_extension where extname='vector'")
                .query(String.class).single()).isEqualTo("0.8.2");
    }

    @Test
    void eachMissingGrantIsRejected() {
        for (String routine : ROUTINES) {
            current.drift("revoke execute on function public." + routine + " from pinpop_auth_runtime",
                    "grant execute on function public." + routine + " to pinpop_auth_runtime");
        }
    }

    @Test
    void grantOptionsAndPublicAccessStayRejected() {
        for (String routine : ROUTINES) {
            current.drift("grant execute on function public." + routine + " to pinpop_auth_runtime with grant option",
                    "revoke grant option for execute on function public." + routine + " from pinpop_auth_runtime");
            current.drift("grant execute on function public." + routine + " to public",
                    "revoke execute on function public." + routine + " from public");
        }
    }

    @Test
    void additionalVectorRoutineAndPrematureGrantsStayRejected() {
        current.drift("grant execute on function public.vector_dims(vector) to pinpop_auth_runtime",
                "revoke execute on function public.vector_dims(vector) from pinpop_auth_runtime");
        current.drift("update public.flyway_schema_history set success=false where version='39'",
                "update public.flyway_schema_history set success=true where version='39'");
    }

    private static final class Fixture implements AutoCloseable {
        private final String runtimePassword = UUID.randomUUID().toString();
        private final PostgreSQLContainer postgres;
        private JdbcClient admin;
        private DataSource runtime;

        private Fixture(DockerImageName image) {
            postgres = new PostgreSQLContainer(image).withDatabaseName("pinpop")
                    .withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString())
                    .withEnv("PINPOP_AUTH_DB_PASSWORD", runtimePassword);
        }

        private void start(int target) throws Exception {
            postgres.start();
            admin = JdbcClient.create(new DriverManagerDataSource(postgres.getJdbcUrl(),
                    postgres.getUsername(), postgres.getPassword()));
            try (var flyway = new GenericContainer<>("flyway/flyway:13.0.0")
                    .withNetworkMode("container:" + postgres.getContainerId())
                    .withCopyFileToContainer(MountableFile.forHostPath(
                            Path.of("..", "infra", "postgresql", "sql").toAbsolutePath()), "/flyway/sql")
                    .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop", "-user=pinpop_migrator",
                            "-password=" + postgres.getPassword(), "-outOfOrder=false",
                            "-cleanDisabled=true", "-target=" + target, "migrate")
                    .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(90)))) {
                flyway.start();
            }
            postgres.copyFileToContainer(MountableFile.forHostPath(
                    Path.of("..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql").toAbsolutePath()),
                    "/tmp/provision.sql");
            var provision = postgres.execInContainer("psql", "-X", "-v", "ON_ERROR_STOP=1",
                    "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision.sql");
            assertThat(provision.getExitCode()).as("owned fixture provision").isZero();
            runtime = new DriverManagerDataSource(postgres.getJdbcUrl(), "pinpop_auth_runtime", runtimePassword);
        }

        private boolean ready(boolean includeRecommendation) {
            var requirements = new ArrayList<>(DisposableNaverDatabase.routines());
            if (includeRecommendation) requirements.add(new RecommendationRoutinePrivilegeRequirement());
            return new PostgresqlRoutinePrivilegeReadiness(runtime, requirements).isReady();
        }

        private void drift(String mutation, String restore) {
            assertThat(ready(true)).isTrue();
            admin.sql(mutation).update();
            try {
                assertThat(ready(true)).as("unexpected or incomplete routine authority").isFalse();
            }
            finally {
                admin.sql(restore).update();
            }
            assertThat(ready(true)).isTrue();
        }

        @Override
        public void close() {
            postgres.close();
        }
    }
}
