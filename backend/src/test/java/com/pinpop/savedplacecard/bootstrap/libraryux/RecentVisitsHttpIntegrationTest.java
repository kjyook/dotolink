package com.pinpop.savedplacecard.bootstrap.libraryux;

import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import javax.sql.DataSource;

import com.pinpop.auth.api.security.*;
import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryTransactions;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort;
import com.pinpop.savedplacecard.application.port.in.visit.*;
import com.pinpop.savedplacecard.application.service.visit.SavedPlaceVisitMutationService;
import com.pinpop.savedplacecard.infrastructure.visit.JdbcSavedPlaceVisitStore;
import com.pinpop.savedplacecard.infrastructure.libraryux.JdbcRecentVisitsRepository;
import com.pinpop.savedplacecard.bootstrap.database.libraryux.SavedPlaceLibraryV9CatalogReadiness;
import org.junit.jupiter.api.*;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.health.contributor.*;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real Library bootstrap/auth/HTTP and least-privilege reads against disposable PostgreSQL only. */
class RecentVisitsHttpIntegrationTest {
    static final String PASSWORD = UUID.randomUUID().toString();
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    static final JsonMapper JSON = JsonMapper.builder().build();
    static PostgreSQLContainer postgres;
    static JdbcClient admin, jdbc;
    static DataSource migrator, runtime;
    static ConfigurableApplicationContext context;
    static String base;

