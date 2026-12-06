package com.pinpop.apifycapacity.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.sun.net.httpserver.HttpServer;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.extraction.application.port.out.RemoteRunCapacity;
import com.pinpop.extraction.application.port.out.InstagramUrlValidation;
import com.pinpop.extraction.infrastructure.apify.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

/** Real adapter, two service/ledger instances, one disposable DB, loopback-only HTTP. */
class CapacityLoopbackIntegrationTest {
    static final CapacityDatabaseFixture db=new CapacityDatabaseFixture();
    @BeforeAll static void start() throws Exception { db.start(); }
    @AfterAll static void stop() { db.close(); }
    @BeforeEach void reset() { db.reset(); }

    @ParameterizedTest @ValueSource(ints={1,2,3,4})
    void apiAndWorkerOverlapOnlyWithinSharedCapAndReleaseAfterAllCleanup(int cap) throws Exception {
        db.activate(cap);
        try(var server=new Server(cap); var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var api=db.service(cap); var worker=db.service(cap);
            UUID lease=UUID.randomUUID(), job=db.seedProcessingJob(lease,true);
            UUID ticket=worker.awaitWorker(job,Instant.now().plusSeconds(15));
            assertThat(worker.armWorker(ticket,job,1,lease)).isTrue();
            var futures=new ArrayList<Future<?>>();
            futures.add(pool.submit(()->acquire(server,bridge(worker,true),ticket.toString())));
            for(int i=1;i<cap;i++) futures.add(pool.submit(()->acquire(server,bridge(api,false),UUID.randomUUID().toString())));
            try {
                assertThat(server.arrived.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(server.creates).hasValue(cap); assertThat(db.occupied()).isEqualTo(cap);
                // No provider call keeps a capacity transaction/connection open.
                assertThat(db.admin.sql("select count(*) from pg_stat_activity where usename='pinpop_auth_runtime' and xact_start is not null")
                        .query(Integer.class).single()).isZero();
                try(var blocked=api.awaitApi(Duration.ofMillis(100))) { assertThat(blocked.start()).isFalse(); }
                assertThat(server.creates).hasValue(cap);
                // Same delivery on a different executor cannot start a second Actor.
                acquire(server,bridge(worker,true),ticket.toString());
                assertThat(server.creates).hasValue(cap);
            } finally { server.release.countDown(); }
            for(var future:futures) future.get(10,TimeUnit.SECONDS);
            assertThat(server.deletes).hasValue(cap*4);
            assertThat(db.occupied()).isZero();
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void sharedPermitAndUsageObservationCoexistEvenWhenObservationFails(boolean observationFails) throws Exception {
        db.activate(1);
        var dispatched=new AtomicInteger(); var completed=new AtomicInteger(); var usage=new AtomicInteger();
        var observer=new com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver() {
            @Override public Call open(String operation,String model) {
                return new Call() {
                    public void dispatched() {
                        dispatched.incrementAndGet();
                        if(observationFails) throw new IllegalStateException("synthetic observation failure");
                    }
                    public void result(String outcome) {
                        completed.incrementAndGet();
                        if(observationFails) throw new IllegalStateException("synthetic observation failure");
                    }
                    public void usage(java.util.Map<String,java.math.BigDecimal> units,boolean complete,
                            String state,java.math.BigDecimal usd) {
                        usage.incrementAndGet();
                        if(observationFails) throw new IllegalStateException("synthetic observation failure");
                    }
                };
            }
        };
        try(var server=new Server(0)) {
            var client=new ApifyClient(server.uri(),new LoopbackOnlyApifyHttpTransport(new JdkApifyHttpTransport(
                    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build())),new ObjectMapper(),
                    Clock.systemUTC(),System::nanoTime,ignored->{},observer,bridge(db.service(1),false));
            var result=client.acquire(UUID.randomUUID().toString(),
                    ((InstagramUrlValidation.Valid)InstagramUrlValidation.validate("https://www.instagram.com/p/ABCde/")).url(),
                    new ApifyConfiguration("__offline_capacity_test__","1.2.3",new java.math.BigDecimal("0.05")));
            assertThat(result.acquisition().status()).isEqualTo(com.pinpop.extraction.application.port.out.AcquisitionStatus.SUCCEEDED);
            assertThat(result.cleanup().status()).isEqualTo(com.pinpop.extraction.application.port.out.CleanupStatus.SUCCEEDED);
            assertThat(server.creates).hasValue(1); assertThat(server.deletes).hasValue(4);
            assertThat(dispatched).hasValue(6); assertThat(completed).hasValue(6); assertThat(usage).hasValue(1);
            assertThat(db.occupied()).isZero();
        }
    }

    @ParameterizedTest @ValueSource(ints={404,429,500,200})
    void onlyDocumentedExplicitNoncreationReleasesAfterCreateRejection(int status) throws Exception {
        db.activate(1);
        try(var server=new Server(0)) {
            server.status=status;
            server.body=status==404 ? "{\"error\":{\"type\":\"record-not-found\",\"message\":\"Absent Actor\"}}" : "{}";
            acquire(server,bridge(db.service(1),false),UUID.randomUUID().toString());
            assertThat(server.creates).hasValue(1);
            assertThat(db.occupied()).isEqualTo(status==404?0:1);
            assertThat(server.deletes).hasValue(0);
        }
    }
    @Test void failedCleanupKeepsOccupancyAcrossNewServiceInstance() throws Exception {
        db.activate(1);
        try(var server=new Server(0)) {
            server.failDeletes=true;
            acquire(server,bridge(db.service(1),false),UUID.randomUUID().toString());
            assertThat(server.deletes).hasValue(8); assertThat(db.occupied()).isOne(); // existing bounded cleanup retry
            try(var blocked=db.service(1).awaitApi(Duration.ofMillis(80))) { assertThat(blocked.start()).isFalse(); }
            assertThat(server.creates).hasValue(1);
        }
    }

    @ParameterizedTest @ValueSource(strings={
        "{\"error\":{\"type\":\"actor-run-failed\",\"type\":\"record-not-found\",\"message\":\"x\"}}",
        "{\"error\":{},\"error\":{\"type\":\"record-not-found\",\"message\":\"x\"}}",
        "{\"error\":{\"type\":\"record-not-found\",\"message\":\"x\",\"message\":\"y\"}}",
        "{\"error\":{\"type\":\"record-not-found\",\"message\":\"x\"}} {}",
        "{\"error\":{\"type\":\"actor-run-failed\",\"message\":\"x\"}}"
    })
    void malformedOrAmbiguous404CannotProveNoncreation(String body) throws Exception {
        db.activate(1);
        try(var server=new Server(0)) {
            server.status=404; server.body=body;
            acquire(server,bridge(db.service(1),false),UUID.randomUUID().toString());
            assertThat(server.creates).hasValue(1); assertThat(db.occupied()).isOne();
        }
    }
    @Test void lostCreateResponseIsNotBlindlyRetriedAndHoldsCapacityAcrossRestart() throws Exception {
        db.activate(1);
        try(var server=new Server(0)) {
            server.status=-1;
            acquire(server,bridge(db.service(1),false),UUID.randomUUID().toString());
            assertThat(server.creates).hasValue(1); assertThat(db.occupied()).isOne();
            try(var denied=db.service(1).awaitApi(Duration.ofMillis(80))) { assertThat(denied.start()).isFalse(); }
            assertThat(server.creates).hasValue(1);
        }
    }
    static void acquire(Server server,RemoteRunCapacity gate,String request) {
        var client=new ApifyClient(server.uri(),new LoopbackOnlyApifyHttpTransport(new JdkApifyHttpTransport(
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build())),new ObjectMapper(),Clock.systemUTC(),System::nanoTime,ignored->{},gate);
        client.acquire(request,((InstagramUrlValidation.Valid)InstagramUrlValidation.validate("https://www.instagram.com/p/ABCde/")).url(),
                new ApifyConfiguration("__offline_capacity_test__","1.2.3",new java.math.BigDecimal("0.05")));
    }
    static RemoteRunCapacity bridge(SharedRunCapacity service,boolean worker) {
        return (id,remaining)-> {
            var p=worker?service.workerPermit(UUID.fromString(id)):service.awaitApi(remaining);
            return new RemoteRunCapacity.Permit() {
                public boolean start() { return p.start(); }
                public void notCreated() { p.notCreated(); }
                public void finish(boolean confirmed) { p.finish(confirmed); }
                public void close() { p.close(); }
            };
        };
    }
    static final class Server implements AutoCloseable {
        final HttpServer server;
        final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
        final CountDownLatch arrived,release;
        final AtomicInteger creates=new AtomicInteger(),deletes=new AtomicInteger();
        volatile int status=201;
        volatile String body;
        volatile boolean failDeletes;
        Server(int overlap) throws Exception {
            arrived=new CountDownLatch(overlap); release=new CountDownLatch(overlap>0?1:0);
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0); server.setExecutor(executor);
            server.createContext("/v2",exchange->{
                int response; String text;
                if(exchange.getRequestMethod().equals("POST")) {
                    int id=creates.incrementAndGet(); arrived.countDown();
                    try { if(!release.await(8,TimeUnit.SECONDS)) throw new AssertionError("fixture release missing"); }
                    catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.IOException(e); }
                    if(status==-1) { exchange.getRequestBody().readAllBytes(); exchange.close(); return; }
                    response=status; text=body==null?resource("run-succeeded.json").replace("123",Integer.toString(id)):body;
                } else if(exchange.getRequestMethod().equals("DELETE")) {
                    deletes.incrementAndGet(); response=failDeletes?500:204; text="";
                } else { response=200; text=resource("dataset-feed.json"); }
                try(exchange) {
                    byte[] bytes=text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(response,response==204?-1:bytes.length);
                    if(response!=204) exchange.getResponseBody().write(bytes);
                }
            }); server.start();
        }
        URI uri() { return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/v2"); }
        static String resource(String name) throws java.io.IOException {
            try(var in=CapacityLoopbackIntegrationTest.class.getResourceAsStream("/url-preview/apify/"+name)) {
                return new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            }
        }
        public void close() { release.countDown(); server.stop(0); executor.close(); }
    }
}
