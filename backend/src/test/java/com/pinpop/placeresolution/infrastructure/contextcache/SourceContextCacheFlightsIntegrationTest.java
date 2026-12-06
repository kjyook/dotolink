package com.pinpop.placeresolution.infrastructure.contextcache;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import com.sun.net.httpserver.HttpServer;
import com.pinpop.placeresolution.application.port.out.contextcache.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

class SourceContextCacheFlightsIntegrationTest {
    static PostgreSQLContainer postgres;
    static JdbcClient admin;
    static DriverManagerDataSource runtime;
    @BeforeAll static void start() throws Exception {
        postgres=new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop").withUsername("pinpop_migrator").withPassword("w4-test-admin");
        postgres.start(); admin=JdbcClient.create(new DriverManagerDataSource(postgres.getJdbcUrl(),"pinpop_migrator","w4-test-admin"));
        try(var flyway=new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
                .withNetworkMode("container:"+postgres.getContainerId()).withCopyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","sql").toAbsolutePath()),"/flyway/sql")
                .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop","-user=pinpop_migrator","-password=w4-test-admin","-outOfOrder=false","-cleanDisabled=true","-target=24","migrate")
                .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(90)))) { flyway.start(); }
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","runtime","provision-auth-runtime.sql").toAbsolutePath()),"/tmp/provision.sql");
        var provision=postgres.execInContainer("sh","-c","PINPOP_AUTH_DB_PASSWORD=w4-test-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/provision.sql");
        assertThat(provision.getExitCode()).as(provision.getStderr()).isZero();
        runtime=new DriverManagerDataSource(postgres.getJdbcUrl(),"pinpop_auth_runtime","w4-test-runtime");
    }
    @AfterAll static void stop(){if(postgres!=null)postgres.stop();}
    @BeforeEach void clear(){admin.sql("truncate pinpop.source_context_cache_flights,pinpop.source_context_snapshots cascade").update();}
    @ParameterizedTest @ValueSource(strings={"legacy","quality"})
    void twoIndependentJvmsCoalesceButKeepFreshAcquisitionAndOwnKakaoProof(String mode) throws Exception {
        try(var server=new Server(700)) {
            var first=child(server,mode,"성수 카페",true,5_000); var second=child(server,mode,"성수 카페",true,5_000);
            assertChild(first,0);assertChild(second,0);
            assertThat(server.count("/gemini")).isOne();
            for(String path:List.of("/acquire","/cleanup","/rights","/kakao","/proof")) assertThat(server.count(path)).as(path).isEqualTo(2);
            assertThat(admin.sql("select count(*) from pinpop.source_context_cache_flights where state='COMPLETED'").query(Integer.class).single()).isOne();
            System.out.println("W4 loopback on mode="+mode+" processes=2 gemini=1 validContext=2 failed=0");
        }
    }
    @Test void offBaselineReallyDispatchesTwiceAndDifferentContractsStayIndependent() throws Exception {
        try(var server=new Server(700)) {
            var a=child(server,"legacy","성수 카페",false,5_000);var b=child(server,"legacy","성수 카페",false,5_000);
            assertChild(a,0);assertChild(b,0);assertThat(server.count("/gemini")).isEqualTo(2);
            assertThat(admin.sql("select count(*) from pinpop.source_context_cache_flights").query(Integer.class).single()).isZero();
            System.out.println("W4 loopback off processes=2 gemini=2 validContext=2 failed=0");
        }
        clear();
        try(var server=new Server(700)) {
            var a=child(server,"legacy","성수 카페",true,5_000);var b=child(server,"quality","성수 카페",true,5_000);
            assertChild(a,0);assertChild(b,0);assertThat(server.count("/gemini")).isEqualTo(2);
        }
        clear();
        try(var server=new Server(700)) {
            var a=child(server,"legacy","성수 카페",true,5_000);var b=child(server,"legacy","성수 카페 다른 내용",true,5_000);
            assertChild(a,0);assertChild(b,0);assertThat(server.count("/gemini")).isEqualTo(2);
        }
    }
    @ParameterizedTest @ValueSource(strings={"cancel-zero","exception"})
    void ObservedPostWithUnknownOutcomeCannotAutomaticallyRestartEvenWhenOff(String mode) throws Exception {
        try(var server=new Server(0)) {
            assertChild(child(server,mode,"성수 카페",true,5_000),2);
            assertThat(server.count("/gemini")).isOne();
            assertThat(admin.sql("select state from pinpop.source_context_cache_flights").query(String.class).single()).isEqualTo("UNKNOWN");
            assertChild(child(server,"legacy","성수 카페",true,500),2);
            assertChild(child(server,"legacy","성수 카페",false,500),2);
            assertThat(server.count("/gemini")).isOne();assertThat(server.count("/proof")).isZero();
        }
    }
    @Test void killedLeaderExpiredWaitAndFollowerTimeoutNeverReelectOrHoldConnection() throws Exception {
        try(var server=new Server(0)) {
            server.block=true;Process leader=child(server,"legacy","성수 카페",true,5_000);
            try {
                assertThat(server.entered.await(8,TimeUnit.SECONDS)).isTrue();
                assertThat(admin.sql("select count(*) from pg_stat_activity where usename='pinpop_auth_runtime' and state<>'idle'").query(Integer.class).single()).isZero();
                // Kill during the blocked POST; starting another JVM first can let its HTTP timeout settle UNKNOWN.
                leader.destroyForcibly();assertThat(leader.waitFor(5,TimeUnit.SECONDS)).isTrue();
                assertThat(admin.sql("select state from pinpop.source_context_cache_flights").query(String.class).single()).isEqualTo("ARMED");
                assertChild(child(server,"legacy","성수 카페",true,25),2);
                assertThat(server.count("/gemini")).isOne();
                admin.sql("update pinpop.source_context_cache_flights set wait_until=now()-interval '1 hour'").update();
                assertChild(child(server,"legacy","성수 카페",true,50),2);
                assertChild(child(server,"legacy","성수 카페",false,50),2);
                assertThat(server.count("/gemini")).isOne();
                assertThat(admin.sql("select state from pinpop.source_context_cache_flights").query(String.class).single()).isEqualTo("ARMED");
            } finally {leader.destroyForcibly();leader.waitFor(5,TimeUnit.SECONDS);server.release.countDown();}
        }
    }
    @Test void nonLoopbackOrRedirectingFixtureTargetsAreRejectedBeforeAnyConnection() {
        for(String endpoint:List.of("https://example.invalid","http://example.invalid:1234","http://127.0.0.1:1234?key=synthetic","http://user@127.0.0.1:1234"))
            assertThatThrownBy(()->SourceContextFlightProcess.requireTargets(postgres.getJdbcUrl(),endpoint)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->SourceContextFlightProcess.requireTargets("jdbc:postgresql://example.invalid:5432/pinpop","http://127.0.0.1:1234"))
            .isInstanceOf(IllegalArgumentException.class);
    }
    @Test void fixtureCaptionUsesAnAsciiWireAndStrictUtf8Decoding() {
        String caption="성수 카페 \uD83D\uDE80";
        String wire=Base64.getEncoder().encodeToString(caption.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(wire.chars().allMatch(value->value<128)).isTrue();
        assertThat(SourceContextFlightProcess.decodeCaption(wire)).isEqualTo(caption);
        for(String invalid:List.of("%%%",Base64.getEncoder().encodeToString(new byte[]{(byte)0xff})))
            assertThatThrownBy(()->SourceContextFlightProcess.decodeCaption(invalid)).isInstanceOf(IllegalArgumentException.class);
    }
    @ParameterizedTest @ValueSource(strings={"legacy","quality"})
    void preDispatchQueueRejectionPersistsNotStartedAndAllowsSafeNewGeneration(String mode) {
        boolean quality=mode.equals("quality");
        var mapped=SourceContextFlightProcess.mapped("성수 카페",quality);
        var key=new SourceContextCacheKey(mapped.digests().sourceContentSha256(),mapped.digests().extractionContractSha256());
        var lease=SourceContextFlightProcess.lease();
        var concurrency=org.mockito.Mockito.mock(com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator.class);
        org.mockito.Mockito.when(concurrency.acquireStage(org.mockito.ArgumentMatchers.any(com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand.class)))
                .thenReturn(new com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult.Rejected(com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome.QUEUE_FULL));
        var transport=org.mockito.Mockito.mock(com.pinpop.modelinference.application.port.out.ModelTransport.class);
        var readiness=new com.pinpop.modelinference.application.service.ModelInferenceReadinessService(()->
                new com.pinpop.modelinference.application.port.out.ModelProviderResolution.Resolved(
                    new com.pinpop.modelinference.application.port.out.ModelProviderSnapshot("synthetic-fixture",java.net.URI.create("http://127.0.0.1:1"),Duration.ofSeconds(5))));
        var session=((com.pinpop.modelinference.application.port.in.ModelInferenceReadiness.Ready)readiness.check()).session();
        var command=new com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionCommand("queue-rejected","성수 카페",
                new com.pinpop.placeresolution.application.service.ModelInferenceContext(session),Duration.ofSeconds(5),()->false,lease);
        var observed=new AtomicReference<com.pinpop.modelinference.application.port.in.ModelInvocationObservation>();
        var structured=new com.pinpop.modelinference.application.service.StructuredPromptService(Optional.of(transport),concurrency,System::nanoTime);
        com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase actual=request->{var result=structured.run(request);observed.set(result.observation());return result;};
        com.pinpop.placeresolution.application.port.out.context.SourceContextExtraction extraction=quality
                ?new com.pinpop.placeresolution.bootstrap.ModelInferenceSourceEntryBridge(actual)
                :new com.pinpop.placeresolution.bootstrap.ModelInferenceCollectionContextBridge(actual);
        try(var cache=new JdbcSourceContextCacheAdapter(runtime);var flights=new JdbcSourceContextCacheFlightsAdapter(runtime,cache)) {
            var result=new com.pinpop.placeresolution.application.service.SourceContextCacheFlightService(cache,flights,true,5_000,Clock.systemUTC())
                    .resolve(key,command,extraction,()->5_000,()->false);
            assertThat(result.extraction()).isNotNull();assertThat(result.extraction().outcome().carriesContext()).isFalse();
            assertThat(result.extraction().outcome().reasonCode()).isEqualTo(com.pinpop.placeresolution.application.port.out.context.ContextReasonCodes.UPSTREAM_UNAVAILABLE);
            assertThat(result.extraction().outcome().retryable()).isTrue();
            assertThat(observed.get().callCount()).isZero();assertThat(observed.get().providerReasonCode()).isNull();
            org.mockito.Mockito.verifyNoInteractions(transport);
            assertThat(admin.sql("select state from pinpop.source_context_cache_flights").query(String.class).single()).isEqualTo("NOT_STARTED");
            var next=(SourceContextCacheFlights.Leader)flights.claim(key,true,5_000,5_000);
            assertThat(next.handle().fence()).isEqualTo(2);
            assertThat(flights.settle(next.handle(),SourceContextCacheFlights.State.NOT_STARTED,5_000)).isTrue();
        }
    }
    @Test void expiredInterruptedRequestBeforeInferencePersistsNotStartedAndAllowsSafeNewGeneration() {
        var mapped=SourceContextFlightProcess.mapped("성수 카페",false);
        var key=new SourceContextCacheKey(mapped.digests().sourceContentSha256(),mapped.digests().extractionContractSha256());
        var remaining=new AtomicLong(5_000);var calls=new AtomicInteger();
        try(var cache=new JdbcSourceContextCacheAdapter(runtime);var flights=new JdbcSourceContextCacheFlightsAdapter(runtime,cache)) {
            SourceContextCache expiringCache=new SourceContextCache() {
                public SourceContextCacheResult find(SourceContextCacheKey requested,String caption,long budget) {
                    var result=cache.find(requested,caption,budget);
                    remaining.set(0);Thread.currentThread().interrupt();return result;
                }
                public SourceContextCacheResult insertOrRead(SourceContextCacheWrite write,long budget) {
                    throw new AssertionError("expired request cannot publish");
                }
            };
            var lease=org.mockito.Mockito.mock(com.pinpop.providerconcurrency.application.port.in.AdmissionLease.class);
            org.mockito.Mockito.when(lease.isActive()).thenReturn(true);
            var command=new com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionCommand("expired-flight","성수 카페",
                    new com.pinpop.placeresolution.application.port.out.context.CollectionContextExtraction.Context(){},Duration.ofSeconds(5),()->false,lease);
            var result=new com.pinpop.placeresolution.application.service.SourceContextCacheFlightService(expiringCache,flights,true,5_000,Clock.systemUTC())
                    .resolve(key,command,ignored->{calls.incrementAndGet();throw new AssertionError("inference not started");},remaining::get,()->false);
            assertThat(result.cache()).isEqualTo(new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.TIMED_OUT));
            assertThat(calls).hasValue(0);assertThat(Thread.interrupted()).isTrue();
            assertThat(admin.sql("select state from pinpop.source_context_cache_flights").query(String.class).single()).isEqualTo("NOT_STARTED");
            assertThat(cache.find(key,"성수 카페",5_000)).isInstanceOf(SourceContextCacheResult.NotFound.class);
            var next=(SourceContextCacheFlights.Leader)flights.claim(key,true,5_000,5_000);
            assertThat(next.handle().fence()).isEqualTo(2);
            assertThat(flights.settle(next.handle(),SourceContextCacheFlights.State.NOT_STARTED,5_000)).isTrue();
        } finally {Thread.interrupted();}
    }
    @Test void staleFenceCannotSettleOrPublishAfterConfirmedSafeNewGeneration() {
        var mapped=SourceContextFlightProcess.mapped("성수 카페",false);
        var key=new SourceContextCacheKey(mapped.digests().sourceContentSha256(),mapped.digests().extractionContractSha256());
        try(var cache=new JdbcSourceContextCacheAdapter(runtime);var flights=new JdbcSourceContextCacheFlightsAdapter(runtime,cache)) {
            var first=((SourceContextCacheFlights.Leader)flights.claim(key,true,100,5_000)).handle();
            assertThat(flights.settle(first,SourceContextCacheFlights.State.NOT_STARTED,5_000)).isTrue();
            var next=((SourceContextCacheFlights.Leader)flights.claim(key,true,100,5_000)).handle();
            assertThat(next.fence()).isEqualTo(first.fence()+1);
            assertThat(flights.settle(first,SourceContextCacheFlights.State.COMPLETED,5_000)).isFalse();
            assertThat(flights.publish(first,new SourceContextCacheWrite(UUID.randomUUID(),"성수 카페",mapped.snapshot(),mapped.digests(),Instant.now()),5_000)).isInstanceOf(SourceContextCacheResult.Failed.class);
            assertThat(cache.find(key,"성수 카페",5_000)).isInstanceOf(SourceContextCacheResult.NotFound.class);
            assertThat(flights.state(next,5_000)).isEqualTo(SourceContextCacheFlights.State.ARMED);
        }
    }
    @Test void wrongHistoryOrExcessAclFailsClosedInOffAndOnModes() {
        var mapped=SourceContextFlightProcess.mapped("성수 카페",false);var key=new SourceContextCacheKey(mapped.digests().sourceContentSha256(),mapped.digests().extractionContractSha256());
        try(var flights=new JdbcSourceContextCacheFlightsAdapter(runtime,null)) {
            assertThat(flights.ready(false,5_000)).isTrue();assertThat(flights.ready(true,5_000)).isTrue();
            admin.sql("grant MAINTAIN on pinpop.source_context_cache_flights to pinpop_auth_runtime").update();
            try {for(boolean enabled:List.of(false,true)) {
                assertThat(flights.ready(enabled,5_000)).isFalse();
                assertThat(flights.claim(key,enabled,100,5_000)).isInstanceOf(SourceContextCacheFlights.Rejected.class);
            }}
            finally {admin.sql("revoke MAINTAIN on pinpop.source_context_cache_flights from pinpop_auth_runtime").update();}
            admin.sql("update public.flyway_schema_history set checksum=0 where version='24'").update();
            try {for(boolean enabled:List.of(false,true)) {
                assertThat(flights.ready(enabled,5_000)).isFalse();
                assertThat(flights.claim(key,enabled,100,5_000)).isInstanceOf(SourceContextCacheFlights.Rejected.class);
            }}
            finally {admin.sql("update public.flyway_schema_history set checksum=:checksum where version='24'").param("checksum",SourceContextFlightCatalog.CHECKSUM).update();}
        }
    }
    /** Explicit opt-in entrypoint; no real providers, env keys or shared DB configuration. */
    public static void main(String[] args) throws Exception {
        if(!Arrays.equals(args,new String[]{"--run-loopback-comparison"}))
            throw new IllegalArgumentException("explicit --run-loopback-comparison required");
        try {
            start(); var runner=new SourceContextCacheFlightsIntegrationTest();
            runner.clear();runner.twoIndependentJvmsCoalesceButKeepFreshAcquisitionAndOwnKakaoProof("legacy");
            runner.clear();runner.twoIndependentJvmsCoalesceButKeepFreshAcquisitionAndOwnKakaoProof("quality");
            runner.clear();runner.offBaselineReallyDispatchesTwiceAndDifferentContractsStayIndependent();
            System.out.println("W4 opt-in loopback comparison: valid V5 contexts only; Job READY/live latency not measured");
        } finally {stop();}
    }
    static Process child(Server server,String mode,String caption,boolean enabled,long wait) throws Exception {
        return new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-Xmx128m","-cp",System.getProperty("java.class.path"),
                SourceContextFlightProcess.class.getName(),"jdbc:postgresql://127.0.0.1:"+postgres.getMappedPort(5432)+"/pinpop?loggerLevel=OFF",server.uri(),mode,
                Base64.getEncoder().encodeToString(caption.getBytes(java.nio.charset.StandardCharsets.UTF_8)),Boolean.toString(enabled),Long.toString(wait))
                .redirectErrorStream(true).start();
    }
    static void assertChild(Process process,int exit) throws Exception {
        try {assertThat(process.waitFor(12,TimeUnit.SECONDS)).isTrue();String summary=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertThat(process.exitValue()).as(summary).isEqualTo(exit);
            assertThat(summary).contains(exit==0?"VALID|":"FAILED|");System.out.println("W4 child "+summary.strip());
        } finally {if(process.isAlive()){process.destroyForcibly();process.waitFor(5,TimeUnit.SECONDS);}}
    }
    static final class Server implements AutoCloseable {
        final HttpServer server;final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
        final ConcurrentHashMap<String,AtomicInteger> counts=new ConcurrentHashMap<>(); final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        volatile boolean block; final long delay;
        Server(long delay) throws Exception {this.delay=delay;server=HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
            server.createContext("/",exchange->{String path=exchange.getRequestURI().getPath();counts.computeIfAbsent(path,k->new AtomicInteger()).incrementAndGet();
                try {if(path.equals("/gemini")){entered.countDown();if(block)release.await(15,TimeUnit.SECONDS);if(delay>0)Thread.sleep(delay);}
                    byte[] body=(path.equals("/gemini")?SourceContextFlightProcess.RESPONSE:"ok").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);
                }catch(Exception ignored){}finally{exchange.close();}});server.start();}
        int count(String path){return counts.getOrDefault(path,new AtomicInteger()).get();}
        String uri(){return "http://127.0.0.1:"+server.getAddress().getPort();}
        public void close(){release.countDown();server.stop(0);executor.shutdownNow();}
    }
}