    @BeforeAll static void start() throws Exception {
        postgres = new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop")
                .withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString())
                .withEnv("PINPOP_AUTH_DB_PASSWORD", PASSWORD);
        postgres.start();
        migrator = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        admin = JdbcClient.create(migrator);
        migrate(1, 9);
        admin.sql("create table public.flyway_schema_history(version varchar(50), success boolean not null)").update();
        admin.sql("insert into public.flyway_schema_history select n::text,true from generate_series(1,9) n").update();
        provision();
        runtime = new DriverManagerDataSource(postgres.getJdbcUrl(), "pinpop_auth_runtime", PASSWORD);
        jdbc = JdbcClient.create(runtime);
        context = new SpringApplicationBuilder(TestApplication.class).web(WebApplicationType.SERVLET).run(
                "--server.port=0", "--pinpop.saved-place-library-ux.enabled=true",
                "--pinpop.saved-place-card-query.cursor.active-kid=fixture",
                "--pinpop.saved-place-card-query.cursor.keys=fixture=" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]));
        base = "http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port") + "/api/v2/saved-place-library";
        UUID owner = user();
        // The new projection must not make the previously supported V9 graph unavailable.
        assertThat(new SavedPlaceLibraryV9CatalogReadiness(jdbc).isReady()).isTrue();
        assertThat(new SavedPlaceLibraryV9CatalogReadiness(jdbc).supportsRecentVisits()).isFalse();
        assertThat(send(owner, "", Map.of()).statusCode()).isEqualTo(200);
        assertThat(send(owner, "/recent-visits", Map.of()).statusCode()).isEqualTo(503);
        migrate(10, 14);
        admin.sql("insert into public.flyway_schema_history select n::text,true from generate_series(10,14) n").update();
        provision();
        assertThat(new SavedPlaceLibraryV9CatalogReadiness(jdbc).supportsRecentVisits()).isTrue();
        assertThat(read(owner).get("totalVisitCount").longValue()).isZero();
        UUID v14Card=privateCards(owner,1).getFirst(); seedVisits(owner,v14Card,1,0);
        assertThat(read(owner).get("visits").get(0).get("cardId").stringValue()).isEqualTo(v14Card.toString());
        migrate(15, 16);
        admin.sql("insert into public.flyway_schema_history values ('15',true),('16',true)").update();
        provision();
        assertThat(read(owner).get("totalVisitCount").longValue()).isEqualTo(1);
    }
    @AfterAll static void stop() { if (context != null) context.close(); if (postgres != null) postgres.stop(); }

    @Test void zeroRevisitsReceiptReplayAndRemovalRestoreHaveExactCount() throws Exception {
        UUID owner = user(), card = privateCards(owner, 1).getFirst();
        assertThat(read(owner).get("visits").size()).isZero();
        var tx = new TransactionTemplate(new JdbcTransactionManager(runtime));
        var visitTransactions = new SavedPlaceVisitTransactionPort() {
            public <T> T read(Supplier<T> action) { return tx.execute(s -> action.get()); }
            public <T> T mutation(Supplier<T> action) { return tx.execute(s -> action.get()); }
        };
        var visits = new SavedPlaceVisitMutationService(new JdbcSavedPlaceVisitStore(jdbc), visitTransactions, ignored -> UUID.randomUUID());
        for (int n=1; n<=21; n++) {
            var command = new SavedPlaceVisitCommands.MarkVisited(owner, card, UUID.randomUUID());
            // Seed committed historical v1 receipts; upgraded binaries never create manual visits.
            var store=new JdbcSavedPlaceVisitStore(jdbc);
            var anchor=java.time.Instant.parse("2026-10-03T00:00:00Z").plusSeconds(n);
            var requestId=UUID.randomUUID(); var visitId=UUID.randomUUID();
            tx.executeWithoutResult(status -> {
                store.claim(new com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.MutationRequest(
                    requestId,owner,card,com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.Action.MARK_VISITED,
                    com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.idempotency(command.idempotencyKey()),
                    com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.markVisited(owner,card),anchor));
                store.insertVisitRecord(new com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord(visitId,owner,card,anchor,
                    com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord.CompletionMethod.USER_CONFIRMED,requestId,anchor));
                store.insertMutationResult(new com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.StoredMutationResult.VisitResult(
                    requestId,owner,card,com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.Action.MARK_VISITED,
                    visitId,store.summarizeVisits(owner,card).count(),anchor,null,null,anchor));
            });
            var result = visits.markVisited(command);
            assertThat(result).isInstanceOf(SavedPlaceVisitMutationResult.VisitRecorded.class);
            assertThat(visits.markVisited(command)).isEqualTo(result);
            JsonNode response = read(owner);
            assertThat(response.get("totalVisitCount").longValue()).isEqualTo(n);
            assertThat(response.get("visits").size()).isEqualTo(Math.min(n,10));
        }
        admin.sql("update pinpop.user_place_cards set storage_state='REMOVED', removed_at=now(), is_favorite=false where id=:id").param("id",card).update();
        assertThat(read(owner).get("totalVisitCount").longValue()).isEqualTo(21);
        assertThat(read(owner).get("visits").size()).isZero();
        admin.sql("update pinpop.user_place_cards set storage_state='ACTIVE', removed_at=null where id=:id").param("id",card).update();
        assertThat(read(owner).get("totalVisitCount").longValue()).isEqualTo(21);
        assertThat(read(owner).get("visits").size()).isEqualTo(10);
    }

    @Test void globalTopTenOwnerIsolationCurrentNamesAndUuidTies() throws Exception {
        UUID owner = user(), other = user();
        List<UUID> cards = privateCards(owner, 2);
        seedVisits(owner,cards.get(0),12,0);
        seedVisits(owner,cards.get(1),8,20);
        seedVisits(other,privateCards(other,1).getFirst(),30,100);
        // Current names are read from the card, with no visit-time name snapshot.
        admin.sql("update pinpop.user_place_cards set user_confirmed_name=:name where id=:id")
                .param("name","최근 이름 \"🌳\"").param("id",cards.get(1)).update();
        JsonNode response=read(owner);
        assertThat(response.get("totalVisitCount").longValue()).isEqualTo(20);
        var rows=response.get("visits"); assertThat(rows.size()).isEqualTo(10);
        assertThat(rows.get(0).get("cardId").stringValue()).isEqualTo(cards.get(0).toString());
        assertThat(rows.get(2).get("displayName").stringValue()).isEqualTo("최근 이름 \"🌳\"");
        for (JsonNode row:rows) assertThat(row.get("cardId").stringValue()).isIn(cards.stream().map(UUID::toString).toArray());
        assertThat(read(other).get("totalVisitCount").longValue()).isEqualTo(30);
        admin.sql("update pinpop.user_place_visit_records set visited_at='2026-10-03T10:00:00.123456Z', created_at='2026-10-03T10:00:00.123456Z' where user_id=:owner")
                .param("owner",owner).update();
        var ordered=admin.sql("select id::text from pinpop.user_place_visit_records where user_id=:owner order by id desc limit 10")
                .param("owner",owner).query(String.class).list().reversed();
        response=read(owner);
        for(int i=0;i<10;i++) assertThat(response.get("visits").get(i).get("visitId").stringValue()).isEqualTo(ordered.get(i));
        Path wire=Path.of("build/reports/recent-visits-wire.json"); Files.createDirectories(wire.getParent());
        Files.write(wire, send(owner,"/recent-visits",Map.of()).body());
    }

    @Test void kakaoNameUsesCurrentProviderSnapshotAndRemovedRowsBackfill() throws Exception {
        UUID owner=user(), card=UUID.randomUUID(), source=UUID.randomUUID();
        UUID place=UUID.randomUUID(), snapshot=UUID.randomUUID();
        var tx=new TransactionTemplate(new JdbcTransactionManager(migrator));
        tx.executeWithoutResult(s -> {
            admin.sql("set constraints all deferred").update();
            admin.sql("""
                insert into pinpop.provider_places(id,provider,provider_place_id,current_snapshot_id,created_at,updated_at)
                values (:p,'KAKAO',:external,:s,now(),now())
                """).param("p",place).param("external",Long.toUnsignedString(place.getMostSignificantBits())).param("s",snapshot).update();
            admin.sql("""
                insert into pinpop.provider_place_snapshots(id,provider_place_fk,provider_observed_at,handoff_snapshot_revision,
                    observation_digest,recorded_at,place_name,category_name,category_group_code,category_group_name,
                    address_name,road_address_name,longitude,latitude,place_url)
                values (:s,:p,date_trunc('second',now()),1,decode(repeat('19',32),'hex'),now(),:name,'음식점','FD6','음식점',
                    '서울','서울',127,37,'https://place.map.kakao.com/1234')
                """).param("s",snapshot).param("p",place).param("name","Kakao current").update();
            admin.sql("""
                insert into pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type)
                values(:source,:owner,'INSTAGRAM',:url,'POST')
                """).param("source",source).param("owner",owner).param("url","https://www.instagram.com/p/"+source+"/").update();
            admin.sql("""
                insert into pinpop.user_place_cards(id,user_id,provider_place_fk,storage_state,representative_source_id,
                    saved_at,last_saved_at,updated_at,revision)
                values(:id,:owner,:p,'ACTIVE',:source,now(),now(),now(),1)
                """).param("id",card).param("owner",owner).param("p",place).param("source",source).update();
            admin.sql("""
                insert into pinpop.user_place_card_sources(card_id,source_id,user_id,provider_place_fk,provider_snapshot_id,linked_at,ai_annotation)
                values(:id,:source,:owner,:p,:s,now(),
                    '{"schemaVersion":"saved-place-card-source-annotation.v1","captionPlaceName":"Old source name"}')
                """).param("id",card).param("source",source).param("owner",owner).param("p",place).param("s",snapshot).update();
        });
        seedVisits(owner,card,12,0);
        assertThat(read(owner).get("visits").get(0).get("displayName").stringValue()).isEqualTo("Kakao current");
        UUID next=UUID.randomUUID();
        admin.sql("""
            insert into pinpop.provider_place_snapshots(id,provider_place_fk,provider_observed_at,handoff_snapshot_revision,
                observation_digest,recorded_at,place_name,category_name,category_group_code,category_group_name,
                address_name,road_address_name,longitude,latitude,place_url)
            select :next,provider_place_fk,provider_observed_at+interval '1 second',1,decode(repeat('20',32),'hex'),
                now(),'Updated pointer name',category_name,category_group_code,category_group_name,
                address_name,road_address_name,longitude,latitude,place_url from pinpop.provider_place_snapshots where id=:old
            """).param("next",next).param("old",snapshot).update();
        admin.sql("update pinpop.provider_places set current_snapshot_id=:next where id=:id").param("next",next).param("id",place).update();
        assertThat(read(owner).get("visits").get(0).get("displayName").stringValue()).isEqualTo("Updated pointer name");
        UUID recent=privateCards(owner,1).getFirst(); seedVisits(owner,recent,10,100);
        admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now() where id=:id").param("id",recent).update();
        JsonNode result=read(owner); assertThat(result.get("totalVisitCount").longValue()).isEqualTo(22);
        assertThat(result.get("visits").size()).isEqualTo(10);
        assertThat(result.get("visits").get(9).get("cardId").stringValue()).isEqualTo(card.toString());
    }

    @Test void concurrentCommitCannotSplitCountAndRowsWithinReadSnapshot() throws Exception {
        UUID owner=user(), card=privateCards(owner,1).getFirst(); seedVisits(owner,card,10,0);
        var service=context.getBean(ReadRecentVisitsUseCase.class);
        context.getBean(SavedPlaceLibraryTransactions.class).read(() -> {
            var before=service.read(owner);
            seedVisits(owner,card,1,100); // Another connection commits while the read transaction stays open.
            assertThat(service.read(owner)).isEqualTo(before);
            return true;
        });
        assertThat(read(owner).get("totalVisitCount").longValue()).isEqualTo(11);
    }

    @Test void authenticatedStrictHttpHeadersAndFailureBoundary() throws Exception {
        UUID owner=user();
        assertThat(HTTP.send(HttpRequest.newBuilder(URI.create(base+"/recent-visits")).GET().build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
        var cookie=HTTP.send(HttpRequest.newBuilder(URI.create(base+"/recent-visits"))
                .header("Cookie",AuthSecurityCookies.ACCESS+"="+owner).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(cookie.statusCode()).isEqualTo(200);
        assertThat(send(owner,"/recent-visits",Map.of("Cookie",AuthSecurityCookies.ACCESS+"="+owner)).statusCode()).isEqualTo(401);
        var policy=HTTP.send(HttpRequest.newBuilder(URI.create(base+"/recent-visits"))
                .header("Authorization","Bearer policy").GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(policy.statusCode()).isEqualTo(403);
        assertThat(policy.body()).contains("AUTH_POLICY_ACCEPTANCE_REQUIRED");
        for(String query:List.of("?owner=x","?limit=10","?includeUserConfirmed=true"))
            assertThat(send(owner,"/recent-visits"+query,Map.of()).statusCode()).isEqualTo(400);
        for(String header:List.of("Content-Type","Content-Encoding","Idempotency-Key","If-Match"))
            assertThat(send(owner,"/recent-visits",Map.of(header,"unexpected")).statusCode()).isEqualTo(400);
        var body=HTTP.send(request(owner,"/recent-visits").method("GET",HttpRequest.BodyPublishers.ofString("{}"))
                .build(),HttpResponse.BodyHandlers.ofString());
        assertThat(body.statusCode()).isEqualTo(400);
        var response=send(owner,"/recent-visits",Map.of());
        assertThat(response.headers().firstValue("ETag")).isEmpty();
        assertThat(response.headers().firstValue("Cache-Control")).contains("private, no-store, max-age=0");
        assertThat(response.headers().firstValue("Pragma")).contains("no-cache");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(response.headers().firstValue("Set-Cookie")).isEmpty();
        assertThat(context.getBeanNamesForType(DataSource.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(JdbcTransactionManager.class)).hasSize(1);
    }

    @Test void repeatableReadAndReadOnlyUseExistingTransactionAndIndexWithinBudget() throws Exception {
        var transactions=context.getBean(SavedPlaceLibraryTransactions.class);
        transactions.read(() -> {
            assertThat(jdbc.sql("show transaction_isolation").query(String.class).single()).isEqualTo("repeatable read");
            assertThat(jdbc.sql("show transaction_read_only").query(String.class).single()).isEqualTo("on");
            return true;
        });
        assertThatThrownBy(() -> transactions.read(() -> jdbc.sql("create table public.forbidden_probe(id int)").update()))
                .isInstanceOf(SavedPlaceLibraryTransactions.Failure.class);
        UUID owner=user(), other=user();
        UUID concentrated=privateCards(owner,1).getFirst(); seedVisits(owner,concentrated,100000,0);
        seedVisits(other,privateCards(other,1).getFirst(),100000,0);
        explain(owner,100000,1);
        List<UUID> spread=privateCards(owner,1000);
        for(UUID card:spread) seedVisits(owner,card,10,200000);
        explain(owner,110000,1001);
        assertThat(read(owner).get("totalVisitCount").longValue()).isEqualTo(110000);
        // A blocked business read times out and remains a retryable failure; there is no automatic DB retry.
        try(var connection=migrator.getConnection()) {
            connection.setAutoCommit(false);
            try(var statement=connection.createStatement()) { statement.execute("lock table pinpop.user_place_visit_records in access exclusive mode"); }
            long started=System.nanoTime();
            var result=context.getBean(ReadRecentVisitsUseCase.class).read(owner);
            assertThat(result).isEqualTo(new ReadRecentVisitsUseCase.Result.Failure(ReadRecentVisitsUseCase.Reason.TEMPORARILY_UNAVAILABLE));
            assertThat(Duration.ofNanos(System.nanoTime()-started)).isLessThan(Duration.ofSeconds(5));
            connection.rollback();
        }
    }

    private static void explain(UUID owner,long count,int cards) throws Exception {
        admin.sql("analyze pinpop.user_place_cards").update(); admin.sql("analyze pinpop.user_place_visit_records").update();
        var field=JdbcRecentVisitsRepository.class.getDeclaredField("READ_SQL"); field.setAccessible(true);
        String sql=(String)field.get(null);
        String plan=context.getBean(SavedPlaceLibraryTransactions.class).read(() -> String.join("\n",
                jdbc.sql("explain (analyze,buffers,format text) "+sql).param("owner",owner).query(String.class).list()));
        assertThat(plan).contains("user_place_visit_records_owner_card_recent_idx");
        var matcher=java.util.regex.Pattern.compile("Execution Time: ([0-9.]+) ms").matcher(plan);
        assertThat(matcher.find()).isTrue(); assertThat(Double.parseDouble(matcher.group(1))).isLessThan(2000);
        Path output=Path.of("build/reports/recent-visits-explain-"+count+"-"+cards+".txt");
        Files.createDirectories(output.getParent());
        Files.writeString(output,plan.replace(owner.toString(),"<fixture-owner>"));
    }
    private static UUID user() {
        UUID id=UUID.randomUUID();
        admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())").param("id",id).update(); return id;
    }
    private static List<UUID> privateCards(UUID owner,int count) {
        return admin.sql("""
            with sources as (
                insert into pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type)
                select gen_random_uuid(),:owner,'INSTAGRAM','https://www.instagram.com/p/'||gen_random_uuid()||'/','POST'
                from generate_series(1,:count) returning id
            ), cards as (
                insert into pinpop.user_place_cards(id,user_id,storage_state,representative_source_id,saved_at,last_saved_at,
                    updated_at,revision,place_origin,user_confirmed_draft_id,user_confirmed_name,user_confirmed_address,
                    user_confirmed_longitude,user_confirmed_latitude,user_confirmed_at)
                select id,:owner,'ACTIVE',id,now(),now(),now(),1,'USER_CONFIRMED',id,'Private place','Private address',
                    '127.000000000000000','37.000000000000000',now() from sources returning id
            )
            insert into pinpop.user_place_card_sources(card_id,source_id,user_id,linked_at,ai_annotation,place_origin)
            select id,id,:owner,now(),'{"schemaVersion":"saved-place-card-source-annotation.v3","origin":"USER_CONFIRMED"}',
                'USER_CONFIRMED' from cards returning card_id
            """).param("owner",owner).param("count",count).query(UUID.class).list();
    }
    private static void seedVisits(UUID owner,UUID card,int count,int offset) {
        admin.sql("""
            with ids as (select gen_random_uuid() as id,n from generate_series(1,:count) n), requests as (
                insert into pinpop.user_place_visit_mutation_requests(id,user_id,card_id,action,idempotency_key_digest,request_digest,created_at)
                select id,:owner,:card,'MARK_VISITED',decode(md5(id::text)||md5(id::text),'hex'),decode(repeat('19',32),'hex'),
                    timestamptz '2026-10-03 00:00:00+00'+(n+:offset)*interval '1 microsecond' from ids returning id,created_at
            )
            insert into pinpop.user_place_visit_records(id,user_id,card_id,visited_at,completion_method,mutation_request_id,mutation_action,created_at)
            select id,:owner,:card,created_at,'USER_CONFIRMED',id,'MARK_VISITED',created_at from requests
            """).param("owner",owner).param("card",card).param("count",count).param("offset",offset).update();
    }
    private static JsonNode read(UUID owner) throws Exception {
        var response=send(owner,"/recent-visits",Map.of()); assertThat(response.statusCode()).isEqualTo(200); return JSON.readTree(response.body());
    }
    private static HttpRequest.Builder request(UUID owner,String suffix) {
        return HttpRequest.newBuilder(URI.create(base+suffix)).timeout(Duration.ofSeconds(10)).header("Authorization","Bearer "+owner);
    }
    private static HttpResponse<byte[]> send(UUID owner,String suffix,Map<String,String> headers) throws Exception {
        var builder=request(owner,suffix).GET(); headers.forEach(builder::header); return HTTP.send(builder.build(),HttpResponse.BodyHandlers.ofByteArray());
    }
    private static void migrate(int first,int last) throws Exception {
        try(var paths=Files.list(Path.of("..","infra","postgresql","sql"));var connection=migrator.getConnection()) {
            var scripts=paths.filter(p -> p.getFileName().toString().matches("V[0-9]+__.*\\.sql"))
                    .filter(p -> number(p)>=first && number(p)<=last).sorted(Comparator.comparingInt(RecentVisitsHttpIntegrationTest::number)).toList();
            assertThat(scripts).hasSize(last-first+1);
            for(var script:scripts) try(var statement=connection.createStatement()) { statement.execute(Files.readString(script)); }
        }
    }
    private static int number(Path p) { return Integer.parseInt(p.getFileName().toString().split("__")[0].substring(1)); }
    private static void provision() throws Exception {
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","runtime","provision-auth-runtime.sql")),"/tmp/recent-provision.sql");
        var result=postgres.execInContainer("psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop","-f","/tmp/recent-provision.sql");
        assertThat(result.getExitCode()).withFailMessage(result.getStderr()).isZero();
    }
    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude=DataSourceAutoConfiguration.class)
    @Import(SavedPlaceLibraryUxBootstrapConfiguration.class)
    static class TestApplication {
        @Bean DataSource dataSource() { return runtime; }
        @Bean JdbcClient jdbcClient() { return jdbc; }
        @Bean JdbcTransactionManager transactionManager() { return new JdbcTransactionManager(runtime); }
        @Bean SavedPlaceLibraryV9CatalogReadiness readiness() { return new SavedPlaceLibraryV9CatalogReadiness(jdbc); }
        @Bean("postgresqlAuthHealthIndicator") HealthIndicator health() { return () -> Health.up().build(); }
        @Bean AuthRuntimeSettings settings() { return new AuthRuntimeSettings(true,true,false,false,false,"http://localhost:3000","terms-v1","privacy-v1",""); }
        @Bean AuthSecurityCookies cookies() { return new AuthSecurityCookies(); }
        @Bean AuthCookieWriter cookieWriter() { return new AuthCookieWriter(); }
        @Bean AuthProblemWriter problems() { return new AuthProblemWriter(); }
        @Bean AuthRequestSecurity security(AuthRuntimeSettings s,AuthSecurityCookies c) { return new AuthRequestSecurity(s,c); }
        @Bean ResolveSessionUseCase sessions() {
            return command -> new ResolveSessionUseCase.AccessSession(RequestPrincipal.user("policy".equals(command.credential()) ? new UUID(0,1) : UUID.fromString(command.credential()),UUID.randomUUID()),
                    command.source()==ResolveSessionUseCase.CredentialSource.COOKIE ? ResolveSessionUseCase.Channel.WEB : ResolveSessionUseCase.Channel.NATIVE,
                    ResolveSessionUseCase.State.ACTIVE,"policy".equals(command.credential()));
        }
    }
}
