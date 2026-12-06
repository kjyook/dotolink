package com.pinpop.myhome.bootstrap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.myhome.api.MyHomeWire;
import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.service.*;
import com.pinpop.myhome.infrastructure.JdbcMyHomeStore;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

/** Loopback HTTP -> real composition -> the sole least-privilege pool -> disposable PostgreSQL 18. */
class MyHomeStorageIntegrationTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String PASSWORD = UUID.randomUUID().toString();
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    static PostgreSQLContainer postgres;
    static ConfigurableApplicationContext context;
    static JdbcClient admin, jdbc;
    static DataSource migrator;
    static String base;
    UUID owner;

    @BeforeAll static void start() throws Exception { start(43); }
    static void start(int target) throws Exception {
        postgres = new PostgreSQLContainer(com.pinpop.savedplacecard.integration.MapVisitPostgresFixture.vectorImage()).withDatabaseName("pinpop")
            .withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString()).withEnv("PINPOP_AUTH_DB_PASSWORD", PASSWORD);
        postgres.start();
        var source = new DriverManagerDataSource(url(), postgres.getUsername(), postgres.getPassword());
        migrator = source;
        admin = JdbcClient.create(source);
        // Use actual V1..target Flyway transactions/checksums, including V38's SET LOCAL bounds.
        migrate(target);
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..", "infra", "postgresql", "runtime", "provision-auth-runtime.sql")), "/tmp/provision.sql");
        var provisioned = postgres.execInContainer("psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision.sql");
        assertThat(provisioned.getExitCode()).withFailMessage(provisioned.getStderr()).isZero();
        admin.sql("UPDATE pinpop.myhome_release SET cutover_at=now()-interval '1 day'").update();
        context = startApi(properties());
        jdbc = context.getBean("authJdbcClient", JdbcClient.class);
        base = "http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port") + "/api/v1/me/home";
    }
    /** Real Flyway on the same disposable database; a later call upgrades it in place. */
    static void migrate(int target) {
        try (var flyway = new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
            .withNetworkMode("container:" + postgres.getContainerId())
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/sql").toAbsolutePath()), "/flyway/sql")
            .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop", "-user=" + postgres.getUsername(),
                "-password=" + postgres.getPassword(), "-outOfOrder=false", "-cleanDisabled=true", "-target=" + target, "migrate")
            .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy()
                .withTimeout(Duration.ofSeconds(90)))) { flyway.start(); }
        assertThat(admin.sql("SELECT version::int FROM public.flyway_schema_history WHERE success ORDER BY installed_rank")
            .query(Integer.class).list()).containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1,target).boxed().toList());
    }
    @AfterAll static void stop() { if (context != null) context.close(); if (postgres != null) postgres.stop(); }
    @BeforeEach void seed() {
        admin.sql("DELETE FROM pinpop.auth_users").update();
        owner = user();
    }
    static UUID user() {
        UUID id = UUID.randomUUID();
        admin.sql("INSERT INTO pinpop.auth_users(id,status,created_at,updated_at) VALUES (:id,'ACTIVE',now(),now())").param("id", id).update();
        return id;
    }
    @Test void solePoolReadinessBootstrapAndOwnerIsolation() throws Exception {
        assertThat(context.getBeanNamesForType(DataSource.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(JdbcTransactionManager.class)).hasSize(1);
        assertThat(context.getBean("postgresqlAuthHealthIndicator", HealthIndicator.class).health().getStatus()).isEqualTo(Status.UP);
        assertThat(new MyHomeCatalogReadiness(jdbc).isReady()).isTrue();
        var first = get(owner, ""); var again = get(owner, "");
        assertThat(first.statusCode()).isEqualTo(200); assertThat(again.statusCode()).isEqualTo(200);
        var state = JSON.readTree(first.body());
        assertThat(state.get("customization").get("revision").longValue()).isZero();
        assertThat(state.get("wallet").get("balance").longValue()).isEqualTo(100);
        assertThat(state.get("ownedItemIds").size()).isEqualTo(2);
        assertThat(state.get("quests").size()).isEqualTo(6);
        assertThat(state.get("syncPending").booleanValue()).isFalse();
        assertThat(count("ledger", owner)).isEqualTo(1);
        UUID other = user();
        assertThat(get(other, "/catalog").statusCode()).isEqualTo(200);
        assertThat(count("account", other)).isZero();
        assertThat(put(other, body(UUID.randomUUID(), 0)).statusCode()).isEqualTo(200);
        assertThat(revision(owner)).isZero(); assertThat(revision(other)).isEqualTo(1);
        assertThat(first.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(first.headers().firstValue("Set-Cookie")).isEmpty();
    }
    @Test void strictHttpRejectsBeforeBootstrapOrReceipt() throws Exception {
        String valid = body(UUID.randomUUID(), 0);
        for (String invalid : List.of(
                valid.replace("\"requestId\":", "\"ownerId\":\"" + owner + "\",\"requestId\":"),
                valid.replace("\"bodyId\":", "\"accessoryId\":null,\"bodyId\":"),
                valid.replace("\"resting\":", "\"oldSlot\":null,\"resting\":"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":0,\"expectedRevision\":0"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":9007199254740992"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":-1"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":0.5"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":1.0000000000000000001"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":9007199254740990.5"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":9007199254740991.1"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":1e-400"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":1e999999999"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":-0"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":-0.0"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":-0e3"),
                valid.replace("\"expectedRevision\":0", "\"expectedRevision\":\"0\""),
                valid.replace("body.acorn", " "), valid + "{}", "[]", "null", "{}")) {
            assertThat(put(owner, invalid).statusCode()).as(invalid).isEqualTo(400);
            assertThat(count("account", owner)).isZero(); assertThat(count("request", owner)).isZero();
        }
        assertThat(send(owner, "PUT", "/customization", new byte[]{(byte) 0xff}, Map.of()).statusCode()).isEqualTo(400);
        assertThat(put(owner, valid + " ".repeat(8193)).statusCode()).isEqualTo(413);
        assertThat(send(owner, "PUT", "/customization?owner=x", valid.getBytes(StandardCharsets.UTF_8), Map.of()).statusCode()).isEqualTo(400);
        assertThat(send(owner, "PUT", "/customization", valid.getBytes(StandardCharsets.UTF_8), Map.of("Content-Encoding", "gzip")).statusCode()).isEqualTo(400);
        assertThat(send(owner, "PUT", "/customization", valid.getBytes(StandardCharsets.UTF_8), Map.of("Content-Type", "text/plain")).statusCode()).isEqualTo(400);
        assertThat(put(owner, valid.replace("\"resting\":null", "\"resting\":\"furniture.lamp\"")).statusCode()).isEqualTo(400);
        assertThat(count("account", owner)).isZero(); assertThat(count("request", owner)).isZero();
    }
    @Test void terminalErrorsReplayExactlyAndRequireFreshIdWhenChanged() throws Exception {
        UUID id = UUID.randomUUID(); String unknown = body(id, 0).replace("body.acorn", "body.excluded");
        var first = put(owner, unknown);
        assertThat(first.statusCode()).isEqualTo(404); assertCode(first, "ITEM_NOT_FOUND");
        assertThat(put(owner, unknown).body()).isEqualTo(first.body());
        assertThat(revision(owner)).isZero(); assertThat(count("inventory", owner)).isEqualTo(2);
        assertCode(put(owner, body(id, 0)), "IDEMPOTENCY_KEY_REUSED");
        assertThat(put(owner, body(UUID.randomUUID(), 0)).statusCode()).isEqualTo(200);
        assertThat(count("request", owner)).isEqualTo(2);
        var conflict = put(owner, body(UUID.randomUUID(), 0)); assertCode(conflict, "REVISION_CONFLICT");
        assertThat(JSON.readTree(conflict.body()).get("currentCustomization").get("revision").longValue()).isEqualTo(1);
        assertCode(put(owner, body(UUID.randomUUID(), 1).replace("body.acorn", "body.chestnut")), "ITEM_NOT_OWNED");
        assertCode(put(owner, body(UUID.randomUUID(), 1).replace("my-home-v3", "future-catalog")), "CATALOG_VERSION_UNSUPPORTED");
        assertThat(revision(owner)).isEqualTo(1);
    }
    @Test void uuidAndSemanticBodyCanonicalizationPreserveOriginalResponse() throws Exception {
        UUID id = UUID.randomUUID(); String canonical = body(id, 0);
        var first = put(owner, canonical.replace(id.toString(), id.toString().toUpperCase(Locale.ROOT)));
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(first.body()).get("requestId").stringValue()).isEqualTo(id.toString());
        assertThat(put(owner, canonical.replace("\"expectedRevision\":0", "\"expectedRevision\":0.0")).body()).isEqualTo(first.body());
        assertThat(put(owner, body(UUID.randomUUID(), 1)).statusCode()).isEqualTo(200);
        // Existing receipt bypasses today's encoder and catalog/release admission entirely.
        var noEncoder = new JdbcMyHomeStore(jdbc, result -> { throw new AssertionError("must not re-encode"); });
        var service = new MyHomeTransactions(new MyHomeStorageService(noEncoder), context.getBean(JdbcTransactionManager.class));
        admin.sql("UPDATE pinpop.myhome_release SET cutover_at=NULL").update();
        try {
            var replay = MyHomeWire.stored(service.customize(command(owner, id, 0)).representation());
            assertThat(replay.getStatusCode().value()).isEqualTo(first.statusCode());
            assertThat(new String(replay.getBody(), StandardCharsets.UTF_8)).isEqualTo(first.body());
        } finally { admin.sql("UPDATE pinpop.myhome_release SET cutover_at=now()-interval '1 day'").update(); }
        assertThat(revision(owner)).isEqualTo(2);
    }
    @Test void anotherOperationCannotReuseTheSameOwnerRequestIdAndRevisionCannotOverflow() throws Exception {
        UUID id = UUID.randomUUID();
        admin.sql("INSERT INTO pinpop.myhome_request(owner_id,request_id,operation,body_digest,terminal_status,terminal_body) VALUES (:owner,:id,'ATTENDANCE',:digest,200,'{}'::bytea)")
            .param("owner", owner).param("id", id).param("digest", MyHomeStorageService.digest(command(owner, id, 0))).update();
        assertCode(put(owner, body(id, 0)), "IDEMPOTENCY_KEY_REUSED");
        assertThat(count("account", owner)).isZero(); assertThat(count("request", owner)).isEqualTo(1);
        assertThat(get(owner, "").statusCode()).isEqualTo(200);
        admin.sql("UPDATE pinpop.myhome_account SET revision=9007199254740991 WHERE owner_id=:owner").param("owner", owner).update();
        assertCode(put(owner, body(UUID.randomUUID(), 9007199254740991L)), "HOME_UNAVAILABLE");
        assertThat(revision(owner)).isEqualTo(9007199254740991L); assertThat(count("request", owner)).isEqualTo(1);
    }
    @Test void concurrentReuseWithChangedBodyHasOneTerminalAndOneKeyConflict() throws Exception {
        get(owner, "");
        admin.sql("INSERT INTO pinpop.myhome_inventory(owner_id,item_id) VALUES(:owner,'outfit.clover-frog')").param("owner",owner).update();
        UUID id = UUID.randomUUID(); var barrier = new CyclicBarrier(2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = executor.submit(() -> { barrier.await(); return put(owner, body(id, 0)); });
            var b = executor.submit(() -> { barrier.await(); return put(owner, body(id, 0).replace("\"outfitId\":null", "\"outfitId\":\"outfit.clover-frog\"")); });
            var results = List.of(a.get(), b.get());
            assertThat(results.stream().map(HttpResponse::statusCode)).containsExactlyInAnyOrder(200, 409);
            assertCode(results.stream().filter(r -> r.statusCode() == 409).findFirst().orElseThrow(), "IDEMPOTENCY_KEY_REUSED");
        }
        assertThat(revision(owner)).isEqualTo(1); assertThat(count("request", owner)).isEqualTo(1);
    }
    @Test void simultaneousHttpWritesUseCompareAndSwap() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var barrier = new CyclicBarrier(2);
            var a = executor.submit(() -> { barrier.await(); return put(owner, body(UUID.randomUUID(), 0)); });
            var b = executor.submit(() -> { barrier.await(); return put(owner, body(UUID.randomUUID(), 0)); });
            assertThat(List.of(a.get().statusCode(), b.get().statusCode())).containsExactlyInAnyOrder(200, 409);
        }
        assertThat(revision(owner)).isEqualTo(1); assertThat(count("request", owner)).isEqualTo(2);
        assertThat(count("ledger", owner)).isEqualTo(1);
    }
    @Test void twoConnectionsMissBeforeLockButOnlyOneMutatesAndReplayIsFresh() throws Exception {
        UUID id = UUID.randomUUID(); var barrier = new CyclicBarrier(2);
        var store = new JdbcMyHomeStore(jdbc, terminal -> MyHomeWire.terminal(MyHomeMapping.decision(terminal)));
        var service = new MyHomeStorageService(store);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts = new ArrayList<Future<byte[]>>();
            for (int i = 0; i < 2; i++) attempts.add(executor.submit(() -> tx().execute(status -> {
                assertThat(store.receipt(owner, id)).isNull();
                await(barrier);
                return service.customize(command(owner, id, 0)).representation();
            })));
            assertThat(attempts.get(0).get(10, TimeUnit.SECONDS)).isEqualTo(attempts.get(1).get(10, TimeUnit.SECONDS));
        }
        assertThat(revision(owner)).isEqualTo(1); assertThat(count("request", owner)).isEqualTo(1); assertThat(count("ledger", owner)).isEqualTo(1);
    }
    @Test void rollbackAfterReceiptFailureAllowsWaitingRetryWithoutPartialBootstrap() throws Exception {
        UUID id = UUID.randomUUID(); var locked = new CountDownLatch(1); var retryMissed = new CountDownLatch(1);
        var broken = new JdbcMyHomeStore(jdbc, terminal -> { locked.countDown(); await(retryMissed); throw new IllegalStateException("synthetic encoder failure"); });
        var working = new JdbcMyHomeStore(jdbc, terminal -> MyHomeWire.terminal(MyHomeMapping.decision(terminal)));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> assertThatThrownBy(() -> tx().execute(s -> new MyHomeStorageService(broken).customize(command(owner, id, 0))))
                .isInstanceOf(IllegalStateException.class));
            await(locked);
            var retry = executor.submit(() -> tx().execute(s -> {
                assertThat(working.receipt(owner, id)).isNull(); retryMissed.countDown();
                return new MyHomeStorageService(working).customize(command(owner, id, 0));
            }));
            first.get(10, TimeUnit.SECONDS); assertThat(MyHomeWire.stored(retry.get(10, TimeUnit.SECONDS).representation()).getStatusCode().value()).isEqualTo(200);
        }
        assertThat(revision(owner)).isEqualTo(1); assertThat(count("request", owner)).isEqualTo(1); assertThat(count("ledger", owner)).isEqualTo(1);
    }
    @Test void receiptInsertFailureRollsBackBootstrapAndChange() throws Exception {
        admin.sql("ALTER TABLE pinpop.myhome_request ADD CONSTRAINT synthetic_failure CHECK (false) NOT VALID").update();
        try { assertCode(put(owner, body(UUID.randomUUID(), 0)), "HOME_UNAVAILABLE"); }
        finally { admin.sql("ALTER TABLE pinpop.myhome_request DROP CONSTRAINT synthetic_failure").update(); }
        assertThat(count("account", owner)).isZero(); assertThat(count("ledger", owner)).isZero(); assertThat(count("request", owner)).isZero();
        assertThat(put(owner, body(UUID.randomUUID(), 0)).statusCode()).isEqualTo(200);
    }
    @Test void ownerCascadeAndStalePrincipalNeverRecreateDeletedAccount() throws Exception {
        assertThat(get(owner, "").statusCode()).isEqualTo(200);
        assertThat(put(owner, body(UUID.randomUUID(), 0)).statusCode()).isEqualTo(200);
        admin.sql("DELETE FROM pinpop.auth_users WHERE id=:id").param("id", owner).update();
        assertCode(get(owner, ""), "AUTH_ACCOUNT_DISABLED");
        assertCode(put(owner, body(UUID.randomUUID(), 1)), "AUTH_ACCOUNT_DISABLED");
        for (String table : List.of("account", "wallet", "inventory", "ledger", "activity", "daily_reward", "quest", "request")) assertThat(count(table, owner)).isZero();
    }
    @Test void nativeOnlyAuthenticationAndPolicyChecksPrecedeBootstrap() throws Exception {
        var noAuth = HTTP.send(HttpRequest.newBuilder(URI.create(base)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertCode(noAuth, "AUTH_ACCESS_MISSING");
        assertCode(send(owner, "GET", "", new byte[0], Map.of("Cookie", "session=fixture")), "AUTH_CREDENTIAL_CONFLICT");
        assertCode(send(owner, "GET", "", new byte[0], Map.of("Authorization", "Bearer web")), "AUTH_CREDENTIAL_CONFLICT");
        assertCode(send(owner, "GET", "", new byte[0], Map.of("Authorization", "Bearer pending")), "AUTH_SESSION_CONFIRMATION_REQUIRED");
        assertCode(send(owner, "GET", "", new byte[0], Map.of("Authorization", "Bearer policy")), "AUTH_POLICY_ACCEPTANCE_REQUIRED");
        assertCode(send(owner, "GET", "", new byte[0], Map.of("Authorization", "Bearer invalid")), "AUTH_ACCESS_INVALID");
        assertThat(count("account", owner)).isZero();
    }
    @Test void disabledFeatureReturnsUnavailableWithoutBootstrapAndCapabilityOffCreatesNoPool() throws Exception {
        var settings = properties(); settings.put("pinpop.myhome.enabled", "false");
        try (var off = startApi(settings)) {
            assertThat(off.getBeanNamesForType(MyHomeStorageUseCase.class)).isEmpty();
            assertThat(off.getBeanNamesForType(com.pinpop.myhome.api.MyHomeController.class)).hasSize(1);
            assertDisabledRoutes(off, "HOME_UNAVAILABLE");
            assertThat(count("account", owner)).isZero();
        }
        settings.put("PINPOP_NATIVE_AUTH_ENABLED", "false");
        try (var nativeOff = startApi(settings)) {
            assertThat(nativeOff.getBeanNamesForType(com.pinpop.myhome.api.MyHomeController.class)).isEmpty();
            assertDisabledRoutes(nativeOff, "AUTH_CHANNEL_DISABLED");
            assertThat(count("account", owner)).isZero();
        }
        settings.put("pinpop.auth.enabled", "false"); settings.put("pinpop.auth.serving-enabled", "false");
        // A raw Native opt-in cannot activate handlers while effective auth is off.
        settings.put("PINPOP_NATIVE_AUTH_ENABLED", "true");
        settings.put("pinpop.auth.db.jdbc-url", "unreachable-fixture");
        try (var off = startApi(settings)) {
            assertThat(off.getBeanNamesForType(DataSource.class)).isEmpty();
            assertThat(off.getBeanNamesForType(JdbcClient.class)).isEmpty();
            assertThat(off.getBeanNamesForType(MyHomeStorageUseCase.class)).isEmpty();
            assertThat(off.getBeanNamesForType(com.pinpop.myhome.api.MyHomeController.class)).isEmpty();
            assertDisabledRoutes(off, "AUTH_DISABLED");
        }
    }
    private void assertDisabledRoutes(ConfigurableApplicationContext disabled, String code) throws Exception {
        String disabledBase = "http://127.0.0.1:" + disabled.getEnvironment().getProperty("local.server.port") + "/api/v1/me/home";
        for (String path : List.of("", "/catalog", "/customization")) {
            var request = HttpRequest.newBuilder(URI.create(disabledBase + path))
                .header("Authorization", "Bearer " + owner).header("Content-Type", "application/json");
            if (path.equals("/customization")) request.PUT(HttpRequest.BodyPublishers.ofString(body(UUID.randomUUID(), 0))); else request.GET();
            var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(path).isEqualTo(503); assertCode(response, code);
            assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        }
        var missing = HTTP.send(HttpRequest.newBuilder(URI.create(disabledBase)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(missing.statusCode()).isEqualTo(401); assertCode(missing, "AUTH_ACCESS_MISSING");
        var malformed = HTTP.send(HttpRequest.newBuilder(URI.create(disabledBase)).header("Authorization", "Bearer invalid+credential").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(malformed.statusCode()).isEqualTo(400); assertCode(malformed, "AUTH_CREDENTIAL_MALFORMED");
        var cookie = HTTP.send(HttpRequest.newBuilder(URI.create(disabledBase)).header("Authorization", "Bearer " + owner).header("Cookie", "session=fixture").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(cookie.statusCode()).isEqualTo(401); assertCode(cookie, "AUTH_CREDENTIAL_CONFLICT");
    }
    @Test void workerProfileNeverCreatesMyHomeGraphEvenWhenFlagIsTrue() {
        try (var worker = new SpringApplicationBuilder(PinpopBackendApplication.class, Stubs.class).web(WebApplicationType.SERVLET)
                .profiles("worker", "test").run("--server.port=0", "--pinpop.myhome.enabled=true")) {
            assertThat(worker.getBeanNamesForType(MyHomeStorageUseCase.class)).isEmpty();
            assertThat(worker.getBeanNamesForType(MyHomeAccessUseCase.class)).isEmpty();
            assertThat(worker.getBeanNamesForType(DataSource.class)).isEmpty();
        }
    }
    @Test void activationFailsClosedBeforeCutoverAndForMalformedFlag() {
        admin.sql("UPDATE pinpop.myhome_release SET cutover_at=NULL").update();
        try { assertThatThrownBy(() -> { try (var unexpected = startApi(properties())) { throw new AssertionError("unexpected activation"); } })
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("My Home readiness failed"); }
        finally { admin.sql("UPDATE pinpop.myhome_release SET cutover_at=now()-interval '1 day'").update(); }
        var invalid = properties(); invalid.put("pinpop.myhome.enabled", "TRUE");
        assertThatThrownBy(() -> { try (var unexpected = startApi(invalid)) { throw new AssertionError("unexpected activation"); } })
            .hasRootCauseMessage("Invalid My Home capability flag");
    }
    @Test void deletedOwnerWaitingBehindMutationCannotBeRecreated() throws Exception {
        var locked = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var deletion = executor.submit(() -> new TransactionTemplate(new JdbcTransactionManager(migrator)).execute(status -> {
                admin.sql("SELECT id FROM pinpop.auth_users WHERE id=:id FOR UPDATE").param("id", owner).query(UUID.class).single();
                locked.countDown(); await(release);
                admin.sql("DELETE FROM pinpop.auth_users WHERE id=:id").param("id", owner).update(); return null;
            }));
            await(locked);
            var saving = executor.submit(() -> put(owner, body(UUID.randomUUID(), 0)));
            release.countDown(); deletion.get(10, TimeUnit.SECONDS);
            assertCode(saving.get(10, TimeUnit.SECONDS), "AUTH_ACCOUNT_DISABLED");
        }
        assertThat(count("account", owner)).isZero(); assertThat(count("request", owner)).isZero();
    }
    @Test void readinessRejectsSchemaConstraintIndexAclAndCutoverDrift() {
        var check = new MyHomeCatalogReadiness(jdbc);
        assertThat(check.isReady()).isTrue();
        for (String mutation : List.of(
                "ALTER TABLE pinpop.myhome_wallet ADD COLUMN unexpected text",
                "ALTER TABLE pinpop.myhome_wallet DROP CONSTRAINT myhome_wallet_balance",
                "DROP INDEX pinpop.myhome_activity_pending",
                "ALTER TABLE pinpop.myhome_request DROP CONSTRAINT myhome_request_owner_id_fkey",
                "UPDATE pinpop.myhome_release SET cutover_at=NULL",
                "UPDATE public.flyway_schema_history SET success=false WHERE version='43'",
                "DELETE FROM public.flyway_schema_history WHERE version='43'")) {
            var transaction = new TransactionTemplate(new JdbcTransactionManager(migrator));
            transaction.execute(status -> {
                admin.sql("SET LOCAL search_path=pinpop,public").update(); admin.sql(mutation).update();
                assertThat(new MyHomeCatalogReadiness(admin).isReady()).as(mutation).isFalse();
                status.setRollbackOnly(); return null;
            });
        }
        admin.sql("GRANT UPDATE ON pinpop.myhome_request TO pinpop_auth_runtime").update();
        try { assertThat(context.getBean("postgresqlAuthHealthIndicator", HealthIndicator.class).health().getStatus()).isNotEqualTo(Status.UP); }
        finally { admin.sql("REVOKE UPDATE ON pinpop.myhome_request FROM pinpop_auth_runtime").update(); }
        assertThat(check.isReady()).isTrue();
    }
    static TransactionTemplate tx() {
        var tx = new TransactionTemplate(context.getBean(JdbcTransactionManager.class));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED); tx.setTimeout(8); return tx;
    }
    static void await(CyclicBarrier barrier) { try { barrier.await(5, TimeUnit.SECONDS); } catch (Exception e) { throw new AssertionError(e); } }
    static void await(CountDownLatch latch) { try { assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue(); } catch (InterruptedException e) { throw new AssertionError(e); } }
    static long count(String table, UUID owner) { return admin.sql("SELECT count(*) FROM pinpop.myhome_" + table + " WHERE owner_id=:id").param("id", owner).query(Long.class).single(); }
    static long revision(UUID owner) { return admin.sql("SELECT revision FROM pinpop.myhome_account WHERE owner_id=:id").param("id", owner).query(Long.class).single(); }
    static void assertCode(HttpResponse<String> response, String code) { assertThat(JSON.readTree(response.body()).get("code").stringValue()).isEqualTo(code); }
    static HttpResponse<String> get(UUID owner, String path) throws Exception { return send(owner, "GET", path, new byte[0], Map.of()); }
    static HttpResponse<String> put(UUID owner, String body) throws Exception { return send(owner, "PUT", "/customization", body.getBytes(StandardCharsets.UTF_8), Map.of()); }
    static HttpResponse<String> send(UUID owner, String method, String path, byte[] body, Map<String,String> extra) throws Exception {
        var headers = new HashMap<String,String>(); headers.put("Authorization", "Bearer " + owner); headers.put("Content-Type", "application/json"); headers.putAll(extra);
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10)).method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        headers.forEach(request::header); return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
    static String body(UUID id, long revision) {
        return "{\"requestId\":\"" + id + "\",\"catalogVersion\":\"my-home-v3\",\"expectedRevision\":" + revision + ",\"selection\":{\"bodyId\":\"body.acorn\",\"outfitId\":null,\"home\":{\"themeId\":\"theme.cozy\",\"slots\":{\"resting\":null,\"lighting\":null,\"greenery\":null,\"shelf\":null,\"floor\":null}}}}";
    }
    static MyHomeCommands.Customize command(UUID owner, UUID id, long revision) {
        return new MyHomeCommands.Customize(owner,id,"my-home-v3",revision,new MyHomeModels.Selection("body.acorn",null,
            new MyHomeModels.Home("theme.cozy",new MyHomeModels.Slots(null,null,null,null,null))),MyHomeModels.CatalogContract.MY_HOME_V3);
    }
    static String url() { return "jdbc:postgresql://127.0.0.1:" + postgres.getMappedPort(5432) + "/pinpop"; }
    static ConfigurableApplicationContext startApi(Map<String,String> values) {
        return new SpringApplicationBuilder(PinpopBackendApplication.class, Stubs.class).web(WebApplicationType.SERVLET).profiles("api", "test")
            .run(values.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new));
    }
    static Map<String,String> properties() {
        var values = new LinkedHashMap<String,String>();
        values.put("server.port", "0"); values.put("pinpop.auth.enabled", "true"); values.put("pinpop.auth.serving-enabled", "true");
        values.put("PINPOP_NATIVE_AUTH_ENABLED", "true"); values.put("pinpop.myhome.enabled", "true");
        values.put("pinpop.auth.db.jdbc-url", url()); values.put("pinpop.auth.db.username", "pinpop_auth_runtime"); values.put("pinpop.auth.db.password", PASSWORD);
        values.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://127.0.0.1:18080"); values.put("PINPOP_AUTH_TERMS_VERSION", "terms-v1"); values.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");
        values.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "test-admin-key");
        int marker = 1;
        for (String name : List.of("CREDENTIAL_DIGEST", "BINDING_HMAC", "LOGIN_ATTEMPT", "PII", "RETRY_ENVELOPE")) {
            byte[] material = new byte[32]; Arrays.fill(material, (byte) marker++);
            values.put("PINPOP_AUTH_" + name + "_KEYS", "fixture=" + Base64.getUrlEncoder().withoutPadding().encodeToString(material));
            values.put("PINPOP_AUTH_" + name + "_ACTIVE_KID", "fixture");
        }
        values.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        return values;
    }
    @TestConfiguration(proxyBeanMethods=false) static class Stubs {
        @Bean @Primary ConnectionFactory rabbit() {
            var factory = mock(ConnectionFactory.class); when(factory.createConnection()).thenReturn(mock(Connection.class)); return factory;
        }
        @Bean @Primary ResolveSessionUseCase testNativeSessionResolver() {
            return command -> {
                assertThat(command.source()).isEqualTo(ResolveSessionUseCase.CredentialSource.BEARER);
                String token = command.credential();
                if (token.equals("invalid")) throw new AuthSessionException(AuthSessionException.Code.AUTH_ACCESS_INVALID);
                UUID owner;
                try { owner = UUID.fromString(token); } catch (IllegalArgumentException special) { owner = UUID.randomUUID(); }
                return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(owner, UUID.randomUUID()),
                    token.equals("web") ? ResolveSessionUseCase.Channel.WEB : ResolveSessionUseCase.Channel.NATIVE,
                    token.equals("pending") ? ResolveSessionUseCase.State.PENDING_CONFIRMATION : ResolveSessionUseCase.State.ACTIVE, token.equals("policy"));
            };
        }
    }
}
