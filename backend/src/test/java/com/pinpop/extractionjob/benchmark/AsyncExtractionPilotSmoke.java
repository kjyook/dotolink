package com.pinpop.extractionjob.benchmark;

import java.net.ServerSocket;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;
import com.pinpop.auth.infrastructure.persistence.JdbcAuthPersistenceAdapter;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.ObjectMapper;

/** Explicit zero-provider smoke. Starts two bundled JVMs, real auth, PostgreSQL and Rabbit. */
public final class AsyncExtractionPilotSmoke {
    private static final ObjectMapper JSON = new ObjectMapper();
    public static void main(String[] args) throws Exception {
        boolean targetsOnly = args.length == 1 && args[0].equals("targets-only");
        boolean hardStop = args.length == 1 && Set.of("loopback-hard-stop", "loopback-settled-hard-stop").contains(args[0]);
        boolean settled = args.length == 1 && Set.of("loopback-settled-preparation",
                "loopback-settled-completion-exception", "loopback-settled-completion-rejected",
                "loopback-settled-result-reads", "loopback-settled-hard-stop",
                "loopback-settled-active-lease").contains(args[0]);
        boolean loopback = hardStop || settled || args.length == 1 && args[0].equals("loopback");
        if (args.length != 0 && !targetsOnly && !loopback) throw new IllegalArgumentException("no live mode");
        Path root = Path.of("..").toRealPath();
        Path privateDir = Files.createTempDirectory("pinpop-w1-smoke-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))).toRealPath();
        String runtimePassword = UUID.randomUUID().toString();
        try (var postgres = new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop")
                    .withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString()).withEnv("PINPOP_AUTH_DB_PASSWORD", runtimePassword);
                var rabbit = new RabbitMQContainer("rabbitmq:4.1.4-management")) {
            postgres.start(); rabbit.start();
            String rabbitIdentity = "pinpop-w1-rabbit-" + UUID.randomUUID();
            if (rabbit.execInContainer("rabbitmqctl", "set_cluster_name", rabbitIdentity).getExitCode() != 0)
                throw new IllegalStateException("fixture Rabbit identity setup failed");
            for (String command : List.of("migrate", "validate")) {
                var process = new ProcessBuilder("docker", "run", "--rm", "--network", "container:" + postgres.getContainerId(),
                        "-v", root.resolve("infra/postgresql/sql") + ":/flyway/sql:ro", "flyway/flyway:13.0.0",
                        "-url=jdbc:postgresql://localhost:5432/pinpop", "-user=pinpop_migrator", "-password=" + postgres.getPassword(),
                        command).redirectErrorStream(true).redirectOutput(privateDir.resolve("flyway-" + command + ".log").toFile()).start();
                if (!process.waitFor(120, TimeUnit.SECONDS)) { process.destroyForcibly(); throw new IllegalStateException("fixture migration timeout"); }
                if (process.exitValue() != 0) throw new IllegalStateException("fixture migration failed");
            }
            postgres.copyFileToContainer(MountableFile.forHostPath(root.resolve("infra/postgresql/runtime/provision-auth-runtime.sql")), "/tmp/runtime.sql");
            if (postgres.execInContainer("psql", "--no-psqlrc", "-v", "ON_ERROR_STOP=1", "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/runtime.sql").getExitCode() != 0)
                throw new IllegalStateException("fixture runtime provisioning failed");
            var jdbc = JdbcClient.create(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
            Map<String, Object> secrets = new LinkedHashMap<>();
            for (String property : PaidPilotRuntimeSettings.SECRET_PROPERTIES)
                secrets.put(property, property.endsWith("ACTIVE_KID") ? "fixture" : property.endsWith("KEY_V1") ? key() : "fixture=" + key());
            // Initialize the empty database with the same crypto used by both child JVMs
            // before adding persisted subject references. Child startup still verifies it.
            var crypto = new JdkAuthCrypto(new JdkAuthCrypto.Configuration(
                    (String) secrets.get("PINPOP_AUTH_CREDENTIAL_DIGEST_KEYS"), "fixture",
                    (String) secrets.get("PINPOP_AUTH_BINDING_HMAC_KEYS"), "fixture",
                    (String) secrets.get("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1"),
                    (String) secrets.get("PINPOP_AUTH_LOGIN_ATTEMPT_KEYS"), "fixture",
                    (String) secrets.get("PINPOP_AUTH_PII_KEYS"), "fixture",
                    (String) secrets.get("PINPOP_AUTH_RETRY_ENVELOPE_KEYS"), "fixture"));
            new JdbcAuthPersistenceAdapter(jdbc).ensureAndReadSubjectLookupSentinel(crypto.subjectLookupSentinel());
            var owners = new ArrayList<String>(); var sessions = new ArrayList<String>();
            for (int slot = 0; slot < 12; slot++) {
                UUID owner = UUID.randomUUID(); owners.add(owner.toString());
                jdbc.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values (:id,'ACTIVE',now(),now())").param("id", owner).update();
                // /auth/me reads the linked provider after V22. Synthetic identity material
                // belongs only to this disposable fixture; session auth still uses real grants.
                byte[] subjectLookup = new byte[32]; Arrays.fill(subjectLookup, (byte) (slot + 1));
                jdbc.sql("""
                    insert into pinpop.auth_oauth_identities(id,user_id,provider,subject_lookup_hmac,
                      subject_lookup_key_id,subject_ciphertext,subject_key_id,subject_nonce,created_at)
                    values (:id,:owner,'kakao',:lookup,'subject-lookup-v1',:ciphertext,'fixture',:nonce,now())
                    """).param("id", UUID.randomUUID()).param("owner", owner).param("lookup", subjectLookup)
                    .param("ciphertext", new byte[16]).param("nonce", new byte[12]).update();
                jdbc.sql("""
                    insert into pinpop.auth_policy_acceptances(id,user_id,terms_version,privacy_version,acceptance_source,accepted_at)
                    values (:id,:owner,'pilot-terms-v1','pilot-privacy-v1','PINPOP_DIRECT',now())
                    """).param("id", UUID.randomUUID()).param("owner", owner).update();
                Path path = privateDir.resolve("session-" + slot + ".json");
                write(path, Map.of("version", 0, "ownerId", owner.toString(), "issueInFlight", false)); sessions.add(path.toString());
            }
            // Both processes must share the exact key bytes, never per-process defaults.
            Path proof = Files.createDirectory(privateDir.resolve("proof"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            int apiPort = port(), workerPort = port(); while (workerPort == apiPort) workerPort = port();
            var target = new LinkedHashMap<String, Object>(); target.put("version", 1); target.put("campaign", UUID.randomUUID().toString());
            target.put("owners", owners); target.put("proofDirectory", proof.toString()); target.put("apiPort", apiPort); target.put("workerPort", workerPort);
            target.put("db", Map.of("port", postgres.getMappedPort(5432), "database", "pinpop", "role", "pinpop_auth_runtime", "password", runtimePassword,
                    "identity", "disposable-smoke-app", "systemIdentifier", jdbc.sql("select system_identifier::text from pg_catalog.pg_control_system()").query(String.class).single(),
                    "databaseOid", jdbc.sql("select oid::bigint from pg_catalog.pg_database where datname=current_database()").query(Long.class).single()));
            target.put("rabbit", Map.of("port", rabbit.getAmqpPort(), "managementPort", rabbit.getMappedPort(15672), "vhost", "/",
                    "username", rabbit.getAdminUsername(), "password", rabbit.getAdminPassword(), "identity", rabbitIdentity));
            target.put("secrets", secrets); target.put("providerSettings", Map.of("actorBuild", "1.2.3", "actorMaxUsd", "0.05", "model", "gemini-3.5-flash-lite"));
            var inputs = new ArrayList<Object>();
            for (int i = 0; i < 35; i++) {
                String fixture = loopback ? i == 2 ? "BenchSoftPartial" : i == 3 ? "BenchPrecision" : "BenchSuccess" : "Fixture";
                inputs.add(Map.of("url", "https://www.instagram.com/p/" + fixture + String.format("%03d", i) + "/",
                    "rightsReference", "synthetic-zero-call-fixture", "rightsExpiresAt", Instant.now().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString()));
            }
            Path manifest = privateDir.resolve("manifest.json"); write(manifest, inputs);
            var config = new LinkedHashMap<String, Object>(); config.put("targets", target); config.put("sessions", sessions);
            config.put("targetsOnly", targetsOnly);
            config.put("loopbackScenario", hardStop && !settled ? "hard-stop" : settled
                    ? args[0].substring("loopback-".length()) : "complete");
            config.put("sourceRoot", root.toString());
            if (loopback) {
                var paths = new ArrayList<String>();
                paths.add(Path.of("build/async-extraction-pilot/fixture/loopback-fixture.jar").toRealPath().toString());
                try (var jars = Files.list(Path.of("build/async-extraction-pilot/bundle"))) {
                    jars.filter(path -> path.toString().endsWith(".jar")).sorted()
                            .forEach(path -> paths.add(path.toAbsolutePath().toString()));
                }
                config.put("fixtureClasspath", String.join(java.io.File.pathSeparator, paths));
            }
            config.put("manifestPath", manifest.toString()); config.put("java", Path.of(System.getProperty("java.home"), "bin", "java").toRealPath().toString());
            config.put("bundle", Path.of("build/async-extraction-pilot/bundle").toRealPath().toString());
            config.put("plan", root.resolve("backend/src/test/resources/async-extraction-capacity/live-plan.json").toString());
            config.put("psql", fixturePsql(privateDir, postgres).toString());
            Path input = privateDir.resolve("input.json"); write(input, config);
            var node = new ProcessBuilder("node", root.resolve("backend/src/test/resources/async-extraction-capacity/"
                            + (loopback ? "pilot-loopback-smoke.mjs" : "pilot-runtime-smoke.mjs")).toString(), input.toString())
                    .inheritIO().start();
            if (!node.waitFor(loopback ? 180 : 100, TimeUnit.SECONDS)) { node.destroyForcibly(); throw new IllegalStateException("runtime smoke timeout"); }
            if (node.exitValue() != 0) throw new IllegalStateException("runtime smoke failed");
            System.out.println(targetsOnly ? "W1 disposable target preflight smoke passed."
                    : loopback ? "W1 core/two-JVM loopback pipeline smoke passed."
                    : "W1 two-JVM/auth/socket startup and no-grant provider-zero smoke passed.");
        } finally {
            try (var files = Files.walk(privateDir)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
    private static void write(Path path, Object value) throws Exception {
        Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.write(path, JSON.writeValueAsBytes(value));
    }
    private static String key() { byte[] bytes = new byte[32]; new java.security.SecureRandom().nextBytes(bytes); return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    /** Test-only transport bridge; the query still runs as the real runtime role over TCP. */
    private static Path fixturePsql(Path directory, PostgreSQLContainer postgres) throws Exception {
        Path docker = null;
        for (String entry : System.getenv("PATH").split(java.io.File.pathSeparator)) {
            Path candidate = Path.of(entry, "docker");
            if (Files.isExecutable(candidate)) { docker = candidate.toRealPath(); break; }
        }
        if (docker == null) throw new IllegalStateException("fixture Docker executable unavailable");
        var process = new ProcessBuilder(docker.toString(), "context", "inspect", "--format", "{{.Endpoints.docker.Host}}")
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (!process.waitFor(5, TimeUnit.SECONDS)) { process.destroyForcibly(); throw new IllegalStateException("fixture Docker context timeout"); }
        String endpoint = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
        if (process.exitValue() != 0 || !endpoint.startsWith("unix://")) throw new IllegalStateException("fixture Docker context unavailable");
        Path script = directory.resolve("psql");
        String body = "#!/bin/sh\n"
                + "test \"$PGHOST\" = 127.0.0.1 && test \"$PGPORT\" = " + postgres.getMappedPort(5432)
                + " && test \"$PGDATABASE\" = pinpop && test \"$PGUSER\" = pinpop_auth_runtime || exit 9\n"
                + "exec " + quote(docker.toString()) + " --host " + quote(endpoint) + " exec -i"
                + " -e PGHOST=127.0.0.1 -e PGPORT=5432 -e PGDATABASE -e PGUSER -e PGPASSWORD"
                + " -e PGPASSFILE -e PGSSLMODE -e PGGSSENCMODE -e PGCONNECT_TIMEOUT -e PGAPPNAME -e PGOPTIONS "
                + quote(postgres.getContainerId()) + " psql \"$@\"\n";
        Files.createFile(script, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Files.writeString(script, body); return script;
    }
    private static String quote(String value) { return "'" + value.replace("'", "'\\''") + "'"; }
    private static int port() throws Exception { try (var socket = new ServerSocket(0)) { return socket.getLocalPort(); } }
    private AsyncExtractionPilotSmoke() { }
}
