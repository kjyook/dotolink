package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.PinpopBackendApplication;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Disposable PostgreSQL migrated by the real Flyway files, the least-privilege runtime role from the real provision
 * script, and the real {@link PinpopBackendApplication} API composition with the My Home test stubs (RabbitMQ mock and a
 * Bearer resolver whose token is the owner UUID). Shared by the pet ledger and pet closure integration tests.
 */
public final class PetV59Runtime implements AutoCloseable {
    private final String runtimePassword = UUID.randomUUID().toString();
    private final PostgreSQLContainer postgres;
    private final JdbcClient admin;

    public PetV59Runtime() {
        postgres = new PostgreSQLContainer(com.pinpop.savedplacecard.integration.MapVisitPostgresFixture.vectorImage()).withDatabaseName("pinpop")
            .withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString()).withEnv("PINPOP_AUTH_DB_PASSWORD", runtimePassword);
        postgres.start();
        admin = JdbcClient.create(new DriverManagerDataSource(url(), postgres.getUsername(), postgres.getPassword()));
    }

    /** The migrator (owner) connection; tests use it to seed and inspect, never the runtime role. */
    public JdbcClient admin() { return admin; }

    public String url() { return "jdbc:postgresql://127.0.0.1:" + postgres.getMappedPort(5432) + "/pinpop"; }

    public void migrate(int target) {
        try (var flyway = new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
            .withNetworkMode("container:" + postgres.getContainerId())
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/sql").toAbsolutePath()), "/flyway/sql")
            .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop", "-user=" + postgres.getUsername(),
                "-password=" + postgres.getPassword(), "-outOfOrder=false", "-cleanDisabled=true", "-target=" + target, "migrate")
            .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(120)))) {
            flyway.start();
        }
    }

    public void provision() throws Exception {
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")), "/tmp/provision.sql");
        var provisioned = postgres.execInContainer("psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision.sql");
        assertThat(provisioned.getExitCode()).withFailMessage(provisioned.getStderr()).isZero();
    }

    /** A synthetic active account; its UUID is also its test Bearer token. */
    public UUID user() {
        UUID id = UUID.randomUUID();
        admin.sql("INSERT INTO pinpop.auth_users(id,status,created_at,updated_at) VALUES (:id,'ACTIVE',now(),now())").param("id", id).update();
        return id;
    }

    /** The API runtime with auth, Native auth, My Home and the pet flag on; {@code extra} adds or overrides properties. */
    public ConfigurableApplicationContext startApi(Map<String, String> extra) {
        var values = new LinkedHashMap<String, String>();
        values.put("server.port", "0"); values.put("pinpop.auth.enabled", "true"); values.put("pinpop.auth.serving-enabled", "true");
        values.put("PINPOP_NATIVE_AUTH_ENABLED", "true"); values.put("pinpop.myhome.enabled", "true");
        values.put("pinpop.pet.interpretation.enabled", "true");
        values.put("pinpop.auth.db.jdbc-url", url()); values.put("pinpop.auth.db.username", "pinpop_auth_runtime"); values.put("pinpop.auth.db.password", runtimePassword);
        values.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://127.0.0.1:18080"); values.put("PINPOP_AUTH_TERMS_VERSION", "terms-v1"); values.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");
        values.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "test-admin-key");
        int marker = 1;
        for (String name : List.of("CREDENTIAL_DIGEST", "BINDING_HMAC", "LOGIN_ATTEMPT", "PII", "RETRY_ENVELOPE")) {
            byte[] material = new byte[32];
            Arrays.fill(material, (byte) marker++);
            values.put("PINPOP_AUTH_" + name + "_KEYS", "fixture=" + Base64.getUrlEncoder().withoutPadding().encodeToString(material));
            values.put("PINPOP_AUTH_" + name + "_ACTIVE_KID", "fixture");
        }
        values.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        values.putAll(extra);
        return new SpringApplicationBuilder(PinpopBackendApplication.class, MyHomeStorageIntegrationTest.Stubs.class).web(WebApplicationType.SERVLET)
            .profiles("api", "test").run(values.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new));
    }

    @Override
    public void close() { postgres.stop(); }
}
