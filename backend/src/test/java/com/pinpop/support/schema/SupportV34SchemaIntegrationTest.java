package com.pinpop.support.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class SupportV34SchemaIntegrationTest {
    private static PostgreSQLContainer postgres;
    @BeforeAll static void start() throws Exception {
        postgres = new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop")
            .withUsername("pinpop_migrator").withPassword("fixture-only-password")
            .withEnv("PINPOP_AUTH_DB_PASSWORD", "runtime-fixture-password").withStartupTimeout(Duration.ofSeconds(45));
        postgres.start();
        var output = Files.createTempFile("pinpop-support-schema-", ".log");
        String sql = Path.of("../infra/postgresql/sql").toRealPath().toString();
        var process = new ProcessBuilder("docker", "run", "--rm", "--network", "container:" + postgres.getContainerId(),
            "-v", sql + ":/flyway/sql:ro", "flyway/flyway:13.0.0", "-url=jdbc:postgresql://127.0.0.1:5432/pinpop",
            "-user=pinpop_migrator", "-password=fixture-only-password", "-target=34", "migrate")
            .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        if (!process.waitFor(90, TimeUnit.SECONDS)) { process.destroyForcibly(); fail("Disposable schema migration timed out"); }
        assertThat(process.exitValue()).as("disposable migration; output: %s", output).isZero();
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/runtime/provision-auth-runtime.sql").toRealPath()), "/tmp/provision.sql");
        var provision = postgres.execInContainer("psql", "-X", "-v", "ON_ERROR_STOP=1", "-U", "pinpop_migrator", "-d", "pinpop", "-f", "/tmp/provision.sql");
        assertThat(provision.getExitCode()).as(provision.getStderr()).isZero();
        Files.deleteIfExists(output);
    }
    @AfterAll static void stop() { if (postgres != null) postgres.stop(); }
    private static Connection admin() throws SQLException { return connect("pinpop_migrator", "fixture-only-password"); }
    private static Connection runtime() throws SQLException { return connect("pinpop_auth_runtime", "runtime-fixture-password"); }
    private static Connection connect(String user, String password) throws SQLException {
        var connection = DriverManager.getConnection(postgres.getJdbcUrl(), user, password);
        try (var statement = connection.createStatement()) { statement.execute("SET statement_timeout='5s'"); }
        return connection;
    }
    private static UUID owner() throws Exception {
        UUID id = UUID.randomUUID();
        try (var c = admin(); var s = c.prepareStatement("INSERT INTO pinpop.auth_users(id,status,created_at,updated_at) VALUES (?,'ACTIVE',clock_timestamp(),clock_timestamp())")) {
            s.setObject(1,id);s.executeUpdate();
        }
        return id;
    }
    private static UUID ticket(Connection c, UUID owner) throws SQLException {
        UUID id = UUID.randomUUID();
        String number = "SUP-" + id.toString().replace("-", "").substring(0,12).toUpperCase(Locale.ROOT)
            .replace('0','G').replace('1','H').replace('8','I').replace('9','J');
        try (var s = c.prepareStatement("WITH t AS (SELECT clock_timestamp()::timestamptz(3) instant) INSERT INTO pinpop.support_tickets(id,ticket_number,owner_user_id,category,title,body,received_at,expires_at) SELECT ?,?,?,'BUG','합성 문의','합성 본문',instant,instant+interval '2160 hours' FROM t")) {
            s.setObject(1,id);s.setString(2,number);s.setObject(3,owner);s.executeUpdate();
        }
        return id;
    }
    private static void reply(Connection c, UUID ticket, String body) throws SQLException {
        try (var s=c.prepareStatement("INSERT INTO pinpop.support_replies(ticket_id,body,published_at) VALUES (?,?,clock_timestamp())")) {
            s.setObject(1,ticket);s.setString(2,body);s.executeUpdate();
        }
    }
    private static int backendPid(Connection c) throws SQLException {
        try(var s=c.createStatement();var rows=s.executeQuery("SELECT pg_backend_pid()")){rows.next();return rows.getInt(1);}
    }
    private static void awaitLock(int pid) throws Exception {
        try(var c=admin();var query=c.prepareStatement("SELECT wait_event_type FROM pg_stat_activity WHERE pid=?")) {
            query.setInt(1,pid);
            for(int i=0;i<100;i++) {
                try(var rows=query.executeQuery()){if(rows.next() && "Lock".equals(rows.getString(1)))return;}
                Thread.sleep(20);
            }
        }
        fail("Concurrent transaction did not reach the expected PostgreSQL lock");
    }
    @Test void competingRepliesHaveExactlyOneDurableWinner() throws Exception {
        UUID owner=owner(), ticket;
        try(var c=runtime()){ticket=ticket(c,owner);}
        try(var first=runtime();var second=runtime();var pool=Executors.newSingleThreadExecutor()) {
            first.setAutoCommit(false);second.setAutoCommit(false);
            reply(first,ticket,"첫 답변");int pid=backendPid(second);
            var attempt=pool.submit(()->{
                try {reply(second,ticket,"경쟁 답변");second.commit();return "unexpected-success";}
                catch(SQLException error){second.rollback();return error.getSQLState();}
            });
            awaitLock(pid);first.commit();assertThat(attempt.get(10,TimeUnit.SECONDS)).isEqualTo("23505");
            try(var c=admin();var s=c.prepareStatement("SELECT body FROM pinpop.support_replies WHERE ticket_id=?")) {
                s.setObject(1,ticket);try(var rows=s.executeQuery()){assertThat(rows.next()).isTrue();assertThat(rows.getString(1)).isEqualTo("첫 답변");assertThat(rows.next()).isFalse();}
            }
        }
    }
    @Test void ownerWithdrawalWaitsForSubmissionThenCascadesCommittedChildren() throws Exception {
        UUID owner=owner();
        try(var submission=runtime();var withdrawal=runtime();var pool=Executors.newSingleThreadExecutor()) {
            submission.setAutoCommit(false);withdrawal.setAutoCommit(false);
            try(var lock=submission.prepareStatement("SELECT id FROM pinpop.auth_users WHERE id=? FOR UPDATE")) {
                lock.setObject(1,owner);try(var rows=lock.executeQuery()){assertThat(rows.next()).isTrue();}
            }
            UUID ticket=ticket(submission,owner);reply(submission,ticket,"동시성 합성 답변");
            try(var insert=submission.prepareStatement("INSERT INTO pinpop.support_notification_outbox(id,ticket_id,next_attempt_at) VALUES (?,?,clock_timestamp())")) {
                insert.setObject(1,UUID.randomUUID());insert.setObject(2,ticket);insert.executeUpdate();
            }
            int pid=backendPid(withdrawal);
            var attempt=pool.submit(()->{
                try(var statement=withdrawal.prepareStatement("DELETE FROM pinpop.auth_users WHERE id=?")) {
                    statement.setObject(1,owner);int changed=statement.executeUpdate();withdrawal.commit();return changed;
                }
            });
            awaitLock(pid);submission.commit();assertThat(attempt.get(10,TimeUnit.SECONDS)).isEqualTo(1);
            try(var c=admin()) {
                for(String table:new String[]{"support_tickets","support_replies","support_notification_outbox"}) {
                    String column=table.equals("support_tickets")?"id":"ticket_id";
                    try(var statement=c.prepareStatement("SELECT count(*) FROM pinpop."+table+" WHERE "+column+"=?")) {
                        statement.setObject(1,ticket);try(var rows=statement.executeQuery()){rows.next();assertThat(rows.getInt(1)).isZero();}
                    }
                }
            }
        }
    }
}
