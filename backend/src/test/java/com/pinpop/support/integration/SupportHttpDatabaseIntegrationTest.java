package com.pinpop.support.integration;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.announcements.bootstrap.AnnouncementApiConfiguration;
import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.auth.bootstrap.operator.OperatorAuthorityConfiguration;
import com.pinpop.auth.bootstrap.security.AuthSecurityBootstrapConfiguration;
import com.pinpop.support.application.port.in.SupportUseCases;
import com.pinpop.support.bootstrap.*;
import com.pinpop.support.infrastructure.JdbcSupportStore;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.ImportSelector;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real loopback HTTP + the production Auth filter/one pool + disposable V34, with only session resolution substituted. */
class SupportHttpDatabaseIntegrationTest {
    static PostgreSQLContainer postgres;static ConfigurableApplicationContext context;static JdbcClient admin,runtime;static int port;
    static final Map<String,UUID> SUBJECTS=new ConcurrentHashMap<>();static final List<ResolveSessionUseCase.ResolveAccessCommand> AUTH=new CopyOnWriteArrayList<>();
    static final JsonMapper JSON=JsonMapper.builder().build();static final String CSRF="A".repeat(43);
    final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();
    @BeforeAll static void start() throws Exception {
        postgres=new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop").withUsername("pinpop_migrator").withPassword("fixture-only-password")
            .withEnv("PINPOP_AUTH_DB_PASSWORD","runtime-fixture-password").withStartupTimeout(Duration.ofSeconds(45));postgres.start();
        Path log=Files.createTempFile("support-http-migration-",".log");
        var migration=new ProcessBuilder("docker","run","--rm","--network","container:"+postgres.getContainerId(),"-v",Path.of("../infra/postgresql/sql").toRealPath()+":/flyway/sql:ro",
            "flyway/flyway:13.0.0","-url=jdbc:postgresql://127.0.0.1:5432/pinpop","-user=pinpop_migrator","-password=fixture-only-password","-target=34","migrate").redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertThat(migration.waitFor(90,TimeUnit.SECONDS)).as("disposable V34 migration deadline").isTrue();assertThat(migration.exitValue()).as("disposable migration log %s",log).isZero();
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/runtime/provision-auth-runtime.sql").toRealPath()),"/tmp/provision.sql");
        var provision=postgres.execInContainer("psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop","-f","/tmp/provision.sql");assertThat(provision.getExitCode()).as(provision.getStderr()).isZero();
        String jdbc="jdbc:postgresql://127.0.0.1:"+postgres.getMappedPort(5432)+"/pinpop";
        admin=JdbcClient.create(new DriverManagerDataSource(jdbc,"pinpop_migrator","fixture-only-password"));
        context=api(true,true,true,true,true);
        port=((WebServerApplicationContext)context).getWebServer().getPort();runtime=context.getBean(JdbcClient.class);Files.deleteIfExists(log);
    }
    static ConfigurableApplicationContext api(boolean notices,boolean owner,boolean ops,boolean writes,boolean authServing) {
        return api(notices,owner,ops,writes,authServing,false);
    }
    static ConfigurableApplicationContext api(boolean notices,boolean owner,boolean ops,boolean writes,boolean authServing,boolean delivery) {
        String jdbc="jdbc:postgresql://127.0.0.1:"+postgres.getMappedPort(5432)+"/pinpop";
        return new SpringApplicationBuilder(TestApplication.class).profiles("api").web(WebApplicationType.SERVLET).run(
            "--server.port=0","--server.address=127.0.0.1","--spring.main.banner-mode=off","--pinpop.auth.enabled=true","--pinpop.auth.serving-enabled="+authServing,
            "--PINPOP_WEB_PUBLIC_ORIGIN=http://localhost:3000","--PINPOP_AUTH_TERMS_VERSION=terms-v1","--PINPOP_AUTH_PRIVACY_VERSION=privacy-v1","--PINPOP_NATIVE_AUTH_ENABLED=true",
            "--pinpop.auth.db.jdbc-url="+jdbc,"--pinpop.auth.db.username=pinpop_auth_runtime","--pinpop.auth.db.password=runtime-fixture-password",
            "--pinpop.support.delivery-enabled="+delivery,"--pinpop.announcements.enabled="+notices,"--pinpop.support.enabled="+owner,"--pinpop.support.writes-enabled="+(owner&&writes),"--pinpop.support.ops-enabled="+ops,"--pinpop.support.ops-writes-enabled="+(ops&&writes));
    }
    @AfterAll static void stop() { if(context!=null) context.close();if(postgres!=null) postgres.stop(); }
    @BeforeEach void reset() {
        admin.sql("TRUNCATE pinpop.announcement_audit_events,pinpop.announcements,pinpop.auth_users CASCADE").update();
        admin.sql("UPDATE pinpop.support_delivery_control SET lease_token=NULL,lease_until=NULL,cooldown_until=NULL,maintenance_heartbeat_at=clock_timestamp(),last_successful_sweep_at=clock_timestamp() WHERE singleton_id=1").update();SUBJECTS.clear();AUTH.clear();
    }
    String user() { UUID id=UUID.randomUUID();admin.sql("INSERT INTO pinpop.auth_users(id,status,created_at,updated_at) VALUES(:id,'ACTIVE',clock_timestamp(),clock_timestamp())").param("id",id).update();String token="fixture-"+id;SUBJECTS.put(token,id);return token; }
    String operator(String... caps) { String token=user();for(String cap:caps) admin.sql("INSERT INTO pinpop.auth_operator_capabilities(user_id,capability,granted_at) VALUES(:id,:cap,clock_timestamp())").param("id",SUBJECTS.get(token)).param("cap",cap).update();return token; }
    String key() { return "support-v1."+System.currentTimeMillis()+"."+UUID.randomUUID(); }
    String body() { return "{\"schemaVersion\":1,\"category\":\"BUG\",\"title\":\"  합성 문의 😀  \",\"body\":\"첫째\\r\\n둘째\",\"diagnostics\":null}"; }
    HttpRequest.Builder request(String path,String token) { var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(8));if(token!=null)b.header("Authorization","Bearer "+token);return b; }
    HttpResponse<String> send(String method,String path,String token,String body,String key) throws Exception { return send(request(path,token),method,body,key); }
    HttpResponse<String> send(HttpRequest.Builder b,String method,String body,String key) throws Exception {
        if(key!=null)b.header("Idempotency-Key",key);if(body!=null)b.header("Content-Type","application/json");
        return http.send(b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    JsonNode json(HttpResponse<String> r) { return JSON.readTree(r.body()); }
    JsonNode created(String owner) throws Exception { var r=send("POST","/api/v1/support/tickets",owner,body(),key());assertThat(r.statusCode()).as(r.body()).isEqualTo(201);return json(r); }
    String ticketPath(JsonNode ticket) { return "/api/v1/support/tickets/"+ticket.get("ticketId").asString(); }
    String opsPath(JsonNode ticket) { return "/api/v1/ops/support/tickets/"+ticket.get("ticketId").asString(); }
    long count(String table) { return admin.sql("SELECT count(*) FROM pinpop."+table).query(Long.class).single(); }
    void featureError(HttpResponse<String> r,int status,String code) { assertThat(r.statusCode()).as(r.body()).isEqualTo(status);assertThat(json(r).propertyNames()).containsExactlyInAnyOrder("schemaVersion","code","field");assertThat(json(r).get("code").asString()).isEqualTo(code);assertThat(r.body().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(4096);assertThat(r.headers().firstValue("Cache-Control")).contains("no-store");assertThat(r.headers().firstValue("Referrer-Policy")).contains("no-referrer"); }
    @Test void sameKeyConvergesAcrossRealHttpAndOnlyOwnerCanRead() throws Exception {
        String owner=user(),other=user(),key=key();
        var first=send("POST","/api/v1/support/tickets",owner,body(),key);var replay=send("POST","/api/v1/support/tickets",owner,body(),key);
        assertThat(first.statusCode()).isEqualTo(201);assertThat(replay.body()).isEqualTo(first.body());assertThat(count("support_tickets")).isEqualTo(1);assertThat(count("support_notification_outbox")).isEqualTo(1);assertThat(count("support_mutation_receipts")).isEqualTo(1);
        JsonNode t=json(first);var detail=send("GET",ticketPath(t),owner,null,null);assertThat(detail.statusCode()).isEqualTo(200);assertThat(json(detail).get("title").asString()).isEqualTo("합성 문의 😀");assertThat(json(detail).get("body").asString()).isEqualTo("첫째\n둘째");assertThat(json(detail).get("reply").isNull()).isTrue();
        featureError(send("GET",ticketPath(t),other,null,null),404,"NOT_FOUND");featureError(send("GET","/api/v1/support/tickets/"+UUID.randomUUID(),other,null,null),404,"NOT_FOUND");
        featureError(send("POST","/api/v1/support/tickets",owner,body().replace("둘째","변경"),key),409,"IDEMPOTENCY_CONFLICT");
        assertThat(send("DELETE",ticketPath(t),owner,null,null).statusCode()).isEqualTo(401);assertThat(send("DELETE",opsPath(t),owner,null,null).statusCode()).isEqualTo(401);assertThat(count("support_tickets")).isEqualTo(1);
        assertThat(detail.body()).doesNotContain(SUBJECTS.get(owner).toString(),"ownerUserId","reviewedBy","replyActorId");
    }
    @Test void duplicateSubmissionAndCompetingRepliesAreSerializedAcrossActualTransactions() throws Exception {
        String owner=user(),op1=operator("support.manage"),op2=operator("support.manage"),key=key();
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->send("POST","/api/v1/support/tickets",owner,body(),key));var b=pool.submit(()->send("POST","/api/v1/support/tickets",owner,body(),key));
            var first=a.get(8,TimeUnit.SECONDS);var second=b.get(8,TimeUnit.SECONDS);assertThat(first.statusCode()).isEqualTo(201);assertThat(second.body()).isEqualTo(first.body());assertThat(count("support_tickets")).isEqualTo(1);
            String path=opsPath(json(first))+"/reply";String reply="{\"schemaVersion\":1,\"body\":\"운영팀 합성 답변\"}";
            var x=pool.submit(()->send("POST",path,op1,reply,key()));var y=pool.submit(()->send("POST",path,op2,reply,key()));
            assertThat(List.of(x.get(8,TimeUnit.SECONDS).statusCode(),y.get(8,TimeUnit.SECONDS).statusCode())).containsExactlyInAnyOrder(201,409);
        }
        assertThat(count("support_replies")).isEqualTo(1);assertThat(count("support_notification_outbox")).isEqualTo(1);
    }
    @Test void acknowledgementIsMonotoneAndReadReplyAndDeliveryDoNotAcknowledge() throws Exception {
        String owner=user(),op1=operator("support.manage"),op2=operator("support.manage");var t=created(owner);String path=opsPath(t),replyKey=key();
        assertThat(json(send("GET",path,op1,null,null)).get("review").get("state").asString()).isEqualTo("UNREVIEWED");
        var reply=send("POST",path+"/reply",op1,"{\"schemaVersion\":1,\"body\":\"답변\"}",replyKey);assertThat(reply.statusCode()).isEqualTo(201);
        assertThat(send("POST",path+"/reply",op1,"{\"schemaVersion\":1,\"body\":\"답변\"}",replyKey).body()).isEqualTo(reply.body());
        assertThat(json(send("GET",path,op1,null,null)).get("review").get("state").asString()).isEqualTo("UNREVIEWED");
        var a=send("POST",path+"/acknowledgement",op1,"{\"schemaVersion\":1}",key());var b=send("POST",path+"/acknowledgement",op2,"{\"schemaVersion\":1}",key());
        assertThat(a.statusCode()).isEqualTo(200);assertThat(b.body()).isEqualTo(a.body());var review=json(send("GET",path,op2,null,null)).get("review");assertThat(review.get("reviewedBy").asString()).isEqualTo(SUBJECTS.get(op1).toString());
        assertThat(admin.sql("SELECT count(*) FROM pinpop.support_audit_events WHERE action='ACKNOWLEDGE_TICKET'").query(Long.class).single()).isEqualTo(1);
        assertThat(count("support_notification_outbox")).isEqualTo(1);var ownerView=json(send("GET",ticketPath(t),owner,null,null));assertThat(ownerView.get("replyState").asString()).isEqualTo("REPLIED");assertThat(ownerView.get("reply").get("authorLabel").asString()).isEqualTo("운영팀");
    }
    @Test void capabilityIsFreshAndReadOnlyCapabilitiesCannotMutateOrProbeExistence() throws Exception {
        String owner=user(),reader=operator("support.read"),ordinary=user(),noticeOnly=operator("announcement.manage");var t=created(owner);
        assertThat(json(send("GET","/api/v1/ops/capabilities",ordinary,null,null)).get("capabilities").size()).isZero();
        assertThat(send("GET",opsPath(t),reader,null,null).statusCode()).isEqualTo(200);
        featureError(send("POST",opsPath(t)+"/reply",reader,"{\"schemaVersion\":1,\"body\":\"거절\"}",key()),403,"OPERATOR_FORBIDDEN");
        featureError(send("GET",opsPath(t),ordinary,null,null),403,"OPERATOR_FORBIDDEN");featureError(send("GET","/api/v1/ops/support/tickets/"+UUID.randomUUID(),ordinary,null,null),403,"OPERATOR_FORBIDDEN");featureError(send("GET",opsPath(t),noticeOnly,null,null),403,"OPERATOR_FORBIDDEN");
        admin.sql("UPDATE pinpop.auth_operator_capabilities SET revoked_at=clock_timestamp() WHERE user_id=:id").param("id",SUBJECTS.get(reader)).update();featureError(send("GET",opsPath(t),reader,null,null),403,"OPERATOR_FORBIDDEN");
    }
    @Test void actorDisableWinsReplayAndWrappedAuthFailureRetainsCookieCleanup() throws Exception {
        String owner=user(),key=key();var t=send("POST","/api/v1/support/tickets",owner,body(),key);assertThat(t.statusCode()).isEqualTo(201);
        admin.sql("UPDATE pinpop.auth_users SET status='SUSPENDED' WHERE id=:id").param("id",SUBJECTS.get(owner)).update();
        var bearer=send("POST","/api/v1/support/tickets",owner,body(),key);assertThat(bearer.statusCode()).isEqualTo(401);assertThat(json(bearer).get("code").asString()).isEqualTo("AUTH_ACCOUNT_DISABLED");assertThat(bearer.headers().allValues("Set-Cookie")).isEmpty();
        var cookie=request("/api/v1/support/tickets",null).header("Cookie","__Host-pinpop_access="+owner+"; __Host-pinpop_csrf="+CSRF).header("Origin","http://localhost:3000").header("Sec-Fetch-Site","same-origin").header("X-PinPop-CSRF",CSRF);
        var web=send(cookie,"POST",body(),key);assertThat(web.statusCode()).isEqualTo(401);assertThat(web.headers().allValues("Set-Cookie")).hasSize(5);assertThat(json(web).propertyNames()).containsExactlyInAnyOrder("type","title","status","code","retryable");assertThat(count("support_tickets")).isEqualTo(1);
    }
    @Test void webCsrfPolicyAndExactRawRouteAdmissionPrecedeFeatureDecode() throws Exception {
        String owner=user();var missing=send("POST","/api/v1/support/tickets?owner=secret",null,"not-json",null);assertThat(missing.statusCode()).isEqualTo(401);assertThat(AUTH).isEmpty();
        var csrf=send(request("/api/v1/support/tickets",null).header("Cookie","__Host-pinpop_access="+owner),"POST",body(),key());assertThat(csrf.statusCode()).isEqualTo(403);
        var conflict=send(request("/api/v1/support/tickets",owner).header("Cookie","ambient=x"),"POST",body(),key());assertThat(conflict.statusCode()).isEqualTo(401);
        var policy=send("POST","/api/v1/support/tickets","policy-"+owner,"broken-json",key());assertThat(policy.statusCode()).isEqualTo(403);assertThat(json(policy).get("code").asString()).isEqualTo("AUTH_POLICY_ACCEPTANCE_REQUIRED");
        var pending=send("GET","/api/v1/support/tickets","pending-"+owner,null,null);assertThat(pending.statusCode()).isEqualTo(403);
        int authCalls=AUTH.size();for(String path:List.of("/api/v1/support/tickets/one/extra","/api/v1/ops/support/tickets/one/reply/extra","/api/v1/support/tickets-extra")) assertThat(send("GET",path,owner,null,null).statusCode()).isEqualTo(401);assertThat(AUTH).hasSize(authCalls);assertThat(count("support_tickets")).isZero();
    }
    @Test void strictBodyMediaAndQueryFailuresAreSanitizedOverRealHttp() throws Exception {
        String owner=user();for(String bad:List.of(body()+"{}",body().replace("}",",\"ownerId\":\"secret\"}"),body().replace("\"title\":","\"title\":\"duplicate\",\"title\":"),body().replace("BUG","UNKNOWN"))) featureError(send("POST","/api/v1/support/tickets",owner,bad,key()),400,"INVALID_REQUEST");
        featureError(send("GET","/api/v1/support/tickets?pageSize=2&pageSize=3",owner,null,null),400,"INVALID_REQUEST");
        featureError(send("POST","/api/v1/support/tickets",owner," ".repeat(131073),key()),413,"PAYLOAD_TOO_LARGE");
        var unsupported=http.send(request("/api/v1/support/tickets",owner).header("Content-Type","text/plain").POST(HttpRequest.BodyPublishers.ofString(body())).build(),HttpResponse.BodyHandlers.ofString());featureError(unsupported,415,"UNSUPPORTED_MEDIA_TYPE");
        featureError(send(request("/api/v1/support/tickets",owner).header("Content-Encoding","gzip"),"POST",body(),key()),415,"UNSUPPORTED_MEDIA_TYPE");
        var malformed=http.send(request("/api/v1/support/tickets",owner).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofByteArray(new byte[]{(byte)0xc0,(byte)0xaf})).build(),HttpResponse.BodyHandlers.ofString());featureError(malformed,400,"INVALID_REQUEST");assertThat(count("support_tickets")).isZero();
    }
    @Test void quotaIsOwnerSerializedAndReplayConsumesNoSlot() throws Exception {
        String owner=user();String firstKey=key();assertThat(send("POST","/api/v1/support/tickets",owner,body(),firstKey).statusCode()).isEqualTo(201);
        for(int i=0;i<4;i++) created(owner);for(int i=0;i<3;i++) assertThat(send("POST","/api/v1/support/tickets",owner,body(),firstKey).statusCode()).isEqualTo(201);
        var limit=send("POST","/api/v1/support/tickets",owner,body(),key());featureError(limit,429,"RATE_LIMITED");assertThat(Long.parseLong(limit.headers().firstValue("Retry-After").orElseThrow())).isBetween(1L,3600L);assertThat(count("support_tickets")).isEqualTo(5);
    }
    @Test void maintenanceAdmissionOnlyBlocksFreshCreatesAndManualRetryIsClosedUntilW3() throws Exception {
        String owner=user(),op=operator("support.manage"),key=key();var original=send("POST","/api/v1/support/tickets",owner,body(),key);var t=json(original);
        admin.sql("UPDATE pinpop.support_delivery_control SET maintenance_heartbeat_at=clock_timestamp()-interval '6 minutes'").update();
        featureError(send("POST","/api/v1/support/tickets",owner,body(),key()),503,"TEMPORARILY_UNAVAILABLE");assertThat(send("POST","/api/v1/support/tickets",owner,body(),key).body()).isEqualTo(original.body());assertThat(send("GET",ticketPath(t),owner,null,null).statusCode()).isEqualTo(200);
        featureError(send("POST",opsPath(t)+"/notification-retries",op,"{\"schemaVersion\":1}",key()),503,"FEATURE_UNAVAILABLE");assertThat(count("support_notification_outbox")).isEqualTo(1);
    }
    @Test void lateFailureRollsBackTicketOutboxReceiptAndQuota() throws Exception {
        String owner=user(),key=key();
        admin.sql("CREATE FUNCTION pinpop.support_fixture_fail() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN RAISE EXCEPTION ''synthetic failure''; END'").update();
        admin.sql("CREATE TRIGGER support_fixture_fail BEFORE INSERT ON pinpop.support_mutation_receipts FOR EACH ROW EXECUTE FUNCTION pinpop.support_fixture_fail()").update();
        try { featureError(send("POST","/api/v1/support/tickets",owner,body(),key),503,"TEMPORARILY_UNAVAILABLE");assertThat(count("support_tickets")).isZero();assertThat(count("support_notification_outbox")).isZero();assertThat(count("support_audit_events")).isZero(); }
        finally { admin.sql("DROP TRIGGER support_fixture_fail ON pinpop.support_mutation_receipts").update();admin.sql("DROP FUNCTION pinpop.support_fixture_fail()").update(); }
        assertThat(send("POST","/api/v1/support/tickets",owner,body(),key).statusCode()).isEqualTo(201);
    }
    @Test void logicalExpiryPrecedesReplayAndParentSweepCascadesWithoutChildDeleteRights() throws Exception {
        String owner=user(),op=operator("support.manage"),key=key();var original=send("POST","/api/v1/support/tickets",owner,body(),key);var t=json(original);UUID id=UUID.fromString(t.get("ticketId").asString());
        assertThat(send("POST",opsPath(t)+"/reply",op,"{\"schemaVersion\":1,\"body\":\"보존 만료 합성 답변\"}",key()).statusCode()).isEqualTo(201);
        admin.sql("UPDATE pinpop.support_notification_outbox SET state='SENT',next_attempt_at=NULL,sent_at=clock_timestamp(),provider_message_id='12345' WHERE ticket_id=:id").param("id",id).update();
        admin.sql("WITH instant AS (SELECT clock_timestamp()::timestamptz(3) n) UPDATE pinpop.support_tickets SET received_at=n-interval '2161 hours',expires_at=n-interval '1 hour' FROM instant WHERE id=:id").param("id",id).update();
        featureError(send("GET",ticketPath(t),owner,null,null),404,"NOT_FOUND");featureError(send("POST",opsPath(t)+"/reply",op,"{\"schemaVersion\":1,\"body\":\"늦은 답변\"}",key()),404,"NOT_FOUND");featureError(send("POST","/api/v1/support/tickets",owner,body(),key),404,"NOT_FOUND");
        for(String table:List.of("announcements","support_replies","support_notification_outbox")) assertThatThrownBy(()->runtime.sql("DELETE FROM pinpop."+table+" WHERE false").update()).isInstanceOf(org.springframework.dao.DataAccessException.class);
        var tx=new TransactionTemplate(context.getBean(JdbcTransactionManager.class));var result=tx.execute(ignored->new JdbcSupportStore(runtime).sweep());assertThat(result.tickets()).isEqualTo(1);
        for(String table:List.of("support_tickets","support_replies","support_notification_outbox","support_mutation_receipts","support_audit_events")) assertThat(count(table)).isZero();
    }
    @Test void operatorWithdrawalPreservesOtherOwnersReplyAndReviewUntilOwnerCascade() throws Exception {
        String owner=user(),op=operator("support.manage"),otherOp=operator("support.manage");var t=created(owner);
        send("POST",opsPath(t)+"/reply",op,"{\"schemaVersion\":1,\"body\":\"보존되는 답변\"}",key());var ack=send("POST",opsPath(t)+"/acknowledgement",op,"{\"schemaVersion\":1}",key());
        admin.sql("DELETE FROM pinpop.auth_users WHERE id=:id").param("id",SUBJECTS.get(op)).update();var view=json(send("GET",opsPath(t),otherOp,null,null));
        assertThat(view.get("replyActorId").isNull()).isTrue();assertThat(view.get("review").get("reviewedBy").isNull()).isTrue();assertThat(view.get("review").get("reviewedAt")).isEqualTo(json(ack).get("reviewedAt"));assertThat(view.get("reply").get("authorLabel").asString()).isEqualTo("운영팀");
        admin.sql("DELETE FROM pinpop.auth_users WHERE id=:id").param("id",SUBJECTS.get(owner)).update();assertThat(count("support_tickets")).isZero();assertThat(count("support_replies")).isZero();assertThat(count("support_notification_outbox")).isZero();
    }
    @Test void noticeDraftPublicationConflictWithdrawalAndRepublicationKeepTheContract() throws Exception {
        String op=operator("announcement.manage"),owner=user(),createKey=key();String draft="{\"schemaVersion\":1,\"category\":\"GENERAL\",\"title\":\"합성 공지\",\"body\":\"본문\",\"pinned\":false,\"status\":\"DRAFT\"}";
        var created=send("POST","/api/v1/ops/announcements",op,draft,createKey);assertThat(created.statusCode()).as(created.body()).isEqualTo(201);assertThat(send("POST","/api/v1/ops/announcements",op,draft,createKey).body()).isEqualTo(created.body());String id=json(created).get("id").asString(),path="/api/v1/ops/announcements/"+id;
        assertThat(json(send("GET","/api/v1/announcements",null,null,null)).get("items").size()).isZero();featureError(send("GET","/api/v1/announcements/"+id,null,null,null),404,"NOT_FOUND");
        String publish=draft.replace("DRAFT","PUBLISHED").replace("}",",\"expectedRevision\":1}"),publishKey=key();var published=send("PATCH",path,op,publish,publishKey);assertThat(published.statusCode()).isEqualTo(200);assertThat(json(published).get("revision").asLong()).isEqualTo(2);
        var publicView=json(send("GET","/api/v1/announcements/"+id,null,null,null));String firstAt=publicView.get("publishedAt").asString();assertThat(publicView.get("body").asString()).isEqualTo("본문");
        featureError(send("PATCH",path,op,publish,key()),409,"REVISION_CONFLICT");assertThat(send("PATCH",path,op,publish,publishKey).body()).isEqualTo(published.body());featureError(send("PATCH",path,op,publish.replace("본문","변경"),publishKey),409,"IDEMPOTENCY_CONFLICT");
        featureError(send("PATCH",path,op,draft.replace("}",",\"expectedRevision\":2}"),key()),400,"INVALID_REQUEST");
        var withdrawn=send("PATCH",path,op,publish.replace("PUBLISHED","WITHDRAWN").replace(":1}",":2}"),key());assertThat(withdrawn.statusCode()).isEqualTo(200);featureError(send("GET","/api/v1/announcements/"+id,null,null,null),404,"NOT_FOUND");
        assertThat(send("PATCH",path,op,publish.replace(":1}",":3}"),key()).statusCode()).isEqualTo(200);assertThat(Instant.parse(json(send("GET","/api/v1/announcements/"+id,null,null,null)).get("publishedAt").asString())).isAfter(Instant.parse(firstAt));
        featureError(send("POST","/api/v1/ops/announcements",owner,draft,key()),403,"OPERATOR_FORBIDDEN");assertThat(send("DELETE",path,op,null,null).statusCode()).isEqualTo(401);
    }
    @Test void operatorNoticePageShrinksAtByteCapWithoutLosingItems() throws Exception {
        String op=operator("announcement.manage"),body="😀".repeat(10000);
        for(int i=0;i<10;i++) admin.sql("INSERT INTO pinpop.announcements(id,category,title,body,status) VALUES(:id,'GENERAL',:title,:body,'DRAFT')").param("id",UUID.randomUUID()).param("title","큰 공지 "+i).param("body",body).update();
        var first=send("GET","/api/v1/ops/announcements?pageSize=50",op,null,null);assertThat(first.statusCode()).as(first.body().substring(0,Math.min(200,first.body().length()))).isEqualTo(200);assertThat(first.body().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(262144);
        var a=json(first);assertThat(a.get("items").size()).isBetween(1,9);String cursor=a.get("nextCursor").asString();var b=json(send("GET","/api/v1/ops/announcements?pageSize=50&cursor="+cursor,op,null,null));
        var ids=new ArrayList<String>();for(var item:a.get("items"))ids.add(item.get("id").asString());for(var item:b.get("items"))ids.add(item.get("id").asString());assertThat(ids).hasSize(10).doesNotHaveDuplicates();assertThat(b.get("nextCursor").isNull()).isTrue();
    }
    @Test void readinessRejectsExcessDeleteAndPoolAndMetricsRemainPrivate() throws Exception {
        assertThat(context.getBeansOfType(DataSource.class)).hasSize(1);assertThat(context.getBeansOfType(org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler.class)).isEmpty();
        var guard=context.getBean(SupportDatabaseReadiness.class);guard.requireReady();admin.sql("GRANT DELETE ON pinpop.support_replies TO pinpop_auth_runtime").update();
        try { assertThatThrownBy(guard::requireReady).hasMessage("announcement/support database readiness failed"); } finally { admin.sql("REVOKE DELETE ON pinpop.support_replies FROM pinpop_auth_runtime").update(); }
        guard.requireReady();String owner=user();created(owner);assertThat(context.getBean(MeterRegistry.class).get("pinpop.support.unanswered").gauge().value()).isGreaterThanOrEqualTo(1);for(var meter:context.getBean(MeterRegistry.class).getMeters()) for(var tag:meter.getId().getTags()) assertThat(tag.getValue()).doesNotContain(owner,SUBJECTS.get(owner).toString(),"합성 문의");
        try(var c=context.getBean(DataSource.class).getConnection()) { assertThat(c.getNetworkTimeout()).isZero();assertThat(runtime.sql("SELECT current_setting('transaction_timeout')").query(String.class).single()).isEqualTo("0"); }
    }
    @Test void writeOffPreservesSuccessfulReplayButClosesNewMutations() throws Exception {
        String owner=user(),op=operator("support.manage","announcement.manage"),createKey=key(),replyKey=key(),ackKey=key();
        var created=send("POST","/api/v1/support/tickets",owner,body(),createKey);var t=json(created);
        String reply="{\"schemaVersion\":1,\"body\":\"단일 답변\"}";var published=send("POST",opsPath(t)+"/reply",op,reply,replyKey);var ack=send("POST",opsPath(t)+"/acknowledgement",op,"{\"schemaVersion\":1}",ackKey);
        try(var readOnly=api(true,true,true,false,true)) {
            int local=((WebServerApplicationContext)readOnly).getWebServer().getPort();
            java.util.function.BiFunction<String,String,HttpRequest.Builder> at=(path,token)->HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+local+path)).timeout(Duration.ofSeconds(8)).header("Authorization","Bearer "+token);
            assertThat(send(at.apply("/api/v1/support/tickets",owner),"POST",body(),createKey).body()).isEqualTo(created.body());
            assertThat(send(at.apply(opsPath(t)+"/reply",op),"POST",reply,replyKey).body()).isEqualTo(published.body());
            assertThat(send(at.apply(opsPath(t)+"/acknowledgement",op),"POST","{\"schemaVersion\":1}",ackKey).body()).isEqualTo(ack.body());
            featureError(send(at.apply("/api/v1/support/tickets",owner),"POST",body(),key()),503,"WRITE_DISABLED");
            featureError(send(at.apply(opsPath(t)+"/acknowledgement",op),"POST","{\"schemaVersion\":1}",key()),503,"WRITE_DISABLED");
            assertThat(send(at.apply(ticketPath(t),owner),"GET",null,null).statusCode()).isEqualTo(200);
        }
    }
    @Test void publicOnlyServingNeedsNoLoginProviderAndPrivateOffStillAuthenticatesFirst() throws Exception {
        String owner=user();int before=AUTH.size();
        try(var publicOnly=api(true,false,false,false,false)) {
            int local=((WebServerApplicationContext)publicOnly).getWebServer().getPort();
            var r=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+local+"/api/v1/announcements")).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertThat(r.statusCode()).as(r.body()).isEqualTo(200);assertThat(AUTH).hasSize(before);assertThat(publicOnly.getBeansOfType(DataSource.class)).hasSize(1);
        }
        try(var disabled=api(false,false,false,false,true)) {
            int local=((WebServerApplicationContext)disabled).getWebServer().getPort();
            var base=URI.create("http://127.0.0.1:"+local+"/api/v1/support/tickets");
            assertThat(http.send(HttpRequest.newBuilder(base).GET().build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
            featureError(http.send(HttpRequest.newBuilder(base).header("Authorization","Bearer "+owner).GET().build(),HttpResponse.BodyHandlers.ofString()),503,"FEATURE_UNAVAILABLE");
        }
    }
    @Test void receiptCleanupCannotTurnAnOldKeyIntoANewSubmission() throws Exception {
        String owner=user(),key=key();var t=json(send("POST","/api/v1/support/tickets",owner,body(),key));
        String old="support-v1."+(System.currentTimeMillis()-90000000)+"."+UUID.randomUUID();
        admin.sql("UPDATE pinpop.support_mutation_receipts SET idempotency_key=:key,issued_at=:issued,expires_at=:expires WHERE ticket_id=:id")
            .param("key",old).param("issued",java.time.OffsetDateTime.ofInstant(Instant.ofEpochMilli(Long.parseLong(old.substring(11,24))),java.time.ZoneOffset.UTC))
            .param("expires",java.time.OffsetDateTime.ofInstant(Instant.ofEpochMilli(Long.parseLong(old.substring(11,24))).plusSeconds(86400),java.time.ZoneOffset.UTC)).param("id",UUID.fromString(t.get("ticketId").asString())).update();
        new TransactionTemplate(context.getBean(JdbcTransactionManager.class)).executeWithoutResult(ignored->new JdbcSupportStore(runtime).sweep());assertThat(count("support_mutation_receipts")).isZero();
        featureError(send("POST","/api/v1/support/tickets",owner,body(),old),410,"IDEMPOTENCY_EXPIRED");assertThat(count("support_tickets")).isEqualTo(1);
    }
    @Test void revokeCommittedBeforeTheActorLockWinsAnOperatorMutation() throws Exception {
        String owner=user(),op=operator("support.manage");var t=created(owner);
        try(var lock=new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:"+postgres.getMappedPort(5432)+"/pinpop","pinpop_migrator","fixture-only-password").getConnection();var pool=Executors.newSingleThreadExecutor()) {
            lock.setAutoCommit(false);
            try(var st=lock.prepareStatement("SELECT id FROM pinpop.auth_users WHERE id=? FOR UPDATE")) { st.setObject(1,SUBJECTS.get(op));st.executeQuery().close(); }
            try(var st=lock.prepareStatement("UPDATE pinpop.auth_operator_capabilities SET revoked_at=clock_timestamp() WHERE user_id=?")) { st.setObject(1,SUBJECTS.get(op));st.executeUpdate(); }
            var response=pool.submit(()->send("POST",opsPath(t)+"/reply",op,"{\"schemaVersion\":1,\"body\":\"거절될 답변\"}",key()));
            awaitAnyRuntimeLock();lock.commit();featureError(response.get(8,TimeUnit.SECONDS),403,"OPERATOR_FORBIDDEN");assertThat(count("support_replies")).isZero();
        }
    }
    private void awaitAnyRuntimeLock() throws Exception {
        for(int i=0;i<40;i++) { if(admin.sql("SELECT EXISTS(SELECT 1 FROM pg_stat_activity WHERE usename='pinpop_auth_runtime' AND wait_event_type='Lock')").query(Boolean.class).single()) return;Thread.sleep(10); }
        fail("real runtime did not reach the expected subject lock");
    }
    @Test void deliveryWorkerWithReadySharedDatabaseStillRequiresItsProviderBinding() {
        String jdbc="jdbc:postgresql://127.0.0.1:"+postgres.getMappedPort(5432)+"/pinpop";
        assertThatThrownBy(()->new SpringApplicationBuilder(WorkerApplication.class).profiles("worker").web(WebApplicationType.NONE).run(
            "--spring.main.banner-mode=off","--pinpop.auth.enabled=true","--pinpop.support.delivery-enabled=true",
            "--pinpop.auth.db.jdbc-url="+jdbc,"--pinpop.auth.db.username=pinpop_auth_runtime","--pinpop.auth.db.password=runtime-fixture-password"))
            .satisfies(failure->{
                Throwable root=failure;while(root.getCause()!=null) root=root.getCause();
                assertThat(root).isInstanceOf(IllegalStateException.class).hasMessage("support delivery binding is not ready");
            });
    }
    @Test void workerInitialSweepIsBoundedSkipsLockedTicketsAndClearsBacklogWithoutDelivery() throws Exception {
        String owner=user();var live=created(owner);UUID ownerId=SUBJECTS.get(owner),notice=UUID.randomUUID();
        admin.sql("INSERT INTO pinpop.announcements(id,category,title,body,status) VALUES(:id,'GENERAL','정리 fixture','합성 본문','DRAFT')").param("id",notice).update();
        admin.sql("""
            WITH instant AS (SELECT clock_timestamp()::timestamptz(3) n)
            INSERT INTO pinpop.support_tickets(id,ticket_number,owner_user_id,category,title,body,received_at,expires_at)
            SELECT gen_random_uuid(),'SUP-AAAAAAAAAA'||chr(65+i/26)||chr(65+i%26),:owner,'BUG','만료 fixture','합성 본문',n-interval '2209 hours',n-interval '49 hours'
            FROM generate_series(0,100) s(i) CROSS JOIN instant
            """).param("owner",ownerId).update();
        admin.sql("""
            WITH instant AS (SELECT clock_timestamp()::timestamptz(3) n)
            INSERT INTO pinpop.support_mutation_receipts(id,actor_user_id,action,idempotency_key,request_fingerprint,issued_at,expires_at,ticket_id,response_status)
            SELECT gen_random_uuid(),:owner,'CREATE_TICKET','support-v1.'||(extract(epoch from n-interval '25 hours')*1000)::bigint||'.'||gen_random_uuid(),decode(repeat('00',32),'hex'),n-interval '25 hours',n-interval '1 hour',:ticket,201 FROM generate_series(1,101) CROSS JOIN instant
            """).param("owner",ownerId).param("ticket",UUID.fromString(live.get("ticketId").asString())).update();
        admin.sql("""
            WITH instant AS (SELECT clock_timestamp()::timestamptz(3) n)
            INSERT INTO pinpop.announcement_audit_events(id,announcement_id,action,revision,occurred_at,expires_at)
            SELECT gen_random_uuid(),:id,'CREATE_ANNOUNCEMENT',1,n-interval '2161 hours',n-interval '1 hour' FROM generate_series(1,101) CROSS JOIN instant
            """).param("id",notice).update();
        admin.sql("""
            WITH instant AS (SELECT clock_timestamp()::timestamptz(3) n)
            INSERT INTO pinpop.auth_operator_capability_audit(id,target_user_id,capability,action,execution_actor,occurred_at,expires_at)
            SELECT gen_random_uuid(),:owner,'support.read','GRANT','synthetic operator',n-interval '2161 hours',n-interval '1 hour' FROM generate_series(1,101) CROSS JOIN instant
            """).param("owner",ownerId).update();
        try(var lock=new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:"+postgres.getMappedPort(5432)+"/pinpop","pinpop_migrator","fixture-only-password").getConnection()) {
            lock.setAutoCommit(false);try(var st=lock.createStatement();var rows=st.executeQuery("SELECT id FROM pinpop.support_tickets WHERE expires_at<clock_timestamp() ORDER BY expires_at,id LIMIT 1 FOR UPDATE")) { assertThat(rows.next()).isTrue(); }
            String jdbc="jdbc:postgresql://127.0.0.1:"+postgres.getMappedPort(5432)+"/pinpop";
            try(var worker=new SpringApplicationBuilder(WorkerApplication.class).profiles("worker").web(WebApplicationType.NONE).run("--spring.main.banner-mode=off","--pinpop.auth.enabled=true","--pinpop.support.maintenance-enabled=true","--pinpop.auth.db.jdbc-url="+jdbc,"--pinpop.auth.db.username=pinpop_auth_runtime","--pinpop.auth.db.password=runtime-fixture-password")) {
                assertThat(worker.getBeansOfType(com.pinpop.support.api.SupportController.class)).isEmpty();assertThat(worker.getBeansOfType(DataSource.class)).hasSize(1);assertThat(worker.getBeansOfType(org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler.class)).hasSize(1);
                assertThat(count("support_tickets")).isEqualTo(2);assertThat(count("support_mutation_receipts")).isEqualTo(2);assertThat(count("announcement_audit_events")).isEqualTo(1);assertThat(count("auth_operator_capability_audit")).isEqualTo(1);
                featureError(send("POST","/api/v1/support/tickets",owner,body(),key()),503,"TEMPORARILY_UNAVAILABLE");assertThat(send("GET",ticketPath(live),owner,null,null).statusCode()).isEqualTo(200);
                lock.commit();var runner=worker.getBean(com.pinpop.support.worker.SupportMaintenanceRunner.class);runner.run();assertThat(runner.ready()).isTrue();assertThat(count("support_tickets")).isEqualTo(1);assertThat(count("support_mutation_receipts")).isEqualTo(1);assertThat(count("announcement_audit_events")).isZero();assertThat(count("auth_operator_capability_audit")).isZero();created(owner);
            }
        }
    }
    @Test void dailyLimitUsesTheDatabaseUtcWindow() throws Exception {
        String owner=user();
        admin.sql("""
            WITH instant AS (SELECT clock_timestamp()::timestamptz(3) n)
            INSERT INTO pinpop.support_tickets(id,ticket_number,owner_user_id,category,title,body,received_at,expires_at)
            SELECT gen_random_uuid(),'SUP-AAAAAAAAAAA'||chr(65+i),:owner,'BUG','일일 한도 fixture','본문',date_trunc('day',n AT TIME ZONE 'UTC') AT TIME ZONE 'UTC',
                (date_trunc('day',n AT TIME ZONE 'UTC') AT TIME ZONE 'UTC')+interval '2160 hours' FROM generate_series(0,19) s(i) CROSS JOIN instant
            """).param("owner",SUBJECTS.get(owner)).update();
        var response=send("POST","/api/v1/support/tickets",owner,body(),key());featureError(response,429,"RATE_LIMITED");
        long retry=Long.parseLong(response.headers().firstValue("Retry-After").orElseThrow());
        long now=runtime.sql("SELECT extract(epoch from clock_timestamp())::bigint").query(Long.class).single();long expected=86400-Math.floorMod(now,86400);
        assertThat(retry).isBetween(Math.max(1,expected-2),expected+2);assertThat(count("support_tickets")).isEqualTo(20);
    }
    @Test void ownerCursorAndOperatorFiltersAreBoundAndDoNotLeakOwners() throws Exception {
        String owner=user(),other=user(),op=operator("support.read");for(int i=0;i<3;i++) created(owner);created(other);
        var a=json(send("GET","/api/v1/support/tickets?pageSize=2",owner,null,null));assertThat(a.get("items").size()).isEqualTo(2);String cursor=a.get("nextCursor").asString();
        var b=json(send("GET","/api/v1/support/tickets?pageSize=2&cursor="+cursor,owner,null,null));assertThat(b.get("items").size()).isEqualTo(1);assertThat(b.get("nextCursor").isNull()).isTrue();
        var otherPage=json(send("GET","/api/v1/support/tickets?pageSize=2&cursor="+cursor,other,null,null));for(var row:otherPage.get("items")) for(var ours:a.get("items"))assertThat(row.get("ticketId")).isNotEqualTo(ours.get("ticketId"));
        var ops=json(send("GET","/api/v1/ops/support/tickets?pageSize=1&category=BUG",op,null,null));String opsCursor=ops.get("nextCursor").asString();
        featureError(send("GET","/api/v1/ops/support/tickets?pageSize=1&category=OTHER&cursor="+opsCursor,op,null,null),400,"INVALID_CURSOR");
        featureError(send("GET","/api/v1/support/tickets?cursor="+opsCursor,owner,null,null),400,"INVALID_CURSOR");
        String number=a.get("items").get(0).get("ticketNumber").asString();featureError(send("GET","/api/v1/ops/support/tickets?ticketNumber="+number+"&cursor="+opsCursor,op,null,null),400,"INVALID_REQUEST");
    }
    @Test void preparedRetryStoragePreservesOneEventAndClaimCountersAndCanReplayWhenDisabled() throws Exception {
        String owner=user(),op=operator("support.manage");var ticket=created(owner);UUID id=UUID.fromString(ticket.get("ticketId").asString());
        admin.sql("UPDATE pinpop.support_notification_outbox SET state='FAILED',next_attempt_at=NULL,last_failure='RETRY_EXHAUSTED' WHERE ticket_id=:id").param("id",id).update();
        var authority=context.getBean(com.pinpop.auth.application.port.in.operator.OperatorAuthority.class);var manager=context.getBean(JdbcTransactionManager.class);
        var core=new com.pinpop.support.application.service.SupportService(new JdbcSupportStore(runtime),authority,()->true,()->true,()->true,()->true,()->true);
        SupportUseCases service=new SupportTransactions(core,manager,runtime,null);var actor=new SupportUseCases.Actor(SUBJECTS.get(op));var key=new SupportUseCases.Key(key());
        var result=service.retryNotification(actor,id,key);assertThat(result.attemptNumber()).isEqualTo(1);
        assertThat(runtime.sql("SELECT state FROM pinpop.support_notification_outbox WHERE ticket_id=:id").param("id",id).query(String.class).single()).isEqualTo("PENDING");
        assertThat(runtime.sql("SELECT attempts+manual_attempts FROM pinpop.support_notification_outbox WHERE ticket_id=:id").param("id",id).query(Integer.class).single()).isZero();assertThat(count("support_notification_outbox")).isEqualTo(1);
        var offCore=new com.pinpop.support.application.service.SupportService(new JdbcSupportStore(runtime),authority,()->true,()->false,()->true,()->false,()->false);
        var off=new SupportTransactions(offCore,manager,runtime,null);assertThat(off.retryNotification(actor,id,key)).isEqualTo(result);
        assertThatThrownBy(()->service.retryNotification(actor,id,new SupportUseCases.Key(key()))).isInstanceOfSatisfying(SupportUseCases.Failure.class,f->assertThat(f.code()).isEqualTo(SupportUseCases.Code.NOTIFICATION_RETRY_NOT_ALLOWED));
        admin.sql("UPDATE pinpop.support_notification_outbox SET state='FAILED',next_attempt_at=NULL,last_attempt_at=clock_timestamp() WHERE ticket_id=:id").param("id",id).update();
        assertThatThrownBy(()->service.retryNotification(actor,id,new SupportUseCases.Key(key()))).isInstanceOfSatisfying(SupportUseCases.Failure.class,f->{assertThat(f.code()).isEqualTo(SupportUseCases.Code.RATE_LIMITED);assertThat(f.retryAfterSeconds()).isBetween(1L,60L);});
    }
    @Test void subjectLockDeadlineFailsWithinUseCaseBoundAndDoesNotConsumeTheKey() throws Exception {
        String owner=user(),key=key();
        try(var lock=new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:"+postgres.getMappedPort(5432)+"/pinpop","pinpop_migrator","fixture-only-password").getConnection();var pool=Executors.newSingleThreadExecutor()) {
            lock.setAutoCommit(false);try(var st=lock.prepareStatement("SELECT id FROM pinpop.auth_users WHERE id=? FOR UPDATE")) { st.setObject(1,SUBJECTS.get(owner));st.executeQuery().close(); }
            long started=System.nanoTime();var response=pool.submit(()->send("POST","/api/v1/support/tickets",owner,body(),key));awaitAnyRuntimeLock();featureError(response.get(5,TimeUnit.SECONDS),503,"TEMPORARILY_UNAVAILABLE");
            assertThat(Duration.ofNanos(System.nanoTime()-started)).isLessThan(Duration.ofSeconds(5));assertThat(count("support_tickets")).isZero();lock.commit();
        }
        assertThat(send("POST","/api/v1/support/tickets",owner,body(),key).statusCode()).isEqualTo(201);
    }
    @Test void statementDeadlineRollsBackTheWholeMutationAndTheSharedPoolRecovers() throws Exception {
        String owner=user(),key=key();
        admin.sql("CREATE FUNCTION pinpop.support_fixture_slow() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN PERFORM pg_sleep(2.5); RETURN NEW; END'").update();admin.sql("CREATE TRIGGER support_fixture_slow BEFORE INSERT ON pinpop.support_tickets FOR EACH ROW EXECUTE FUNCTION pinpop.support_fixture_slow()").update();
        try { long start=System.nanoTime();featureError(send("POST","/api/v1/support/tickets",owner,body(),key),503,"TEMPORARILY_UNAVAILABLE");assertThat(Duration.ofNanos(System.nanoTime()-start)).isLessThan(Duration.ofSeconds(5));assertThat(count("support_tickets")).isZero();assertThat(count("support_mutation_receipts")).isZero(); }
        finally { admin.sql("DROP TRIGGER support_fixture_slow ON pinpop.support_tickets").update();admin.sql("DROP FUNCTION pinpop.support_fixture_slow()").update(); }
        assertThat(send("POST","/api/v1/support/tickets",owner,body(),key).statusCode()).isEqualTo(201);
    }

    private com.pinpop.support.application.port.out.SupportDeliveryStore deliveryStore() {
        return new com.pinpop.support.bootstrap.SupportDeliveryTransactions(runtime,context.getBean(JdbcTransactionManager.class));
    }
    private com.pinpop.support.application.port.in.SupportDeliveryUseCase delivery(com.pinpop.support.application.port.out.SupportNotificationPort notification) {
        return new com.pinpop.support.application.service.SupportDeliveryService(deliveryStore(),notification);
    }
    private com.pinpop.support.application.port.out.SupportDeliveryStore.Candidate event(UUID ticket) {
        return new com.pinpop.support.application.port.out.SupportDeliveryStore.Candidate(admin.sql("SELECT id FROM pinpop.support_notification_outbox WHERE ticket_id=:ticket").param("ticket",ticket).query(UUID.class).single(),ticket);
    }
    private String deliveryState(UUID ticket) { return admin.sql("SELECT state FROM pinpop.support_notification_outbox WHERE ticket_id=:id").param("id",ticket).query(String.class).single(); }
    private int attempts(UUID ticket) { return admin.sql("SELECT attempts FROM pinpop.support_notification_outbox WHERE ticket_id=:id").param("id",ticket).query(Integer.class).single(); }
    private void dueAgain(UUID ticket) { admin.sql("UPDATE pinpop.support_notification_outbox SET next_attempt_at=clock_timestamp()-interval '1 second' WHERE ticket_id=:id AND state='PENDING'").param("id",ticket).update(); }
    private void oldAttempt(UUID ticket) { admin.sql("UPDATE pinpop.support_notification_outbox SET last_attempt_at=clock_timestamp()-interval '61 seconds' WHERE ticket_id=:id").param("id",ticket).update(); }
    static final class DeliveryStub implements AutoCloseable {
        final com.sun.net.httpserver.HttpServer server;
        final java.util.concurrent.ExecutorService executor=Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());
        final java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicReference<Throwable> callbackFailure=new java.util.concurrent.atomic.AtomicReference<>();
        final List<String> methods=new CopyOnWriteArrayList<>();
        volatile int status=200;volatile String retry;volatile String body;volatile byte[] payload;volatile Runnable beforeReply=()->{};
        final com.pinpop.support.infrastructure.DiscordSupportNotification notification;
        DeliveryStub() throws Exception {
            server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
            server.createContext("/",e->{int ordinal=calls.incrementAndGet();methods.add(e.getRequestMethod());payload=e.getRequestBody().readAllBytes();
                try {beforeReply.run();if(retry!=null)e.getResponseHeaders().set("Retry-After",retry);e.getResponseHeaders().set("Content-Type","application/json");
                    byte[] response=(body!=null?body:"{\"id\":\""+(1000+ordinal)+"\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);e.sendResponseHeaders(status,response.length);e.getResponseBody().write(response);
                } catch(Throwable failure) {callbackFailure.compareAndSet(null,failure);} finally {e.close();}});server.start();
            var constructor=com.pinpop.support.infrastructure.DiscordSupportNotification.class.getDeclaredConstructor(URI.class,String.class);constructor.setAccessible(true);
            notification=constructor.newInstance(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/api/v10/webhooks/123456789/fixture-token?wait=true"),"https://ops.pinpop.test");
        }
        public void close() {notification.close();server.stop(0);executor.shutdownNow();}
    }
    @Test void realDeliveryRunsOutsideAllDatabaseLocksAndDoesNotAcknowledgeReplyOrSendCleanupRequests() throws Exception {
        String owner=user(),op=operator("support.manage");var ticket=created(owner);UUID id=UUID.fromString(ticket.get("ticketId").asString());
        try(var stub=new DeliveryStub()) {
            stub.beforeReply=()->{
                admin.sql("SELECT singleton_id FROM pinpop.support_delivery_control FOR UPDATE NOWAIT").query(Integer.class).single();
                admin.sql("SELECT id FROM pinpop.support_tickets WHERE id=:id FOR UPDATE NOWAIT").param("id",id).query(UUID.class).single();
                admin.sql("SELECT id FROM pinpop.support_notification_outbox WHERE ticket_id=:id FOR UPDATE NOWAIT").param("id",id).query(UUID.class).single();
            };
            var worker=delivery(stub.notification);var result=worker.tick(()->true);assertThat(result.attempted()).isEqualTo(1);assertThat(stub.callbackFailure.get()).isNull();
            assertThat(deliveryState(id)).isEqualTo("SENT");assertThat(attempts(id)).isEqualTo(1);assertThat(json(send("GET",opsPath(ticket),op,null,null)).get("review").get("state").asString()).isEqualTo("UNREVIEWED");
            String payload=new String(stub.payload,java.nio.charset.StandardCharsets.UTF_8);assertThat(payload).contains(ticket.get("ticketNumber").asString()).doesNotContain(SUBJECTS.get(owner).toString(),id.toString(),"fixture-token");
            var message=JSON.readTree(stub.payload);assertThat(message.get("embeds").size()).isEqualTo(1);var embed=message.get("embeds").get(0);
            assertThat(embed.get("title").asString()).isEqualTo("합성 문의 😀");assertThat(embed.get("description").asString()).isEqualTo("첫째\n둘째");
            assertThat(embed.get("url").asString()).isEqualTo("https://ops.pinpop.test/ops/support");
            assertThat(send("POST",opsPath(ticket)+"/reply",op,"{\"schemaVersion\":1,\"body\":\"단일 답변\"}",key()).statusCode()).isEqualTo(201);
            assertThat(send("GET",ticketPath(ticket),owner,null,null).statusCode()).isEqualTo(200);worker.tick(()->true);assertThat(stub.calls.get()).isEqualTo(1);assertThat(count("support_notification_outbox")).isEqualTo(1);
            assertThat(new String(stub.payload,java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("단일 답변");
            admin.sql("DELETE FROM pinpop.auth_users WHERE id=:id").param("id",SUBJECTS.get(owner)).update();worker.tick(()->true);
            assertThat(count("support_tickets")).isZero();assertThat(count("support_notification_outbox")).isZero();assertThat(stub.calls.get()).isEqualTo(1);assertThat(stub.methods).containsOnly("POST");
        }
    }
    @Test void actualDatabaseAndHttpEnforceSixAutomaticThenThreeSingleShotManualAttemptsAndReceiptReplay() throws Exception {
        String owner=user(),op=operator("support.manage");var ticket=created(owner);UUID id=UUID.fromString(ticket.get("ticketId").asString());
        try(var stub=new DeliveryStub();var api=api(true,true,true,true,true,true)) {
            stub.status=503;stub.body="{}";var worker=delivery(stub.notification);
            long[] delays={15,60,300,1800,7200};
            for(int i=0;i<6;i++) {
                assertThat(worker.tick(()->true).attempted()).isEqualTo(1);assertThat(attempts(id)).isEqualTo(i+1);
                assertThat(JSON.readTree(stub.payload).get("embeds").get(0).get("description").asString()).isEqualTo("첫째\n둘째");
                if(i<5) {
                    long delay=admin.sql("SELECT floor(extract(epoch FROM next_attempt_at-last_attempt_at))::bigint FROM pinpop.support_notification_outbox WHERE ticket_id=:id").param("id",id).query(Long.class).single();
                    assertThat(delay).isBetween(delays[i],delays[i]+5);dueAgain(id);
                }
            }
            assertThat(deliveryState(id)).isEqualTo("FAILED");worker.tick(()->true);assertThat(stub.calls.get()).isEqualTo(6);
            int local=((WebServerApplicationContext)api).getWebServer().getPort();String path=opsPath(ticket)+"/notification-retries";
            java.util.function.Function<String,HttpRequest.Builder> at=p->HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+local+p)).header("Authorization","Bearer "+op).timeout(Duration.ofSeconds(8));
            featureError(send(at.apply(path),"POST","{\"schemaVersion\":1}",key()),429,"RATE_LIMITED");
            for(int ordinal=1;ordinal<=3;ordinal++) {
                oldAttempt(id);String key=key();var queued=send(at.apply(path),"POST","{\"schemaVersion\":1}",key);
                assertThat(queued.statusCode()).as(queued.body()).isEqualTo(202);assertThat(json(queued).get("attemptNumber").asInt()).isEqualTo(ordinal);
                assertThat(send(at.apply(path),"POST","{\"schemaVersion\":1}",key).body()).isEqualTo(queued.body());assertThat(attempts(id)).isEqualTo(5+ordinal);
                assertThat(worker.tick(()->true).attempted()).isEqualTo(1);assertThat(deliveryState(id)).isEqualTo("FAILED");worker.tick(()->true);assertThat(stub.calls.get()).isEqualTo(6+ordinal);
                assertThat(JSON.readTree(stub.payload).get("embeds").get(0).get("title").asString()).isEqualTo("합성 문의 😀");
                assertThat(JSON.readTree(stub.payload).get("embeds").get(0).get("description").asString()).isEqualTo("첫째\n둘째");
                assertThat(admin.sql("SELECT manual_attempts FROM pinpop.support_notification_outbox WHERE ticket_id=:id").param("id",id).query(Integer.class).single()).isEqualTo(ordinal);
            }
            assertThat(attempts(id)).isEqualTo(9);oldAttempt(id);featureError(send(at.apply(path),"POST","{\"schemaVersion\":1}",key()),409,"NOTIFICATION_RETRY_NOT_ALLOWED");
            admin.sql("UPDATE pinpop.support_mutation_receipts SET issued_at=statement_timestamp()-interval '25 hours',expires_at=statement_timestamp()-interval '1 hour'").update();
            new TransactionTemplate(context.getBean(JdbcTransactionManager.class)).executeWithoutResult(ignored->new JdbcSupportStore(runtime).sweep());
            assertThat(count("support_mutation_receipts")).isZero();assertThat(admin.sql("SELECT count(*) FROM pinpop.support_audit_events WHERE action='RETRY_NOTIFICATION'").query(Long.class).single()).isEqualTo(3);
            featureError(send(at.apply(path),"POST","{\"schemaVersion\":1}",key()),409,"NOTIFICATION_RETRY_NOT_ALLOWED");assertThat(stub.calls.get()).isEqualTo(9);
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(3)).untilAsserted(()->assertThat(context.getBean(MeterRegistry.class).get("pinpop.support.delivery_failures").gauge().value()).isEqualTo(1));
            assertThat(send("GET",ticketPath(ticket),owner,null,null).statusCode()).isEqualTo(200);assertThat(send("POST",opsPath(ticket)+"/reply",op,"{\"schemaVersion\":1,\"body\":\"장애 중 답변\"}",key()).statusCode()).isEqualTo(201);
        }
    }
    @Test void realHttpSuccessAndTransientFailuresAreCountedBeforeAnyTerminalFailureExists() throws Exception {
        var registry=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        try(var stub=new DeliveryStub()) {
            var worker=new com.pinpop.support.application.service.SupportDeliveryService(deliveryStore(),new SupportDeliveryMetrics(stub.notification,registry));
            int ordinal=0;
            for(int status:new int[]{200,503,429}) {
                admin.sql("UPDATE pinpop.support_delivery_control SET cooldown_until=NULL").update();
                UUID id=UUID.fromString(created(user()).get("ticketId").asString());
                stub.status=status;stub.body=status==200?"{\"id\":\"123456\"}":status==429?"{\"retry_after\":120}":"{}";
                assertThat(worker.tick(()->true).attempted()).isEqualTo(1);
                assertThat(deliveryState(id)).isEqualTo(status==200?"SENT":"PENDING");
                String outcome=status==200?"success":"failure",failure=status==200?"none":status==503?"PROVIDER_5XX":"RATE_LIMITED";
                assertThat(registry.get("pinpop.support.delivery_results").tags("outcome",outcome,"failure",failure).counter().count()).isEqualTo(1);
                worker.tick(()->true);assertThat(stub.calls.get()).isEqualTo(++ordinal);
                assertThat(registry.get("pinpop.support.delivery_results").tags("outcome",outcome,"failure",failure).counter().count()).isEqualTo(1);
                assertThat(admin.sql("SELECT count(*) FROM pinpop.support_notification_outbox WHERE state='FAILED'").query(Long.class).single()).isZero();
                admin.sql("DELETE FROM pinpop.support_tickets WHERE id=:id").param("id",id).update();
            }
            assertThat(registry.getMeters()).hasSize(3);
        } finally {registry.close();}
    }
    @Test void long429CooldownIsNotShortenedToTheAutomaticDeadlineAndCoreReadsRemainAvailable() throws Exception {
        String owner=user(),op=operator("support.manage");var ticket=created(owner);UUID id=UUID.fromString(ticket.get("ticketId").asString());created(owner);
        try(var stub=new DeliveryStub()) {
            stub.status=429;stub.retry="172800.1";stub.body="{\"retry_after\":180000.01}";
            var worker=delivery(stub.notification);assertThat(worker.tick(()->true).attempted()).isEqualTo(1);
            long wait=admin.sql("SELECT ceil(extract(epoch FROM cooldown_until-clock_timestamp()))::bigint FROM pinpop.support_delivery_control").query(Long.class).single();assertThat(wait).isBetween(180000L,180001L);
            assertThat(deliveryState(id)).isEqualTo("FAILED");assertThat(count("support_notification_outbox")).isEqualTo(2);worker.tick(()->true);assertThat(stub.calls.get()).isEqualTo(1);
            assertThat(send("GET",ticketPath(ticket),owner,null,null).statusCode()).isEqualTo(200);assertThat(send("GET",opsPath(ticket),op,null,null).statusCode()).isEqualTo(200);
        }
    }
    @Test void unrepresentableProviderWaitPermanentlySuspendsRatherThanTruncatingOrOverflowing() throws Exception {
        String owner=user();var ticket=created(owner);UUID id=UUID.fromString(ticket.get("ticketId").asString());
        try(var stub=new DeliveryStub()) {
            stub.status=429;stub.retry="1e30";stub.body="{}";var worker=delivery(stub.notification);worker.tick(()->true);
            assertThat(admin.sql("SELECT cooldown_until FROM pinpop.support_delivery_control").query(java.time.OffsetDateTime.class).single().toInstant()).isEqualTo(com.pinpop.support.application.service.SupportDeliveryService.SUSPENDED);
            assertThat(deliveryState(id)).isEqualTo("FAILED");worker.tick(()->true);assertThat(stub.calls.get()).isEqualTo(1);
        }
    }
    @Test void remoteSuccessWithLostLocalLeaseAllowsOneAutomaticReclaimButNeverAStaleSuccessOverwrite() throws Exception {
        String owner=user();var ticket=created(owner);UUID id=UUID.fromString(ticket.get("ticketId").asString());var candidate=event(id);
        var stale=new java.util.concurrent.atomic.AtomicReference<com.pinpop.support.application.port.out.SupportDeliveryStore.Row>();
        try(var stub=new DeliveryStub()) {
            stub.beforeReply=()->{if(stub.calls.get()==1) {
                stale.set(deliveryStore().transaction(s->{s.control();return s.lock(candidate).orElseThrow();}));
                admin.sql("UPDATE pinpop.support_notification_outbox SET lease_until=clock_timestamp()-interval '1 second' WHERE ticket_id=:id").param("id",id).update();
                admin.sql("UPDATE pinpop.support_delivery_control SET lease_until=clock_timestamp()-interval '1 second'").update();
            }};
            var worker=delivery(stub.notification);worker.tick(()->true);assertThat(deliveryState(id)).isEqualTo("IN_FLIGHT");assertThat(attempts(id)).isEqualTo(1);assertThat(stub.callbackFailure.get()).isNull();
            worker.tick(()->true);assertThat(deliveryState(id)).isEqualTo("SENT");assertThat(attempts(id)).isEqualTo(2);assertThat(stub.calls.get()).isEqualTo(2);
            boolean applied=deliveryStore().transaction(s->{var control=s.control().orElseThrow();s.lock(candidate);return s.transition(stale.get(),control.token(),true,"SENT",null,null,"9999");});assertThat(applied).isFalse();
            assertThat(admin.sql("SELECT provider_message_id FROM pinpop.support_notification_outbox WHERE ticket_id=:id").param("id",id).query(String.class).single()).isEqualTo("1002");assertThat(count("support_tickets")).isEqualTo(1);assertThat(count("support_notification_outbox")).isEqualTo(1);
        }
    }
    @Test void completionRetainsEachProviderOutcomeAcrossControlParentAndOutboxLockTimeouts() throws Exception {
        for (String relation : new String[]{"support_delivery_control","support_tickets","support_notification_outbox"}) for (int status : new int[]{200,400,429}) {
            admin.sql("UPDATE pinpop.support_delivery_control SET lease_token=NULL,lease_until=NULL,cooldown_until=NULL").update();
            UUID id=UUID.fromString(created(user()).get("ticketId").asString());
            try (var stub=new DeliveryStub();var pool=Executors.newSingleThreadExecutor();
                 var lock=new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:"+postgres.getMappedPort(5432)+"/pinpop","pinpop_migrator","fixture-only-password").getConnection()) {
                lock.setAutoCommit(false);stub.status=status;stub.body=status==200?"{\"id\":\"123456\"}":status==429?"{\"retry_after\":120}":"{}";
                var release=new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<?>>();
                stub.beforeReply=()->{
                    String sql=switch(relation) {
                        case "support_delivery_control" -> "SELECT singleton_id FROM pinpop.support_delivery_control WHERE singleton_id=1 FOR UPDATE";
                        case "support_tickets" -> "SELECT id FROM pinpop.support_tickets WHERE id=? FOR UPDATE";
                        default -> "SELECT id FROM pinpop.support_notification_outbox WHERE ticket_id=? FOR UPDATE";
                    };
                    try (var statement=lock.prepareStatement(sql)) {
                        if(!relation.equals("support_delivery_control"))statement.setObject(1,id);statement.executeQuery().close();
                        release.set(pool.submit(()->{Thread.sleep(1250);lock.commit();return null;}));
                    } catch(Exception failure) {throw new IllegalStateException("fixture lock failure");}
                };
                var worker=delivery(stub.notification);assertThat(worker.tick(()->true).attempted()).isEqualTo(1);release.get().get(3,TimeUnit.SECONDS);
                assertThat(stub.callbackFailure.get()).isNull();assertThat(stub.calls.get()).isEqualTo(1);assertThat(attempts(id)).isEqualTo(1);
                assertThat(deliveryState(id)).isEqualTo(status==200?"SENT":status==400?"FAILED":"PENDING");
                if(status==200)assertThat(admin.sql("SELECT provider_message_id FROM pinpop.support_notification_outbox WHERE ticket_id=:id").param("id",id).query(String.class).single()).isEqualTo("123456");
                if(status==400)assertThat(admin.sql("SELECT last_failure FROM pinpop.support_notification_outbox WHERE ticket_id=:id").param("id",id).query(String.class).single()).isEqualTo("PROVIDER_REJECTED");
                if(status==429)assertThat(admin.sql("SELECT cooldown_until>clock_timestamp()+interval '118 seconds' FROM pinpop.support_delivery_control").query(Boolean.class).single()).isTrue();
                worker.tick(()->true);assertThat(stub.calls.get()).isEqualTo(1);
                admin.sql("DELETE FROM pinpop.support_tickets WHERE id=:id").param("id",id).update();
            }
        }
    }
    @Test void interruptedCompletionIsDrainedBeforeAnyNextTickHttpWithoutReclaimingOrRepeatingTheRequest() throws Exception {
        for(int status:new int[]{200,400,429}) {
            admin.sql("UPDATE pinpop.support_delivery_control SET lease_token=NULL,lease_until=NULL,cooldown_until=NULL").update();
            UUID id=UUID.fromString(created(user()).get("ticketId").asString());var delegate=deliveryStore();var boundaries=new java.util.concurrent.atomic.AtomicInteger();
            com.pinpop.support.application.port.out.SupportDeliveryStore unavailable=new com.pinpop.support.application.port.out.SupportDeliveryStore() {
                public <T>T transaction(java.util.function.Function<Session,T> work) {
                    if(boundaries.incrementAndGet()==4) {Thread.currentThread().interrupt();throw new Unavailable();}
                    return delegate.transaction(work);
                }
            };
            try(var stub=new DeliveryStub()) {
                stub.status=status;stub.body=status==200?"{\"id\":\"654321\"}":status==429?"{\"retry_after\":120}":"{}";
                var registry=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
                var worker=new com.pinpop.support.application.service.SupportDeliveryService(unavailable,new SupportDeliveryMetrics(stub.notification,registry));
                try {assertThatThrownBy(()->worker.tick(()->true)).isInstanceOf(com.pinpop.support.application.port.in.SupportDeliveryUseCase.Unavailable.class);}
                finally {assertThat(Thread.interrupted()).isTrue();}
                assertThat(deliveryState(id)).isEqualTo("IN_FLIGHT");assertThat(stub.calls.get()).isEqualTo(1);assertThat(attempts(id)).isEqualTo(1);
                assertThat(registry.get("pinpop.support.delivery_results").counter().count()).isEqualTo(1);
                worker.tick(()->true);assertThat(stub.calls.get()).isEqualTo(1);assertThat(attempts(id)).isEqualTo(1);
                assertThat(registry.get("pinpop.support.delivery_results").counter().count()).as("completion retry never repeats the outbound result").isEqualTo(1);
                registry.close();
                assertThat(deliveryState(id)).isEqualTo(status==200?"SENT":status==400?"FAILED":"PENDING");
                if(status==429)assertThat(admin.sql("SELECT cooldown_until>clock_timestamp()+interval '118 seconds' FROM pinpop.support_delivery_control").query(Boolean.class).single()).isTrue();
                admin.sql("DELETE FROM pinpop.support_tickets WHERE id=:id").param("id",id).update();
            }
        }
    }
    @Test void aCrashedManualClaimConsumesItsOnlyAttemptAndNeverFallsBackToAnAutomaticCycle() throws Exception {
        String owner=user(),op=operator("support.manage");var ticket=created(owner);UUID id=UUID.fromString(ticket.get("ticketId").asString());
        admin.sql("UPDATE pinpop.support_notification_outbox SET state='FAILED',next_attempt_at=NULL,attempts=6,last_attempt_at=clock_timestamp()-interval '61 seconds',last_failure='RETRY_EXHAUSTED' WHERE ticket_id=:id").param("id",id).update();
        var core=new com.pinpop.support.application.service.SupportService(new JdbcSupportStore(runtime),context.getBean(com.pinpop.auth.application.port.in.operator.OperatorAuthority.class),()->true,()->true,()->true,()->true,()->true);
        var api=new SupportTransactions(core,context.getBean(JdbcTransactionManager.class),runtime,null);api.retryNotification(new SupportUseCases.Actor(SUBJECTS.get(op)),id,new SupportUseCases.Key(key()));
        deliveryStore().transaction(s->{s.control();var row=s.lock(event(id)).orElseThrow();UUID global=UUID.randomUUID();assertThat(s.takeControl(global,s.now().plusSeconds(30))).isTrue();assertThat(s.claim(row,global,UUID.randomUUID(),s.now().plusSeconds(30),true)).isTrue();return null;});
        admin.sql("UPDATE pinpop.support_notification_outbox SET lease_until=clock_timestamp()-interval '1 second' WHERE ticket_id=:id").param("id",id).update();admin.sql("UPDATE pinpop.support_delivery_control SET lease_until=clock_timestamp()-interval '1 second'").update();
        try(var stub=new DeliveryStub()) {
            var worker=delivery(stub.notification);worker.tick(()->true);worker.tick(()->true);assertThat(stub.calls.get()).isZero();assertThat(attempts(id)).isEqualTo(7);assertThat(deliveryState(id)).isEqualTo("FAILED");
            assertThat(admin.sql("SELECT last_failure FROM pinpop.support_notification_outbox WHERE ticket_id=:id").param("id",id).query(String.class).single()).isEqualTo("LEASE_EXPIRED");
            oldAttempt(id);api.retryNotification(new SupportUseCases.Actor(SUBJECTS.get(op)),id,new SupportUseCases.Key(key()));worker.tick(()->true);assertThat(stub.calls.get()).isEqualTo(1);assertThat(attempts(id)).isEqualTo(8);
        }
    }
    @Test void replicasAndTheSameInstanceCannotOverlapAndDeletionDuringAnAlreadyStartedCallCannotResurrectLocalData() throws Exception {
        String owner=user();var ticket=created(owner);UUID id=UUID.fromString(ticket.get("ticketId").asString());
        var started=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        try(var stub=new DeliveryStub();var pool=Executors.newSingleThreadExecutor()) {
            stub.beforeReply=()->{started.countDown();try {if(!release.await(4,TimeUnit.SECONDS))throw new IllegalStateException("fixture release deadline");}catch(InterruptedException e){Thread.currentThread().interrupt();}};
            var a=delivery(stub.notification);var b=delivery(stub.notification);var result=pool.submit(()->a.tick(()->true));assertThat(started.await(3,TimeUnit.SECONDS)).isTrue();
            assertThat(a.tick(()->true).leader()).isFalse();assertThat(b.tick(()->true).leader()).isFalse();assertThat(stub.calls.get()).isEqualTo(1);
            admin.sql("DELETE FROM pinpop.auth_users WHERE id=:id").param("id",SUBJECTS.get(owner)).update();release.countDown();result.get(5,TimeUnit.SECONDS);a.tick(()->true);
            assertThat(stub.callbackFailure.get()).isNull();assertThat(count("support_tickets")).isZero();assertThat(count("support_notification_outbox")).isZero();assertThat(stub.calls.get()).isEqualTo(1);
        } finally {release.countDown();}
    }
    @Test void deletionOrExpiryBetweenClaimAndPreflightStartsNoNewHttpAndSweepDoesNotWaitForRemoteDeletion() throws Exception {
        for(boolean deleted:new boolean[]{true,false}) {
            admin.sql("UPDATE pinpop.support_delivery_control SET lease_token=NULL,lease_until=NULL").update();String owner=user();var ticket=created(owner);UUID id=UUID.fromString(ticket.get("ticketId").asString());
            var delegate=deliveryStore();var boundaries=new java.util.concurrent.atomic.AtomicInteger();
            com.pinpop.support.application.port.out.SupportDeliveryStore interrupted=new com.pinpop.support.application.port.out.SupportDeliveryStore() {
                public <T>T transaction(java.util.function.Function<Session,T> work) {
                    if(boundaries.incrementAndGet()==3) {
                        if(deleted)admin.sql("DELETE FROM pinpop.auth_users WHERE id=:id").param("id",SUBJECTS.get(owner)).update();
                        else admin.sql("UPDATE pinpop.support_tickets SET received_at=received_at-interval '91 days',expires_at=expires_at-interval '91 days' WHERE id=:id").param("id",id).update();
                    }
                    return delegate.transaction(work);
                }
            };
            try(var stub=new DeliveryStub()) {
                var worker=new com.pinpop.support.application.service.SupportDeliveryService(interrupted,stub.notification);assertThat(worker.tick(()->true).attempted()).isZero();assertThat(stub.calls.get()).isZero();
                new TransactionTemplate(context.getBean(JdbcTransactionManager.class)).executeWithoutResult(ignored->new JdbcSupportStore(runtime).sweep());assertThat(count("support_notification_outbox")).isZero();assertThat(stub.calls.get()).isZero();
            }
        }
    }
    @Test void dueSelectionIsBoundedAtTenAndSkipsAParentLockWithoutWaiting() throws Exception {
        for(int i=0;i<12;i++)created(user());UUID locked=admin.sql("SELECT ticket_id FROM pinpop.support_notification_outbox ORDER BY next_attempt_at,id LIMIT 1").query(UUID.class).single();
        try(var stub=new DeliveryStub();var lock=new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:"+postgres.getMappedPort(5432)+"/pinpop","pinpop_migrator","fixture-only-password").getConnection()) {
            lock.setAutoCommit(false);try(var statement=lock.prepareStatement("SELECT id FROM pinpop.support_tickets WHERE id=? FOR UPDATE")){statement.setObject(1,locked);statement.executeQuery().close();}
            var worker=delivery(stub.notification);long start=System.nanoTime();var first=worker.tick(()->true);assertThat(first.selected()).isEqualTo(10);assertThat(first.attempted()).isEqualTo(9);assertThat(Duration.ofNanos(System.nanoTime()-start)).isLessThan(Duration.ofSeconds(3));assertThat(attempts(locked)).isZero();
            lock.commit();assertThat(worker.tick(()->true).attempted()).isEqualTo(3);assertThat(stub.calls.get()).isEqualTo(12);
        }
    }
    @Test void automaticDeadlineIsRecheckedImmediatelyBeforeHttpAfterAValidClaim() throws Exception {
        String owner=user();var ticket=created(owner);UUID id=UUID.fromString(ticket.get("ticketId").asString());
        var delegate=deliveryStore();var boundaries=new java.util.concurrent.atomic.AtomicInteger();
        com.pinpop.support.application.port.out.SupportDeliveryStore interrupted=new com.pinpop.support.application.port.out.SupportDeliveryStore() {
            public <T>T transaction(java.util.function.Function<Session,T> work) {
                if(boundaries.incrementAndGet()==3)admin.sql("UPDATE pinpop.support_tickets SET received_at=received_at-interval '25 hours',expires_at=expires_at-interval '25 hours' WHERE id=:id").param("id",id).update();
                return delegate.transaction(work);
            }
        };
        try(var stub=new DeliveryStub()) {
            var worker=new com.pinpop.support.application.service.SupportDeliveryService(interrupted,stub.notification);assertThat(worker.tick(()->true).attempted()).isZero();assertThat(stub.calls.get()).isZero();assertThat(deliveryState(id)).isEqualTo("FAILED");assertThat(attempts(id)).isEqualTo(1);
            assertThat(admin.sql("SELECT last_failure FROM pinpop.support_notification_outbox WHERE ticket_id=:id").param("id",id).query(String.class).single()).isEqualTo("RETRY_EXHAUSTED");
        }
    }
    @Test void existingLongerGlobalBackpressureIsNeverReducedByALaterShorterSignal() throws Exception {
        var ticket=created(user());UUID id=UUID.fromString(ticket.get("ticketId").asString());
        try(var stub=new DeliveryStub()) {
            stub.status=429;stub.retry="1";stub.body="{}";stub.beforeReply=()->admin.sql("UPDATE pinpop.support_delivery_control SET cooldown_until=clock_timestamp()+interval '7 days'").update();
            var worker=delivery(stub.notification);worker.tick(()->true);assertThat(stub.callbackFailure.get()).isNull();assertThat(deliveryState(id)).isEqualTo("FAILED");
            assertThat(admin.sql("SELECT ceil(extract(epoch FROM cooldown_until-clock_timestamp()))::bigint FROM pinpop.support_delivery_control").query(Long.class).single()).isBetween(604799L,604800L);
            worker.tick(()->true);assertThat(stub.calls.get()).isEqualTo(1);
        }
    }
    static volatile com.pinpop.support.application.port.out.SupportNotificationPort workerNotification;
    @TestConfiguration(proxyBeanMethods=false) static class DeliveryFixtureBinding {
        @Bean com.pinpop.support.application.port.out.SupportNotificationPort supportTestNotification() {return workerNotification;}
    }
    @TestConfiguration(proxyBeanMethods=false) @EnableAutoConfiguration(exclude=DataSourceAutoConfiguration.class)
    @Import({DeliveryFixtureBinding.class,SupportWorkerConfiguration.class,SharedDatabase.class}) static class DeliveryWorkerApplication {}
    @Test void configuredWorkerStartsMaintenanceBeforeDeliveryAndKeepsExactlyOnePoolAndNoHttpApi() throws Exception {
        String owner=user();var ticket=created(owner);UUID id=UUID.fromString(ticket.get("ticketId").asString());
        UUID expired=UUID.fromString(created(owner).get("ticketId").asString());
        admin.sql("UPDATE pinpop.support_tickets SET received_at=received_at-interval '91 days',expires_at=expires_at-interval '91 days' WHERE id=:id").param("id",expired).update();
        admin.sql("UPDATE pinpop.support_delivery_control SET maintenance_heartbeat_at=NULL,last_successful_sweep_at=NULL").update();
        try(var stub=new DeliveryStub()) {
            stub.beforeReply=()->{
                assertThat(admin.sql("SELECT count(*) FROM pinpop.support_tickets WHERE id=:id").param("id",expired).query(Long.class).single()).as("initial sweep precedes the very first HTTP request").isZero();
                assertThat(admin.sql("SELECT maintenance_heartbeat_at IS NOT NULL AND last_successful_sweep_at IS NOT NULL FROM pinpop.support_delivery_control WHERE singleton_id=1").query(Boolean.class).single()).isTrue();
            };
            workerNotification=stub.notification;String jdbc="jdbc:postgresql://127.0.0.1:"+postgres.getMappedPort(5432)+"/pinpop";
            try(var worker=new SpringApplicationBuilder(DeliveryWorkerApplication.class).profiles("worker").web(WebApplicationType.NONE).run("--spring.main.banner-mode=off","--pinpop.auth.enabled=true","--pinpop.support.delivery-enabled=true","--pinpop.support.maintenance-enabled=true","--pinpop.auth.db.jdbc-url="+jdbc,"--pinpop.auth.db.username=pinpop_auth_runtime","--pinpop.auth.db.password=runtime-fixture-password")) {
                assertThat(worker.getBeansOfType(DataSource.class)).hasSize(1);assertThat(worker.getBeansOfType(com.pinpop.support.api.SupportController.class)).isEmpty();
                assertThat(worker.getBeansOfType(org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler.class)).hasSize(2);assertThat(deliveryState(id)).isEqualTo("SENT");assertThat(stub.calls.get()).isEqualTo(1);
                assertThat(worker.getBean(com.pinpop.support.worker.SupportDeliveryRunner.class).ready()).isTrue();assertThat(worker.getBean(com.pinpop.support.worker.SupportMaintenanceRunner.class).ready()).isTrue();
                assertThat(stub.callbackFailure.get()).isNull();
                var counter=worker.getBean(MeterRegistry.class).get("pinpop.support.delivery_results").tags("outcome","success","failure","none").counter();
                assertThat(counter.count()).isEqualTo(1);
                assertThat(counter.getId().getTags()).extracting(tag->tag.getKey()+"="+tag.getValue()).containsExactly("failure=none","outcome=success");
            } finally {workerNotification=null;}
            assertThat(context.getBeansOfType(com.pinpop.support.application.port.out.SupportNotificationPort.class)).isEmpty();assertThat(context.getBeansOfType(com.pinpop.support.worker.SupportDeliveryRunner.class)).isEmpty();
        }
    }

    @TestConfiguration(proxyBeanMethods=false) @EnableAutoConfiguration(exclude=DataSourceAutoConfiguration.class)
    @Import({SupportWorkerConfiguration.class,SharedDatabase.class})
    static class WorkerApplication {}
    @TestConfiguration(proxyBeanMethods=false) @EnableAutoConfiguration(exclude=DataSourceAutoConfiguration.class)
    @Import({AuthSecurityBootstrapConfiguration.class,OperatorAuthorityConfiguration.class,SupportApiConfiguration.class,AnnouncementApiConfiguration.class,SharedDatabase.class})
    static class TestApplication {
        @Bean ResolveSessionUseCase fixtureSessions() {
            return c->{ AUTH.add(c);String token=c.credential();boolean policy=token.startsWith("policy-"),pending=token.startsWith("pending-");if(policy)token=token.substring(7);if(pending)token=token.substring(8);UUID owner=SUBJECTS.get(token);if(owner==null)throw new AuthSessionException(AuthSessionException.Code.AUTH_ACCESS_INVALID);
                return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(owner,UUID.randomUUID()),c.source()==ResolveSessionUseCase.CredentialSource.COOKIE?ResolveSessionUseCase.Channel.WEB:ResolveSessionUseCase.Channel.NATIVE,pending?ResolveSessionUseCase.State.PENDING_CONFIRMATION:ResolveSessionUseCase.State.ACTIVE,policy); };
        }
    }
    static class SharedDatabase implements ImportSelector { public String[] selectImports(AnnotationMetadata metadata) { return new String[]{"com.pinpop.auth.bootstrap.database.AuthDatabaseBootstrapConfiguration"}; } }
}
