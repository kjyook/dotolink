package com.pinpop.placeenrichment.infrastructure.persistence;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeenrichment.infrastructure.persistence.SharedEnrichmentPolicyTest.shared;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.*;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.service.scheduling.ScheduleSharedEnrichmentService;
import com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService;
import com.pinpop.placeenrichment.application.service.query.ReadSharedEnrichmentService;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation;
import com.pinpop.providerconcurrency.application.service.*;
import com.zaxxer.hikari.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.*;

/** Production scheduling/consumption/query with a five-connection pool and no live providers. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EnrichmentBatchThroughputIntegrationTest {
    final NeutralEnrichmentDatabaseFixture db = new NeutralEnrichmentDatabaseFixture(
            com.pinpop.savedplacecard.integration.MapVisitPostgresFixture.vectorImage());
    HikariDataSource pool;
    JdbcClient jdbc;
    TransactionTemplate transactions;
    JdbcSharedEnrichmentStore store;
    JdbcNeutralEnrichmentAdmission quota;
    ScheduleSharedEnrichmentService scheduler;
    UUID epoch;
    final Map<UUID, NaverPublicPlaceIdentity.Tuple> identities = new ConcurrentHashMap<>();
    final List<SharedEnrichmentSourceProfile> profiles = List.of(shared(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML));
    final SharedEnrichmentConfiguration config = new SharedEnrichmentConfiguration() {
        public boolean queryEnabled() { return true; }
        public boolean admissionEnabled() { return true; }
        public boolean workerEnabled() { return true; }
        public boolean imageCollectionEnabled() { return false; }
        public List<SharedEnrichmentSourceProfile> profiles() { return profiles; }
        public Optional<NeutralEnrichmentBudget> budget() { return Optional.of(NeutralEnrichmentDatabaseFixture.pins().budget()); }
    };
    final ReadSharedPlaceInputUseCase inputs = new ReadSharedPlaceInputUseCase() {
        public Optional<Input> cold(UUID ignored, UUID place) {
            var identity = identities.get(place);
            return Optional.of(new Input(place, identity.digest(), identity.title(), identity.fullAddress(), "ROAD",
                    NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL, List.of("name", "roadAddress")),
                    new QueryRights("e".repeat(64), store.now(), null, null)));
        }
        public boolean current(UUID ignored, Input input) { return input != null && input.permitted(); }
    };
    final NeutralEnrichmentTransactions tx = new NeutralEnrichmentTransactions() {
        public <T> T read(Supplier<T> action) { return transactions.execute(s -> action.get()); }
        public <T> T write(Supplier<T> action) { return transactions.execute(s -> action.get()); }
    };

    @BeforeAll void start() throws Exception {
        startAt(51);
    }

    void startAt(int version) throws Exception {
        db.start(34); db.flyway(version, "migrate"); db.provision();
        var settings = new HikariConfig();
        settings.setJdbcUrl(db.postgres.getJdbcUrl()); settings.setUsername("pinpop_auth_runtime");
        settings.setPassword("neutral-v31-fixture-runtime"); settings.setMaximumPoolSize(5);
        settings.setMinimumIdle(0); settings.setConnectionTimeout(500);
        pool = new HikariDataSource(settings); jdbc = JdbcClient.create(pool);
        transactions = new TransactionTemplate(new JdbcTransactionManager(pool));
        store = new JdbcSharedEnrichmentStore(jdbc); quota = new JdbcNeutralEnrichmentAdmission(jdbc);
        scheduler = new ScheduleSharedEnrichmentService(store, config, inputs, quota);
        epoch = db.admin.sql("select epoch from pinpop.place_runtime_state where singleton").query(UUID.class).single();
        var grant = new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED, false, null,
                new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE, null, null));
        var policy = new SharedUsePolicy(grant, List.of(profiles.getFirst(), shared(EnrichmentSourceProfile.Source.TAVILY_WEB)));
        db.adminTx.execute(s -> { var state = new JdbcSharedUsePolicyState(db.admin);
            state.prepare(0, policy); state.activate(0, policy.digest()); return null; });
    }
    @BeforeEach void ready() {
        db.admin.sql("insert into pinpop.shared_place_enrichment_cleanup(id,image_id,object_key,due_at,supervised_at,cleaned_at) values('00000000-0000-4000-8000-000000000001',null,null,'2000-01-01Z',clock_timestamp(),clock_timestamp()) on conflict do nothing").update();
        db.admin.sql("update pinpop.shared_place_enrichment_cleanup set worker_admission_ready=true, photo_worker_ready=true, supervised_at=clock_timestamp(), cleaned_at=clock_timestamp() where image_id is null").update();
    }
    @AfterEach void clear() {
        db.admin.sql("truncate table pinpop.shared_place_enrichment_roots cascade").update();
        db.admin.sql("truncate table pinpop.neutral_place_enrichment_jobs cascade").update();
    }
    @AfterAll void stop() { try { if (pool != null) pool.close(); } finally { db.close(); } }

    UUID owner() {
        UUID id = UUID.randomUUID();
        db.admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',clock_timestamp(),clock_timestamp())")
                .param("id", id).update(); return id;
    }
    Request request(UUID owner) {
        var identity = NaverPublicPlaceIdentity.fromProjection("합성 식당 " + UUID.randomUUID(), "서울특별시 강남구 합성로 34", null);
        UUID id = identity.publicId().value(); identities.put(id, identity);
        return new Request(owner, epoch, UUID.randomUUID(), id, UUID.randomUUID(), "ac".repeat(32));
    }
    Request anotherCard(Request original, UUID owner) {
        return new Request(owner, epoch, UUID.randomUUID(), original.publicPlaceId(), UUID.randomUUID(), original.bodyDigest());
    }
    Receipt schedule(Request request) { return tx.write(() -> scheduler.schedule(request)); }
    int count(String table) { return db.admin.sql("select count(*) from pinpop." + table).query(Integer.class).single(); }

    @Test void v48AndV49ScheduleAndCleanLegacyReceiptsWithoutPrivateIntentSchema()throws Exception{
        for(int version:new int[]{48,49}){
            var predecessor=new EnrichmentBatchThroughputIntegrationTest();
            try{
                predecessor.startAt(version);predecessor.ready();
                var request=predecessor.request(predecessor.owner());
                assertThat(predecessor.schedule(request).decision()).isEqualTo("SCHEDULED");
                assertThat(predecessor.schedule(request).decision()).isEqualTo("SCHEDULED");
                predecessor.tx.write(()->{
                    predecessor.scheduler.removePrivateCardReceipts(request.owner(),request.cardId());
                    new SharedEnrichmentMaintenanceStore(predecessor.jdbc).purgeMetadata();return true;
                });
                assertThat(predecessor.count("shared_place_enrichment_jobs")).isOne();
                assertThat(predecessor.db.admin.sql("SELECT count(*) FROM pinpop.private_shared_enrichment_receipts WHERE card_id=:card")
                    .param("card",request.cardId()).query(Integer.class).single()).isZero();
                assertThat(predecessor.db.admin.sql("SELECT to_regclass('pinpop.private_enrichment_intents') IS NULL")
                    .query(Boolean.class).single()).isTrue();
            }finally{predecessor.stop();}
        }
    }

    @Test void v47BlocksNewV2ButReadsClaimsAndReplaysAnExistingV1Job() throws Exception {
        var predecessor = new EnrichmentBatchThroughputIntegrationTest();
        try {
            predecessor.startAt(47);
            predecessor.ready();
            assertThat(predecessor.store.photoReady()).isTrue();
            assertThat(predecessor.store.scopedPhotoReady()).isFalse();
            var cold = predecessor.request(predecessor.owner());
            var rejected = predecessor.schedule(cold);
            assertThat(rejected.decision()).isEqualTo("SKIPPED");
            assertThat(rejected.reason()).isEqualTo("CAPABILITY_UNAVAILABLE");
            assertThat(predecessor.count("shared_place_enrichment_jobs")).isZero();
            var previous = predecessor.tx.write(() -> {
                var input = predecessor.inputs.cold(predecessor.epoch, cold.publicPlaceId()).orElseThrow();
                var root = predecessor.store.createRoot(predecessor.epoch, input);
                return predecessor.store.schedule(root, predecessor.profiles, predecessor.config.budget().orElseThrow());
            });
            predecessor.db.admin.sql("""
                update pinpop.shared_place_enrichment_jobs
                set photo_execution_policy='shared-photo-reliability.v1',job_kind='FULL',
                    processing_deadline=requested_at+interval '1200 seconds'
                where id=:id
                """).param("id", previous.id()).update();
            var join = predecessor.anotherCard(cold, cold.owner());
            assertThat(predecessor.schedule(join).decision()).isEqualTo("JOINED");
            assertThat(predecessor.schedule(join).decision()).isEqualTo("JOINED");
            assertThat(predecessor.schedule(cold)).isEqualTo(rejected.withHttpResult(HttpResult.GOOD));
            var claimed = predecessor.tx.write(() -> predecessor.store.claim(previous.id())).orElseThrow();
            assertThat(claimed.reliablePhotos()).isTrue();
            assertThat(claimed.scopedPhotoRecovery()).isFalse();
            assertThat(predecessor.count("shared_place_enrichment_jobs")).isOne();
        } finally {
            predecessor.stop();
        }
    }

    @Test void oneSaveTransactionAdmitsTenAndDoesNotChargeTheEleventhOrReplays() {
        UUID owner = owner(); var requests = java.util.stream.IntStream.range(0, 11).mapToObj(i -> request(owner)).toList();
        var receipts = tx.write(() -> requests.stream().map(scheduler::schedule).toList());
        assertThat(receipts.subList(0, 10)).extracting(Receipt::decision).containsOnly("SCHEDULED");
        assertThat(receipts.getLast().decision()).isEqualTo("SKIPPED");
        assertThat(receipts.getLast().httpResult()).isEqualTo(HttpResult.EXCLUDED);
        assertThat(count("shared_place_enrichment_jobs")).isEqualTo(10);
        assertThat(count("shared_place_enrichment_outbox")).isEqualTo(10);
        assertThat(db.admin.sql("select count(*) from pinpop.private_shared_enrichment_receipts where charged_leader").query(Integer.class).single()).isEqualTo(10);
        assertThat(schedule(requests.getFirst())).isEqualTo(receipts.getFirst());
        assertThat(schedule(anotherCard(requests.getFirst(), owner)).decision()).isEqualTo("JOINED");
        assertThat(schedule(anotherCard(requests.getFirst(), owner())).decision()).isEqualTo("JOINED");
        assertThat(count("shared_place_enrichment_jobs")).isEqualTo(10);
        assertThat(count("shared_place_enrichment_attempts")).isZero();
    }

    @Test void concurrentOwnerAdmissionCannotOvershootTen() throws Exception {
        UUID owner = owner(); var requests = java.util.stream.IntStream.range(0, 12).mapToObj(i -> request(owner)).toList();
        try (var threads = Executors.newFixedThreadPool(12)) {
            var gate = new CountDownLatch(1);
            var futures = requests.stream().map(r -> threads.submit(() -> { gate.await(); return schedule(r); })).toList();
            gate.countDown(); var receipts = new ArrayList<Receipt>();
            for (var future : futures) receipts.add(future.get(10, TimeUnit.SECONDS));
            assertThat(receipts.stream().filter(r -> r.decision().equals("SCHEDULED"))).hasSize(10);
            assertThat(receipts.stream().filter(r -> r.decision().equals("SKIPPED"))).hasSize(2);
            assertThat(count("shared_place_enrichment_jobs")).isEqualTo(10);
        }
    }

    @Test void privateAndSharedLeadersShareTheSameActiveLimit() {
        var privateSeed = db.seed(); db.schedule(privateSeed);
        for (int i = 0; i < 9; i++) assertThat(schedule(request(privateSeed.scope().ownerId())).decision()).isEqualTo("SCHEDULED");
        assertThat(schedule(request(privateSeed.scope().ownerId())).decision()).isEqualTo("SKIPPED");
        assertThat(count("neutral_place_enrichment_jobs")).isOne();
        assertThat(count("shared_place_enrichment_jobs")).isEqualTo(9);
    }

    // Seed completed historical generations, including retained anonymous-card quota receipts.
    // No provider dispatch is needed to exercise the real SQL window predicates.
    Request history(UUID owner, int count, Instant at) {
        var seed = request(owner); assertThat(schedule(seed).decision()).isEqualTo("SCHEDULED");
        UUID job = store.active(seed.publicPlaceId()).orElseThrow().id();
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set photo_execution_policy=null,job_kind=null,reused_snapshot_id=null,requested_at=:at,processing_deadline=:at+interval '300 seconds',terminal_at=:at+interval '1 second',text_status='EMPTY',image_status='EMPTY' where id=:id")
                .param("at", at.atOffset(ZoneOffset.UTC)).param("id", job).update();
        appendHistory(seed, count - 1); return seed;
    }
    void appendHistory(Request seed, int count) {
        if (count == 0) return;
        db.admin.sql("""
            insert into pinpop.shared_place_enrichment_jobs
            select (jsonb_populate_record(null::pinpop.shared_place_enrichment_jobs,
                to_jsonb(j) || jsonb_build_object('id',gen_random_uuid(),'generation',m.g+n))).*
            from pinpop.shared_place_enrichment_jobs j
            cross join (select max(generation) g from pinpop.shared_place_enrichment_jobs where public_place_id=:place) m
            cross join generate_series(1,:count) n where j.public_place_id=:place and j.generation=1
            """).param("place", seed.publicPlaceId()).param("count", count).update();
        db.admin.sql("""
            insert into pinpop.private_shared_enrichment_receipts
              (owner_id,data_epoch,request_id,card_id,contract_revision,request_kind,body_digest,job_id,charged_leader,receipt,created_at,expires_at)
            select :owner,:epoch,gen_random_uuid(),null,'shared-place-v1','QUOTA',repeat('0',64),j.id,true,'{}',j.requested_at,j.requested_at+interval '24 hours'
            from pinpop.shared_place_enrichment_jobs j where j.public_place_id=:place
              and not exists(select 1 from pinpop.private_shared_enrichment_receipts r where r.job_id=j.id and r.charged_leader)
            """).param("owner", seed.owner()).param("epoch", epoch).param("place", seed.publicPlaceId()).update();
    }
    NeutralEnrichmentAdmissionPort.Decision decision(UUID owner, Instant now) { return tx.write(() -> quota.decision(owner, now)); }

    @Test void utcHourAndDayBoundariesIncludeBothPools() {
        Instant now = Instant.parse("2030-11-03T12:30:00Z");
        var privateSeed = db.seed(); var privateJob = db.schedule(privateSeed); UUID owner = privateSeed.scope().ownerId();
        db.admin.sql("update pinpop.neutral_place_enrichment_jobs set requested_at=:at,terminal_at=:at+interval '1 second',status='SKIPPED',terminal_reason='STALE_TARGET',next_attempt_at=null where id=:id")
                .param("at", now.atOffset(ZoneOffset.UTC)).param("id", privateJob.id()).update();
        var history = history(owner, 48, now);
        assertThat(decision(owner, now)).isEqualTo(NeutralEnrichmentAdmissionPort.Decision.ALLOWED);
        appendHistory(history, 1);
        assertThat(decision(owner, now)).isEqualTo(NeutralEnrichmentAdmissionPort.Decision.USER_QUOTA);
        assertThat(decision(owner, Instant.parse("2030-11-03T13:00:00Z"))).isEqualTo(NeutralEnrichmentAdmissionPort.Decision.ALLOWED);
        var secondHour = history(owner, 49, Instant.parse("2030-11-03T11:00:00Z"));
        assertThat(decision(owner, Instant.parse("2030-11-03T13:00:00Z"))).isEqualTo(NeutralEnrichmentAdmissionPort.Decision.ALLOWED);
        appendHistory(secondHour, 1);
        assertThat(decision(owner, Instant.parse("2030-11-03T23:59:59Z"))).isEqualTo(NeutralEnrichmentAdmissionPort.Decision.USER_QUOTA);
        assertThat(decision(owner, Instant.parse("2030-11-04T00:00:00Z"))).isEqualTo(NeutralEnrichmentAdmissionPort.Decision.ALLOWED);
    }

    @Test void globalDayFiveHundredRemainsDistinctFromUserLimits() {
        Instant now = Instant.parse("2030-11-03T12:30:00Z");
        for (int i = 0; i < 4; i++) history(owner(), 100, now.minusSeconds(i * 3600L));
        var last = history(owner(), 99, now);
        UUID freshOwner = owner();
        assertThat(decision(freshOwner, now)).isEqualTo(NeutralEnrichmentAdmissionPort.Decision.ALLOWED);
        appendHistory(last, 1);
        assertThat(decision(freshOwner, now)).isEqualTo(NeutralEnrichmentAdmissionPort.Decision.CAPACITY);
        assertThat(decision(freshOwner, Instant.parse("2030-11-04T00:00:00Z"))).isEqualTo(NeutralEnrichmentAdmissionPort.Decision.ALLOWED);
    }

    @Test void freshCacheHitsAtFullQuotaDoNotCreateJobsOutboxesOrReservations() {
        UUID owner = owner(); var cached = request(owner);
        schedule(cached); var job = tx.write(() -> store.claim(store.active(cached.publicPlaceId()).orElseThrow().id())).orElseThrow();
        assertThat(tx.write(() -> store.publishText(job, graph(), profiles))).isTrue();
        // A real cache hit has at least one usable photo; fresh text with no photos now has a repair/cooldown decision.
        var run=tx.write(()->store.beginImages(job)).orElseThrow();UUID image=UUID.randomUUID();
        var asset=new com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentImageStore.Asset(image,run,profiles.getFirst(),"https://images.example.org","a".repeat(64),"b".repeat(64),320,320,20);
        assertThat(tx.write(()->store.reserveImage(job,asset))).isTrue();assertThat(tx.write(()->store.imageUploaded(job,image,"fixture-version"))).isTrue();
        assertThat(tx.write(()->store.publishImages(job,run,List.of(image),profiles))).isTrue();
        assertThat(tx.write(() -> store.finishImages(job, "READY"))).isTrue();
        for (int i = 0; i < 10; i++) assertThat(schedule(request(owner)).decision()).isEqualTo("SCHEDULED");
        assertThat(schedule(request(owner)).decision()).isEqualTo("SKIPPED");
        assertThat(schedule(anotherCard(cached, owner)).decision()).isEqualTo("CACHE_HIT");
        assertThat(count("shared_place_enrichment_jobs")).isEqualTo(11);
        assertThat(count("shared_place_enrichment_outbox")).isEqualTo(11);
        assertThat(count("shared_place_enrichment_attempts")).isZero();
    }

    @Test void tenAdmittedJobsFinishThroughWorkerAndQueryWhileProviderWaitsReleaseAllDatabaseConnections() throws Exception {
        UUID owner = owner(); var requests = java.util.stream.IntStream.range(0, 10).mapToObj(i -> request(owner)).toList();
        assertThat(tx.write(() -> requests.stream().map(scheduler::schedule).toList())).extracting(Receipt::decision).containsOnly("SCHEDULED");
        var jobs = requests.stream().map(r -> store.active(r.publicPlaceId()).orElseThrow()).toList();
        assertThat(count("shared_place_enrichment_outbox")).isEqualTo(10);
        var observations = new CopyOnWriteArrayList<ProviderConcurrencyObservation>();
        var allWaiting = new CountDownLatch(2);
        var firstStages = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var dispatches = new AtomicInteger();
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, observation -> {
            observations.add(observation);
            if (observation.metricName().equals("pinpop.provider.concurrency.admission.depth") && observation.state().equals("QUEUED")) allWaiting.countDown();
        }); var threads = Executors.newFixedThreadPool(10)) {
            var execution = execution(coordinator, firstStages, release, dispatches);
            var consumer = new ConsumeSharedEnrichmentService(store, store, config, tx, inputs, execution, NeutralEnrichmentUsageCostPort.unknown(), null);
            var futures = jobs.stream().map(job -> threads.submit(() -> consumer.consume(
                    new ConsumePlaceEnrichmentJobUseCase.Request(job.id(), null, job.requestedAt(), ConsumePlaceEnrichmentJobUseCase.SHARED)))).toList();
            try {
                assertThat(firstStages.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(allWaiting.await(10, TimeUnit.SECONDS)).isTrue();
                // All five connections can be borrowed while eight requests hold/wait for provider
                // stages and two wait for request admission. No provider wait owns a transaction.
                var borrowed = new ArrayList<java.sql.Connection>();
                try { for (int i = 0; i < 5; i++) borrowed.add(pool.getConnection()); }
                finally { for (var connection : borrowed) connection.close(); }
                assertThat(pool.getMaximumPoolSize()).isEqualTo(5);
                assertThat(pool.getConnectionTimeout()).isEqualTo(500);
            } finally { release.countDown(); }
            for (var future : futures) assertThat(future.get(20, TimeUnit.SECONDS).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
            assertThat(dispatches).hasValue(20);
            assertThat(count("shared_place_enrichment_attempts")).isEqualTo(20);
            var read = tx.read(() -> new ReadSharedEnrichmentService(store, store, config, () -> true)
                    .read(epoch, requests.stream().map(Request::publicPlaceId).toList()));
            assertThat(read.contents().values()).hasSize(10).allSatisfy(value -> {
                assertThat(value.cacheState()).isEqualTo("FRESH");
                assertThat(value.graph()).isNotNull();
                assertThat(value.processingDeadline()).isNull();
            });
            assertThat(observations.stream().filter(o -> o.metricName().equals("pinpop.provider.concurrency.admission.active")).mapToLong(ProviderConcurrencyObservation::value).max()).hasValue(8);
            assertThat(observations.stream().filter(o -> o.metricName().equals("pinpop.provider.concurrency.admission.depth")).mapToLong(ProviderConcurrencyObservation::value).max()).hasValue(2);
            for (String stage : List.of("NAVER_DIRECT_HTTP", "GEMINI")) {
                assertThat(observations.stream().filter(o -> o.metricName().equals("pinpop.provider.concurrency.stage.inflight") && o.stage().equals(stage))
                        .mapToLong(ProviderConcurrencyObservation::value).max().orElseThrow()).isBetween(1L, 2L);
            }
            for (var job : jobs) {
                var terminal = store.findJob(job.id(), false).orElseThrow();
                assertThat(terminal.terminalAt()).isNotNull();
                assertThat(terminal.deadline()).isEqualTo(job.requestedAt().plusSeconds(1200));
                assertThat(consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(job.id(), null, job.requestedAt(), ConsumePlaceEnrichmentJobUseCase.SHARED)).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
            }
            assertThat(dispatches).hasValue(20);
        } finally { release.countDown(); }
    }

    long syntheticProviderMillis;
    @Test void controlledOneAndTenConsumersMeasureCompletionWithoutChangingProviderOrPoolLimits() throws Exception {
        syntheticProviderMillis=60;
        try {
            for(int concurrency:new int[]{1,10}){
                UUID owner=owner();var requests=java.util.stream.IntStream.range(0,10).mapToObj(i->request(owner)).toList();
                long admittedAt=System.nanoTime();for(var request:requests)assertThat(schedule(request).decision()).isEqualTo("SCHEDULED");
                long admitted=System.nanoTime()-admittedAt;var dispatches=new AtomicInteger();var latency=new CopyOnWriteArrayList<Long>();
                var observations=new CopyOnWriteArrayList<ProviderConcurrencyObservation>();
                try(var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,observations::add);var threads=Executors.newFixedThreadPool(concurrency)){
                    var consumer=new ConsumeSharedEnrichmentService(store,store,config,tx,inputs,execution(coordinator,new CountDownLatch(0),new CountDownLatch(0),dispatches),NeutralEnrichmentUsageCostPort.unknown(),null);
                    long begin=System.nanoTime();var futures=requests.stream().map(r->threads.submit(()->{
                        var job=store.active(r.publicPlaceId()).orElseThrow();var answer=consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(job.id(),null,job.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED));
                        latency.add(System.nanoTime()-begin);return answer;
                    })).toList();
                    for(var future:futures)assertThat(future.get(20,TimeUnit.SECONDS).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
                    assertThat(dispatches).hasValue(20);assertThat(latency).hasSize(10);var sorted=latency.stream().sorted().toList();
                    long active=observations.stream().filter(o->o.metricName().equals("pinpop.provider.concurrency.admission.active")).mapToLong(ProviderConcurrencyObservation::value).max().orElseThrow();
                    assertThat(active).isBetween(1L,(long)Math.min(8,concurrency));assertThat(pool.getMaximumPoolSize()).isEqualTo(5);assertThat(pool.getConnectionTimeout()).isEqualTo(500);
                    System.out.printf(Locale.ROOT,"CONTROLLED consumer=%d jobs=10 providerStageDelayMs=60 admissionMs=%.1f completionP50Ms=%.1f completionP95Ms=%.1f requestActiveMax=%d pool=5 acquisitionMs=500 liveProviderCalls=0%n",concurrency,admitted/1e6,sorted.get(4)/1e6,sorted.get(9)/1e6,active);
                }
            }
        }finally{syntheticProviderMillis=0;}
    }

    @Test void deferredAdmissionDoesNotBurnAReceiptAndResumesAfterActiveQuotaClears(){
        UUID owner=owner();var initial=java.util.stream.IntStream.range(0,10).mapToObj(i->request(owner)).toList();for(var r:initial)assertThat(schedule(r).decision()).isEqualTo("SCHEDULED");
        var pending=request(owner);int before=count("private_shared_enrichment_receipts");
        var deferred=tx.write(()->scheduler.trySchedule(pending));assertThat(deferred.state()).isEqualTo(com.pinpop.placeenrichment.application.port.in.scheduling.TryScheduleSharedEnrichmentUseCase.State.DEFERRED);
        assertThat(deferred.reason()).isEqualTo(com.pinpop.placeenrichment.application.port.in.scheduling.TryScheduleSharedEnrichmentUseCase.Reason.USER_ACTIVE_LIMIT);
        assertThat(count("private_shared_enrichment_receipts")).isEqualTo(before);
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set terminal_at=clock_timestamp(),text_status='FAILED',image_status='FAILED' where public_place_id=:id").param("id",initial.getFirst().publicPlaceId()).update();
        db.admin.sql("update pinpop.shared_place_enrichment_roots set active_job_id=null where public_place_id=:id").param("id",initial.getFirst().publicPlaceId()).update();
        var admitted=tx.write(()->scheduler.trySchedule(pending));assertThat(admitted.state()).isEqualTo(com.pinpop.placeenrichment.application.port.in.scheduling.TryScheduleSharedEnrichmentUseCase.State.ADMITTED);
        assertThat(admitted.job()).isNotNull();assertThat(tx.write(()->scheduler.trySchedule(pending))).isEqualTo(admitted);assertThat(count("private_shared_enrichment_receipts")).isEqualTo(before+1);
    }

    NeutralEnrichmentExecutionPort execution(ProviderConcurrencyCoordinator coordinator, CountDownLatch firstStages,
            CountDownLatch release, AtomicInteger dispatches) {
        return new NeutralEnrichmentExecutionPort() {
            public boolean ready() { return true; }
            public boolean available(NeutralEnrichmentCall.Operation operation) { return true; }
            public Session open(Duration budget) {return openDeadline(System.nanoTime()+budget.toNanos());}
            public Session openShared(long deadline){return openDeadline(deadline);}
            private Session openDeadline(long deadline){
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                var admitted = (AdmissionResult.Granted) coordinator.acquireRequest(new RequestAdmissionCommand(
                        ProviderRoute.PLACE_ENRICHMENT, deadline, () -> false, RequestAdmissionCommand.CallBudgetPolicy.NAVER_DIRECT_ENRICHMENT_V1));
                return new Session() {
                    public boolean cancelled() { return false; }
                    public boolean available(NeutralEnrichmentCall.Operation operation) { return true; }
                    public Permit stage(NeutralEnrichmentCall.Operation operation) {
                        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                        var result = coordinator.acquireStage(new StageAdmissionCommand(admitted.lease(),
                                operation.model() ? ProviderStage.GEMINI : ProviderStage.NAVER_DIRECT_HTTP, deadline, () -> false));
                        if (!(result instanceof StageAdmissionResult.Granted granted)) throw new NeutralEnrichmentExecutionPort.Interrupted();
                        var permit = granted.lease();
                        return new Permit() {
                            public void dispatched() { permit.bindExecutionOwner(); permit.recordDispatch(1); }
                            public void complete(String outcome) { permit.complete(outcome, "PROVIDER_TERMINAL"); }
                            public void close() { permit.close(); }
                        };
                    }
                    public Run execute(MapFirstSourceSelection.TargetProfile target, NeutralEnrichmentCallAccess access) { throw new AssertionError("shared execution required"); }
                    public Run executeShared(MapFirstSourceSelection.TargetProfile target, NeutralEnrichmentCallAccess access, String profile) {
                        for (var operation : List.of(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP, NeutralEnrichmentCall.Operation.MODEL_MAP)) {
                            var request = operation.model()
                                    ? new NeutralEnrichmentDispatch(operation, Map.of(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML, Set.of("parking")),
                                        Set.of(), Set.of("name", "address"), Set.of(), NeutralEnrichmentDispatch.Purpose.JOINT_NAVER)
                                    : new NeutralEnrichmentDispatch(operation, Map.of(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML, Set.of("parking")),
                                        Set.of("name", "address"), Set.of(), Set.of());
                            try (var reservation = access.reserve(request)) {
                                reservation.beforeDispatch();
                                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                                if (!operation.model()) { firstStages.countDown(); await(release); }
                                if(syntheticProviderMillis>0)try{Thread.sleep(syntheticProviderMillis);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}
                                dispatches.incrementAndGet();
                                reservation.complete(new NeutralEnrichmentCallAccess.Observation(NeutralEnrichmentCall.Outcome.SUCCEEDED, 1, 1,
                                        null, null, null, null, null, operation.model() ? 0 : 1, 0, 0));
                            }
                        }
                        return new Run(graph(), NaverDirectImageCandidates.empty());
                    }
                    public void close() { admitted.lease().close(); }
                };
            }
        };
    }
    static void await(CountDownLatch latch) {
        try { assertThat(latch.await(15, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
    }

    @Test void expiredQueuedJobsAreTerminalizedWithoutOpeningProvidersOrExtendingTheirDeadline() {
        var request = request(owner()); schedule(request);
        var job = store.active(request.publicPlaceId()).orElseThrow();
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '1201 seconds',processing_deadline=processing_deadline-interval '1201 seconds' where id=:id")
                .param("id", job.id()).update();
        var expired = store.findJob(job.id(), false).orElseThrow();
        var execution = org.mockito.Mockito.mock(NeutralEnrichmentExecutionPort.class);
        org.mockito.Mockito.when(execution.ready()).thenReturn(true);
        var consumer = new ConsumeSharedEnrichmentService(store, store, config, tx, inputs, execution, NeutralEnrichmentUsageCostPort.unknown(), null);
        var message = new ConsumePlaceEnrichmentJobUseCase.Request(job.id(), null, expired.requestedAt(), ConsumePlaceEnrichmentJobUseCase.SHARED);
        consumer.consume(message);
        assertThat(consumer.consume(message).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
        var terminal = store.findJob(job.id(), false).orElseThrow();
        assertThat(terminal.terminalAt()).isNotNull();
        assertThat(terminal.deadline()).isEqualTo(expired.deadline());
        assertThat(terminal.deadline()).isEqualTo(expired.requestedAt().plusSeconds(1200));
        org.mockito.Mockito.verify(execution, org.mockito.Mockito.never()).open(org.mockito.ArgumentMatchers.any());
        assertThat(count("shared_place_enrichment_attempts")).isZero();
    }

    @Test void providerPermitWaitingUsesTheOriginalJobDeadlineAndCannotPublishLate() {
        var request = request(owner()); schedule(request);
        var initial = store.active(request.publicPlaceId()).orElseThrow();
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '1198 seconds',processing_deadline=processing_deadline-interval '1198 seconds' where id=:id")
                .param("id", initial.id()).update();
        var job = store.findJob(initial.id(), false).orElseThrow();
        var dispatches = new AtomicInteger();
        var observations = new CopyOnWriteArrayList<ProviderConcurrencyObservation>();
        try (var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, observations::add)) {
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            var command = new RequestAdmissionCommand(ProviderRoute.PLACE_ENRICHMENT, deadline, () -> false,
                    RequestAdmissionCommand.CallBudgetPolicy.NAVER_DIRECT_ENRICHMENT_V1);
            try (var first = ((AdmissionResult.Granted) coordinator.acquireRequest(command)).lease();
                 var second = ((AdmissionResult.Granted) coordinator.acquireRequest(command)).lease();
                 var firstStage = ((StageAdmissionResult.Granted) coordinator.acquireStage(new StageAdmissionCommand(first, ProviderStage.NAVER_DIRECT_HTTP, deadline, () -> false))).lease();
                 var secondStage = ((StageAdmissionResult.Granted) coordinator.acquireStage(new StageAdmissionCommand(second, ProviderStage.NAVER_DIRECT_HTTP, deadline, () -> false))).lease()) {
                var consumer = new ConsumeSharedEnrichmentService(store, store, config, tx, inputs,
                        execution(coordinator, new CountDownLatch(0), new CountDownLatch(0), dispatches), NeutralEnrichmentUsageCostPort.unknown(), null);
                consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(job.id(), null, job.requestedAt(), ConsumePlaceEnrichmentJobUseCase.SHARED));
                tx.write(store::supervise);
                var terminal = store.findJob(job.id(), false).orElseThrow();
                assertThat(terminal.terminalAt()).isNotNull();
                assertThat(terminal.deadline()).isEqualTo(job.deadline());
                assertThat(dispatches).hasValue(0);
                assertThat(observations).anySatisfy(observation -> {
                    assertThat(observation.metricName()).isEqualTo("pinpop.provider.concurrency.stage.wait");
                    assertThat(observation.stage()).isEqualTo("NAVER_DIRECT_HTTP");
                    assertThat(observation.outcome()).isEqualTo("DEADLINE_EXPIRED");
                    assertThat(observation.state()).isEqualTo("REMOVED");
                    assertThat(observation.durationNanos()).isPositive();
                });
                assertThat(store.calls(job.id())).hasSize(1).allSatisfy(call -> assertThat(call.state()).isNotEqualTo("DISPATCHED"));
                assertThat(tx.write(() -> store.publishText(job, graph(), profiles))).isFalse();
            }
        }
    }

    NeutralEnrichmentResult graph() {
        Instant now = store.now(); UUID citation = UUID.randomUUID(), fact = UUID.randomUUID();
        var fields = new EnumMap<MapFirstTypes.Field, NeutralEnrichmentResult.FieldState>(MapFirstTypes.Field.class);
        NeutralEnrichmentResult.PRACTICAL.forEach(f -> fields.put(f, NeutralEnrichmentResult.FieldState.unknown()));
        fields.put(MapFirstTypes.Field.PARKING, new NeutralEnrichmentResult.FieldState(NeutralEnrichmentResult.Applicability.APPLICABLE,
                NeutralEnrichmentResult.FieldStatus.PRESENT, List.of(fact)));
        return new NeutralEnrichmentResult(NeutralEnrichmentResult.Status.PARTIAL, NeutralEnrichmentResult.POLICY, now,
                NeutralEnrichmentResult.Reason.SOURCE_INCOMPLETE, fields,
                List.of(new MapFirstSnapshot.Fact(fact, MapFirstTypes.Field.PARKING, "주차 가능", List.of(citation))),
                List.of(new NeutralEnrichmentResult.Citation(citation, NeutralEnrichmentResult.SourceKind.NAVER_PLACE_OBSERVATION,
                        NeutralEnrichmentResult.RetrievalMethod.NAVER_DIRECT_HTTP, "https://example.com", "a".repeat(64), now, null)),
                List.of(), List.of(), List.of(), null);
    }
}
