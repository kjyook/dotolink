package com.pinpop.placeenrichment.infrastructure.persistence;
import com.pinpop.placeenrichment.application.service.photorepair.OperatorPhotoRepair;
import com.pinpop.placeenrichment.application.port.in.photorepair.OperatorPhotoRepairUseCase;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorPhotoRepairStore.StoredResult;
import com.pinpop.auth.application.service.operator.OperatorAuthorityService;
import com.pinpop.auth.infrastructure.operator.JdbcOperatorAuthorityStore;
import com.pinpop.placeidentity.application.port.in.NaverServicePolicy;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import com.pinpop.placeidentity.application.service.SharedPlaceInputService;
import com.pinpop.placeidentity.infrastructure.JdbcSharedPlaceInputStore;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.service.consumer.*;
import com.pinpop.placeenrichment.application.service.scheduling.ScheduleSharedEnrichmentService;
import com.pinpop.placeenrichment.application.service.query.ReadSharedEnrichmentService;
import com.pinpop.placeenrichment.application.service.query.SharedQueryInputPolicy;
import com.pinpop.placeenrichment.bootstrap.neutral.SharedEnrichmentSettings;
import com.pinpop.placeenrichment.application.service.mapfirst.SharedPhotoAcquisitionService;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.infrastructure.naver.JointNaverLoopbackFixture;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import com.pinpop.placeimage.infrastructure.codec.ScopedImageLoopbackFixture;
import com.pinpop.placeimage.bootstrap.worker.SharedImageWorkerConfiguration.SharedImageWorker;
import com.pinpop.placeimage.application.port.out.SharedImageObjectStore;
import com.pinpop.placeimage.infrastructure.storage.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.assertj.core.api.Assertions.*;
/** Real DB/outbox/consumer, bounded loopback acquisition, packaged decoder, private objects and query. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SharedPhotoReliabilityIntegrationTest {
    final EnrichmentBatchThroughputIntegrationTest f=new EnrichmentBatchThroughputIntegrationTest();
    final AtomicInteger naverGets=new AtomicInteger(),imageGets=new AtomicInteger(),fullExecutions=new AtomicInteger();
    final AtomicBoolean failImages=new AtomicBoolean(),emptyImages=new AtomicBoolean(),interruptAfterPut=new AtomicBoolean();
    final AtomicBoolean rateLimitedImage = new AtomicBoolean();
    final List<Long> imageRequestTimes = new CopyOnWriteArrayList<>();
    HttpServer server;URI origin;HttpClient http;ProcessImageCodec codec;JointNaverLoopbackFixture direct;
    LocalSharedImageObjectStore objects;Path directory;ConsumeSharedEnrichmentService consumer;ScheduleSharedEnrichmentService scheduler;
    SharedEnrichmentConfiguration config;SharedEnrichmentImageStageService imageStage;
    final com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase recommendation=org.mockito.Mockito.mock(com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase.class);
    final com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator concurrency=new com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator(com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{});
    @BeforeAll void start()throws Exception{
        f.start();directory=Files.createTempDirectory("photo-reliability-objects-").toRealPath();
        objects=new LocalSharedImageObjectStore(directory,SharedImageWorkloadCredentials.Role.WORKER_WRITE);codec=new ProcessImageCodec();http=HttpClient.newHttpClient();
        ScopedImageLoopbackFixture.install(codec);
        var constructor = SharedImageWorker.class.getDeclaredConstructor(SharedImageObjectStore.class, ProcessImageCodec.class);
        constructor.setAccessible(true);
        var scopedWorker = constructor.newInstance(objects, codec);
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        origin=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
        server.createContext("/naver",e->{naverGets.incrementAndGet();respond(e,page(null,URLDecoder.decode(e.getRequestURI().getRawQuery().substring(5),java.nio.charset.StandardCharsets.UTF_8)),"text/html");});
        server.createContext("/restaurant/",e->{naverGets.incrementAndGet();respond(e,page(e.getRequestURI().getPath().split("/")[2],null),"text/html");});
        var image=new java.awt.image.BufferedImage(160,160,java.awt.image.BufferedImage.TYPE_INT_RGB);var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",bytes);image.flush();
        server.createContext("/image", e -> {
            imageGets.incrementAndGet();
            imageRequestTimes.add(System.nanoTime());
            if (rateLimitedImage.compareAndSet(true, false)) {
                e.getResponseHeaders().set("Retry-After", "0");
                e.sendResponseHeaders(429, -1);
                e.close();
            } else if (failImages.get()) {
                e.sendResponseHeaders(503, -1);
                e.close();
            } else {
                respond(e, bytes.toByteArray(), "image/png");
            }
        });server.start();direct=new JointNaverLoopbackFixture(origin,target->origin.resolve("/naver?name="+URLEncoder.encode(target.target().name(),java.nio.charset.StandardCharsets.UTF_8)));
        config=new SharedEnrichmentConfiguration(){public boolean queryEnabled(){return true;}public boolean admissionEnabled(){return true;}public boolean workerEnabled(){return true;}public boolean imageCollectionEnabled(){return true;}public List<SharedEnrichmentSourceProfile> profiles(){return f.profiles;}public Optional<NeutralEnrichmentBudget> budget(){return f.config.budget();}};
        scheduler=new ScheduleSharedEnrichmentService(f.store,config,f.inputs,f.quota);
        var io=new SharedPlaceImageWorkerUseCase(){
            public boolean ready(){return true;}public boolean cleanupReady(){return true;}
            public Encoded process(URI url,Duration remaining){throw new AssertionError("new persisted policy must select reliable codec");}
            public Encoded processReliable(URI url,Duration remaining){
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                if(failImages.get())throw new Failure(FailureReason.CONNECTION,0);
                try{assertThat(url.getHost()).isEqualTo("images.example.org");var input=http.send(HttpRequest.newBuilder(origin.resolve("/image")).GET().build(),HttpResponse.BodyHandlers.ofByteArray()).body();
                    var result=codec.encodeShared(input,remaining);return new Encoded(result.bytes(),result.width(),result.height(),result.sourceShortSide());
                }catch(Exception failed){throw new IllegalStateException(failed);}
            }
            public Encoded processReliable(URI url,Duration remaining,Runnable beforeStart){
                beforeStart.run();return processReliable(url,remaining);
            }
            public String scopedHostToken(URI url) { return scopedWorker.scopedHostToken(url); }
            public Encoded processScoped(URI url, Duration remaining, Map<String, Long> hostWaits) {
                return processScoped(url,remaining,hostWaits,()->{});
            }
            public Encoded processScoped(URI url, Duration remaining, Map<String, Long> hostWaits,Runnable beforeStart) {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                assertThat(url.getHost()).isEqualTo("images.example.org");
                var loopback = URI.create("https://images.example.org:" + origin.getPort() + "/image");
                return scopedWorker.processScoped(loopback, remaining, hostWaits,beforeStart);
            }
            public String put(UUID id,byte[] data,Duration remaining){assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();String version=objects.put(id,data,remaining);if(interruptAfterPut.get())Thread.currentThread().interrupt();return version;}
            public boolean delete(UUID id,Duration remaining){return objects.deleteAllVersions(id,remaining);}
        };
        var engine=new com.pinpop.placeenrichment.bootstrap.worker.NeutralEnrichmentWorkerAdapter(org.mockito.Mockito.mock(DirectPlaceObservationPort.class),direct.adapter,null,null,null,null,concurrency);
        var execution=new NeutralEnrichmentExecutionPort(){
            public boolean ready(){return true;}public boolean available(NeutralEnrichmentCall.Operation operation){return operation==NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP;}
            public Session open(Duration budget){assertThat(budget).isLessThanOrEqualTo(SharedPhotoExecution.TOTAL);return wrap(engine.open(budget));}
            public Session openShared(long deadline){return wrap(engine.openShared(deadline));}
            private Session wrap(Session delegate){return new Session(){
                public boolean cancelled(){return delegate.cancelled();}public boolean available(NeutralEnrichmentCall.Operation operation){return operation==NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP;}
                public Permit stage(NeutralEnrichmentCall.Operation operation){assertThat(operation).isEqualTo(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP);return delegate.stage(operation);}
                public Run execute(MapFirstSourceSelection.TargetProfile target,NeutralEnrichmentCallAccess access){throw new AssertionError("private execution forbidden");}
                public Run executePhotoRepair(MapFirstSourceSelection.TargetProfile target,NeutralEnrichmentCallAccess access){return delegate.executePhotoRepair(target,access);}
                public Run executeShared(MapFirstSourceSelection.TargetProfile target,NeutralEnrichmentCallAccess access,String profile){fullExecutions.incrementAndGet();var acquired=executePhotoRepair(target,access);return new Run(f.graph(),acquired.images());}
                public void close(){delegate.close();}
            };}
        };
        imageStage=new SharedEnrichmentImageStageService(f.store,f.store,f.store,config,f.tx,f.inputs,io);
        consumer=new ConsumeSharedEnrichmentService(f.store,f.store,config,f.tx,f.inputs,execution,NeutralEnrichmentUsageCostPort.unknown(),imageStage).withRecommendation(recommendation);
    }
    @BeforeEach void ready(){f.ready();f.identities.clear();failImages.set(false);emptyImages.set(false);interruptAfterPut.set(false);rateLimitedImage.set(false);imageRequestTimes.clear();naverGets.set(0);imageGets.set(0);fullExecutions.set(0);org.mockito.Mockito.clearInvocations(recommendation);scheduler.withTelemetry(SharedEnrichmentTelemetry.noop());consumer.withTelemetry(SharedEnrichmentTelemetry.noop());imageStage.withTelemetry(SharedEnrichmentTelemetry.noop());}
    @AfterEach void clear(){f.db.admin.sql("delete from pinpop.operator_photo_repair_receipts").update();f.db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch where singleton").param("epoch",f.epoch).update();f.clear();}
    @AfterAll void stop()throws Exception{try{if(server!=null)server.stop(0);if(direct!=null)direct.close();if(http!=null)http.close();if(codec!=null)codec.close();concurrency.close();if(directory!=null)try(var files=Files.walk(directory)){for(var path:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}}finally{f.stop();}}
    Receipt schedule(Request request){f.ready();return f.tx.write(()->scheduler.schedule(request));}
    void consume(UUID id){var job=f.store.findJob(id,false).orElseThrow();assertThat(consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(id,null,job.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED)).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);}
    com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase.Content read(UUID place){return f.tx.read(()->new ReadSharedEnrichmentService(f.store,f.store,config,()->true).read(f.epoch,List.of(place)).contents().get(place));}
    @ParameterizedTest @ValueSource(ints={5,10}) void allConcurrentPlacesPublishPhotosAfterLongCodecQueueWait(int count)throws Exception{
        UUID owner=f.owner();var requests=java.util.stream.IntStream.range(0,count).mapToObj(i->f.request(owner)).toList();
        assertThat(f.tx.write(()->requests.stream().map(scheduler::schedule).toList())).extracting(Receipt::decision).containsOnly("SCHEDULED");
        UUID lease=UUID.randomUUID();var messages=new ArrayList<com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentOutboxStore.Message>();
        while(messages.size()<count){var batch=f.tx.write(()->f.store.claimMessages(lease));assertThat(batch).isNotEmpty();messages.addAll(batch);for(var message:batch)assertThat(f.tx.write(()->f.store.messagePublished(message.id(),lease))).isTrue();}assertThat(messages).hasSize(count);
        var field=ProcessImageCodec.class.getDeclaredField("sharedCapacity");field.setAccessible(true);var permits=(Semaphore)field.get(codec);permits.acquire(2);
        try(var workers=Executors.newVirtualThreadPerTaskExecutor()){
            var futures=messages.stream().map(message->{return workers.submit(()->consume(message.jobId()));}).toList();
            try{long until=System.nanoTime()+Duration.ofSeconds(15).toNanos();while(permits.getQueueLength()<count&&System.nanoTime()<until)Thread.sleep(20);
            for(var future:futures)if(future.isDone())future.get();
            assertThat(permits.getQueueLength()).as("terminal outcomes %s",f.db.admin.sql("select text_status||'/'||image_status||'/'||coalesce(terminal_reason,'-') from pinpop.shared_place_enrichment_jobs").query(String.class).list()).isEqualTo(count);assertThat(f.pool.getHikariPoolMXBean().getActiveConnections()).isZero();
            Thread.sleep(5100);assertThat(futures).noneMatch(Future::isDone);
            }finally{permits.release(2);}
            for(var future:futures)future.get(30,TimeUnit.SECONDS);
        }
        for(var request:requests){var result=read(request.publicPlaceId());assertThat(result.images()).hasSize(1);assertThat(result.images().getFirst().width()).isEqualTo(160);assertThat(result.imageStatus()).isEqualTo("READY");assertThat(result.graph()).isNotNull();}
        assertThat(naverGets).hasValue(count*2);assertThat(imageGets).hasValue(count);assertThat(f.count("shared_place_enrichment_attempts")).isEqualTo(count);
    }
    @Test void scopedWorkerReleasesCodecAndDbDuring429WaitThenPublishes() throws Exception {
        var request = f.request(f.owner());
        assertThat(schedule(request).decision()).isEqualTo("SCHEDULED");
        var job = f.store.active(request.publicPlaceId()).orElseThrow();
        assertThat(job.scopedPhotoRecovery()).isTrue();
        var permitsField = ProcessImageCodec.class.getDeclaredField("sharedCapacity");
        permitsField.setAccessible(true);
        var permits = (Semaphore) permitsField.get(codec);
        var childrenField = ProcessImageCodec.class.getDeclaredField("children");
        childrenField.setAccessible(true);
        var children = (Set<?>) childrenField.get(codec);
        var observed = new AtomicBoolean();
        imageStage.withTelemetry(new SharedEnrichmentTelemetry() {
            @Override public void imageEvent(ImageEvent event, int count) {
                if (event != ImageEvent.HOST_COOLDOWN) return;
                assertThat(children).isEmpty();
                assertThat(permits.availablePermits()).isEqualTo(2);
                assertThat(f.pool.getHikariPoolMXBean().getActiveConnections()).isZero();
                observed.set(true);
            }
        });
        rateLimitedImage.set(true);
        consume(job.id());
        assertThat(observed).isTrue();
        assertThat(imageRequestTimes).hasSize(2);
        assertThat(imageRequestTimes.getLast() - imageRequestTimes.getFirst()).isGreaterThanOrEqualTo(Duration.ofSeconds(1).toNanos());
        assertThat(read(request.publicPlaceId()).images()).hasSize(1);
        assertThat(naverGets).hasValue(2);
        assertThat(f.count("shared_place_enrichment_attempts")).isOne();
    }

    @Test void explicitRepairJoinsAndChargesOnceWhilePreservingTextAndNeverRepeatsFullExecution()throws Exception{
        var original=f.request(f.owner());assertThat(schedule(original).decision()).isEqualTo("SCHEDULED");export(original,"full-pending");failImages.set(true);consume(f.store.active(original.publicPlaceId()).orElseThrow().id());
        export(original,"failed");var before=read(original.publicPlaceId());assertThat(before.imageStatus()).isEqualTo("FAILED");assertThat(before.graph()).isNotNull();
        var snapshot=f.db.admin.sql("select to_jsonb(s)::text from pinpop.shared_place_enrichment_snapshots s").query(String.class).single();
        assertThat(schedule(f.anotherCard(original,f.owner())).decision()).isEqualTo("COOLDOWN");
        // Advance only terminal metadata; snapshot/source-use/freshness are deliberately untouched.
        f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '16 minutes',processing_deadline=processing_deadline-interval '16 minutes',terminal_at=terminal_at-interval '16 minutes' where terminal_at is not null").update();
        f.db.admin.sql("update pinpop.shared_place_enrichment_roots set retry_after=clock_timestamp()-interval '1 second'").update();
        var a=f.anotherCard(original,f.owner());var b=f.anotherCard(original,f.owner());
        try(var workers=Executors.newVirtualThreadPerTaskExecutor()){
            var first=workers.submit(()->schedule(a));var second=workers.submit(()->schedule(b));
            assertThat(List.of(first.get().decision(),second.get().decision())).containsExactlyInAnyOrder("SCHEDULED","JOINED");
        }
        var repair=f.store.active(original.publicPlaceId()).orElseThrow();assertThat(repair.photoRepair()).isTrue();assertThat(repair.scopedPhotoRecovery()).isTrue();assertThat(repair.textStatus()).isEqualTo(before.textStatus());
        assertThat(repair.deadline()).isEqualTo(repair.requestedAt().plusSeconds(1200));assertThat(schedule(a).decision()).isIn("SCHEDULED","JOINED");
        var pending=read(original.publicPlaceId());assertThat(pending.graph()).isEqualTo(before.graph());assertThat(pending.cacheState()).isEqualTo("REFRESHING");assertThat(pending.imageStatus()).isEqualTo("PENDING");
        export(original,"repair-pending");failImages.set(false);consume(repair.id());export(original,"ready");var after=read(original.publicPlaceId());
        assertThat(after.images()).hasSize(1);assertThat(after.graph()).isEqualTo(before.graph());assertThat(after.researchedAt()).isEqualTo(before.researchedAt());assertThat(after.freshUntil()).isEqualTo(before.freshUntil());
        assertThat(f.db.admin.sql("select to_jsonb(s)::text from pinpop.shared_place_enrichment_snapshots s").query(String.class).single()).isEqualTo(snapshot);
        assertThat(fullExecutions).hasValue(1);assertThat(f.store.calls(repair.id())).hasSize(1).allSatisfy(call->assertThat(call.operation()).isEqualTo(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP));
        org.mockito.Mockito.verify(recommendation,org.mockito.Mockito.times(1)).prepare(original.publicPlaceId(),com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase.Preparation.TEXT_PUBLISHED);
        assertThat(f.db.admin.sql("select count(*) from pinpop.private_shared_enrichment_receipts where charged_leader").query(Integer.class).single()).isEqualTo(2);
        assertThat(schedule(f.anotherCard(original,f.owner())).decision()).isEqualTo("CACHE_HIT");
        f.db.admin.sql("update pinpop.shared_place_enrichment_source_uses set revoked_at=clock_timestamp()").update();export(original,"revoked");
        var manifest=Map.of("cardId",original.cardId(),"dataEpoch",f.epoch,"files",artifacts);
        Files.write(Path.of("build/server-photo-reliability/manifest.json"),tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(manifest));
    }
    private com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Job seedText(String image,boolean legacy){
        var request=f.request(f.owner());assertThat(schedule(request).decision()).isEqualTo("SCHEDULED");var pending=f.store.active(request.publicPlaceId()).orElseThrow();
        if(legacy)f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set photo_execution_policy=null,job_kind=null,reused_snapshot_id=null,processing_deadline=requested_at+interval '300 seconds' where id=:id").param("id",pending.id()).update();
        var claim=f.tx.write(()->f.store.claim(pending.id())).orElseThrow();assertThat(f.tx.write(()->f.store.publishText(claim,f.graph(),f.profiles))).isTrue();assertThat(f.tx.write(()->f.store.finishImages(claim,image))).isTrue();return f.store.findJob(claim.id(),false).orElseThrow();
    }
    Request newRequest(com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Job job){return new Request(f.owner(),f.epoch,UUID.randomUUID(),job.input().publicPlaceId(),UUID.randomUUID(),"ac".repeat(32));}
    void ageTerminal(int seconds){f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-(:age*interval '1 second'),processing_deadline=processing_deadline-(:age*interval '1 second'),terminal_at=terminal_at-(:age*interval '1 second') where terminal_at is not null").param("age",seconds).update();f.db.admin.sql("update pinpop.shared_place_enrichment_roots set retry_after=clock_timestamp()-interval '1 second'").update();}
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void emptyCooldownAppliesToFreshTextAndHistoricalRowsAndOnlyNewRequestsRepair(boolean legacy){
        var first=seedText("EMPTY",legacy);assertThat(read(first.input().publicPlaceId()).graph()).isNotNull();var cooldown=newRequest(first);assertThat(schedule(cooldown).decision()).isEqualTo("COOLDOWN");
        ageTerminal(86401);assertThat(schedule(cooldown).decision()).isEqualTo("COOLDOWN");assertThat(schedule(newRequest(first)).decision()).isEqualTo("SCHEDULED");var repair=f.store.active(first.input().publicPlaceId()).orElseThrow();assertThat(repair.photoRepair()).isTrue();assertThat(repair.reusedSnapshotId()).isNotNull();
        assertThat(f.count("shared_place_enrichment_attempts")).isZero();assertThat(naverGets).hasValue(0);
    }
    @Test void skippedRepairRequiresActualWorkerReadiness(){
        var first=seedText("SKIPPED",false);f.db.admin.sql("update pinpop.shared_place_enrichment_cleanup set worker_admission_ready=false where image_id is null").update();
        assertThat(f.tx.write(()->scheduler.schedule(newRequest(first))).decision()).isEqualTo("SKIPPED");
        assertThat(schedule(newRequest(first)).decision()).isEqualTo("SCHEDULED");
    }
    @Test void newFailureUsesSixtySecondsButPhotoProjectionAndReplayPreservePersistedHistoricalCooldown(){
        var first=seedText("FAILED",false);
        var root=f.store.root(f.epoch,first.input().publicPlaceId(),false).orElseThrow();
        assertThat(root.retryAfter()).isEqualTo(first.terminalAt().plusSeconds(60));
        var request=newRequest(first);
        var receipt=schedule(request);
        assertThat(receipt.decision()).isEqualTo("COOLDOWN");
        // A historical fifteen-minute value remains authoritative after a binary upgrade.
        var historical=first.terminalAt().plusSeconds(900);
        f.db.admin.sql("update pinpop.shared_place_enrichment_roots set retry_after=:retry where id=:id")
            .param("retry",java.sql.Timestamp.from(historical)).param("id",root.id()).update();
        var retained=f.store.root(f.epoch,first.input().publicPlaceId(),false).orElseThrow();
        assertThat(f.store.photoRetryAfter(retained)).contains(historical);
        assertThat(schedule(newRequest(first)).retryAfter()).isEqualTo(historical);
        var replay=schedule(request);
        assertThat(replay).usingRecursiveComparison().ignoringFields("httpResult").isEqualTo(receipt);
        assertThat(replay.httpResult()).isEqualTo(com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.HttpResult.GOOD);
        assertThat(f.store.root(f.epoch,first.input().publicPlaceId(),false).orElseThrow().retryAfter()).isEqualTo(historical);
        assertThat(f.count("shared_place_enrichment_attempts")).isZero();
        assertThat(naverGets).hasValue(0);
        assertThat(read(first.input().publicPlaceId()).graph()).isNotNull();
    }
    @ParameterizedTest @ValueSource(strings={"FULL_QUEUE_FULL","FULL_WAIT_TIMEOUT","PHOTO_QUEUE_FULL","PHOTO_WAIT_TIMEOUT"})
    void requestPermitRejectionHasNoCallAndTerminatesAtomicallyWithSixtySecondCooldown(String mode){
        com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Job pending;
        UUID retained=null;
        if(mode.startsWith("PHOTO")){
            var first=seedText("FAILED",false);retained=f.store.root(f.epoch,first.input().publicPlaceId(),false).orElseThrow().snapshot();
            ageTerminal(61);schedule(newRequest(first));pending=f.store.active(first.input().publicPlaceId()).orElseThrow();
        }else{var request=f.request(f.owner());schedule(request);pending=f.store.active(request.publicPlaceId()).orElseThrow();}
        var reason=mode.endsWith("QUEUE_FULL")?NeutralEnrichmentExecutionPort.PermitFailure.QUEUE_FULL:NeutralEnrichmentExecutionPort.PermitFailure.WAIT_TIMEOUT;
        var rejecting=requestRejecting(()->{},reason);
        var result=rejecting.consume(new ConsumePlaceEnrichmentJobUseCase.Request(pending.id(),null,pending.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED));
        assertThat(result.outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
        var terminal=f.store.findJob(pending.id(),false).orElseThrow();var root=f.store.root(f.epoch,pending.input().publicPlaceId(),false).orElseThrow();
        assertThat(terminal.imageStatus()).isEqualTo("FAILED");assertThat(terminal.textStatus()).isEqualTo(mode.startsWith("PHOTO")?pending.textStatus():"FAILED");
        assertThat(root.retryAfter()).isEqualTo(terminal.terminalAt().plusSeconds(60));
        assertThat(f.db.admin.sql("select terminal_reason from pinpop.shared_place_enrichment_jobs where id=:id").param("id",pending.id()).query(String.class).single())
            .isEqualTo(reason==NeutralEnrichmentExecutionPort.PermitFailure.QUEUE_FULL?"PROVIDER_UNAVAILABLE":"DEADLINE");
        if(retained!=null){assertThat(root.snapshot()).isEqualTo(retained);assertThat(read(pending.input().publicPlaceId()).graph()).isNotNull();}
        assertThat(f.store.calls(pending.id())).isEmpty();assertThat(naverGets).hasValue(0);assertThat(imageGets).hasValue(0);
    }
    private ConsumeSharedEnrichmentService requestRejecting(Runnable before,NeutralEnrichmentExecutionPort.PermitFailure reason){
        var rejected=new NeutralEnrichmentExecutionPort(){
            public boolean ready(){return true;}public boolean available(NeutralEnrichmentCall.Operation operation){return true;}
            public Session open(Duration budget){throw new AssertionError("shared deadline required");}
            public Session openShared(long deadline){before.run();throw new PermitRejected(PermitBoundary.REQUEST,reason);}
        };
        return new ConsumeSharedEnrichmentService(f.store,f.store,config,f.tx,f.inputs,rejected,NeutralEnrichmentUsageCostPort.unknown(),null);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void actualSharedControlSettlesProvenStageTimeoutButKeepsFailedCasUnknown(boolean loseFence){
        var request=f.request(f.owner());schedule(request);var pending=f.store.active(request.publicPlaceId()).orElseThrow();
        var rejected=new NeutralEnrichmentExecutionPort(){
            public boolean ready(){return true;}public boolean available(NeutralEnrichmentCall.Operation operation){return true;}
            public Session open(Duration budget){throw new AssertionError();}
            public Session openShared(long deadline){return new Session(){
                public boolean cancelled(){return false;}public boolean available(NeutralEnrichmentCall.Operation operation){return true;}
                public Permit stage(NeutralEnrichmentCall.Operation operation){
                    if(loseFence)f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set fence=fence+1 where id=:id").param("id",pending.id()).update();
                    throw new PermitRejected(PermitBoundary.STAGE,PermitFailure.WAIT_TIMEOUT);
                }
                public Run execute(MapFirstSourceSelection.TargetProfile target,NeutralEnrichmentCallAccess access){throw new AssertionError();}
                public Run executeShared(MapFirstSourceSelection.TargetProfile target,NeutralEnrichmentCallAccess access,String profile){
                    try(var call=access.reserve(new NeutralEnrichmentDispatch(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,
                            Map.of(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML,Set.of("name","address")),Set.of("name","address"),Set.of(),Set.of()))){
                        call.preparePermit();throw new AssertionError("permit never granted");
                    }
                }
                public void close(){}
            };}
        };
        var service=new ConsumeSharedEnrichmentService(f.store,f.store,config,f.tx,f.inputs,rejected,NeutralEnrichmentUsageCostPort.unknown(),null);
        assertThat(service.consume(new ConsumePlaceEnrichmentJobUseCase.Request(pending.id(),null,pending.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED)).outcome())
            .isEqualTo(loseFence?ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE:ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
        var call=f.store.calls(pending.id()).getFirst();assertThat(call.observation().outcome()).isEqualTo(loseFence?NeutralEnrichmentCall.Outcome.UNKNOWN:NeutralEnrichmentCall.Outcome.CANCELLED);
        assertThat(call.observation().actualCallCount()).isEqualTo(loseFence?null:Integer.valueOf(0));assertThat(call.actual()).isNull();
        var job=f.store.findJob(pending.id(),false).orElseThrow();
        if(loseFence)assertThat(job.terminalAt()).isNull();
        else assertThat(f.store.root(f.epoch,job.input().publicPlaceId(),false).orElseThrow().retryAfter()).isEqualTo(job.terminalAt().plusSeconds(60));
        assertThat(naverGets).hasValue(0);assertThat(imageGets).hasValue(0);
    }
    @ParameterizedTest @ValueSource(strings={"FENCED","FINISH_FAILURE"})
    void requestRejectionCannotCommitTextWithoutOwningAndFinishingTheJob(String mode){
        var request=f.request(f.owner());schedule(request);var pending=f.store.active(request.publicPlaceId()).orElseThrow();
        if(mode.equals("FINISH_FAILURE"))f.db.admin.sql("alter table pinpop.shared_place_enrichment_jobs add constraint reject_terminal_fixture check (terminal_at is null) not valid").update();
        try{
            var rejected=requestRejecting(()->{
                if(mode.equals("FENCED"))f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set fence=fence+1 where id=:id").param("id",pending.id()).update();
            },NeutralEnrichmentExecutionPort.PermitFailure.WAIT_TIMEOUT);
            assertThat(rejected.consume(new ConsumePlaceEnrichmentJobUseCase.Request(pending.id(),null,pending.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED)).outcome())
                .isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);
            var current=f.store.findJob(pending.id(),false).orElseThrow();assertThat(current.terminalAt()).isNull();assertThat(current.textStatus()).isEqualTo("PROCESSING");
            assertThat(f.store.calls(current.id())).isEmpty();assertThat(naverGets).hasValue(0);
        }finally{if(mode.equals("FINISH_FAILURE"))f.db.admin.sql("alter table pinpop.shared_place_enrichment_jobs drop constraint reject_terminal_fixture").update();}
    }
    @ParameterizedTest @ValueSource(strings={"RESERVED","DISPATCHED","FENCED"})
    void onlyCurrentUndispatchedReservationCanSettlePermitTimeoutAsZero(String mode){
        var request=f.request(f.owner());schedule(request);var pending=f.store.active(request.publicPlaceId()).orElseThrow();
        var job=f.tx.write(()->f.store.claim(pending.id())).orElseThrow();
        var call=f.tx.write(()->f.store.reserve(job,NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP)).orElseThrow();
        if(mode.equals("DISPATCHED"))assertThat(f.tx.write(()->f.store.dispatch(job,call.id()))).isTrue();
        if(mode.equals("FENCED"))f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set fence=fence+1 where id=:id").param("id",job.id()).update();
        assertThat(f.tx.write(()->f.store.cancelUndispatchedPermitTimeout(job,call.id(),60000))).isEqualTo(mode.equals("RESERVED"));
        assertThat(f.tx.write(()->f.store.cancelUndispatchedPermitTimeout(job,call.id(),60000))).isFalse();
        if(!mode.equals("RESERVED"))assertThat(f.tx.write(()->f.store.complete(job,call.id(),new NeutralEnrichmentCallAccess.Observation(NeutralEnrichmentCall.Outcome.UNKNOWN,60000,null,null,null,null,null,null,0,0,0),null))).isTrue();
        var stored=f.store.calls(job.id()).getFirst();assertThat(stored.reserved()).isEqualByComparingTo(call.reserved());assertThat(stored.actual()).isNull();assertThat(stored.ordinal()).isEqualTo(1);
        assertThat(stored.observation().outcome()).isEqualTo(mode.equals("RESERVED")?NeutralEnrichmentCall.Outcome.CANCELLED:NeutralEnrichmentCall.Outcome.UNKNOWN);
        assertThat(stored.observation().actualCallCount()).isEqualTo(mode.equals("RESERVED")?Integer.valueOf(0):null);
        assertThat(naverGets).hasValue(0);
    }
    @ParameterizedTest @ValueSource(strings={"READY","COLD","OFF","STORAGE","STALE"})
    void apiOffUsesActualPhotoWorkerHeartbeatAndFullAdmissionIsIndependent(String mode)throws Exception{
        var first=seedText("SKIPPED",false);
        var api=org.mockito.Mockito.mock(SharedEnrichmentConfiguration.class,org.mockito.AdditionalAnswers.delegatesTo(config));org.mockito.Mockito.doReturn(false).when(api).imageCollectionEnabled();org.mockito.Mockito.doReturn(false).when(api).workerEnabled();
        var scheduler=new ScheduleSharedEnrichmentService(f.store,api,f.inputs,f.quota);var maintenance=new SharedEnrichmentMaintenanceStore(f.jdbc);
        f.tx.write(()->{maintenance.supervised(true,mode.equals("READY"));return null;});
        if(mode.equals("STALE"))f.db.admin.sql("update pinpop.shared_place_enrichment_cleanup set supervised_at=clock_timestamp()-interval '31 seconds' where image_id is null").update();
        assertThat(f.tx.write(()->scheduler.schedule(newRequest(first))).decision()).isEqualTo(mode.equals("READY")?"SCHEDULED":"SKIPPED");
        if(!mode.equals("STALE"))assertThat(f.tx.write(()->scheduler.schedule(f.request(f.owner()))).decision()).isEqualTo("SCHEDULED");
    }
    @ParameterizedTest @ValueSource(strings={"REVOKED","RETENTION","EPOCH"})
    void activeRepairIsFencedBeforePinnedContentExpiresAndUnknownNeverDispatchesAgain(String reason){
        var first=seedText("FAILED",false);ageTerminal(901);assertThat(schedule(newRequest(first)).decision()).isEqualTo("SCHEDULED");var pending=f.store.active(first.input().publicPlaceId()).orElseThrow();var repair=f.tx.write(()->f.store.claim(pending.id())).orElseThrow();
        var call=f.tx.write(()->f.store.reserve(repair,NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP)).orElseThrow();assertThat(f.tx.write(()->f.store.dispatch(repair,call.id()))).isTrue();
        var maintenance=new SharedEnrichmentMaintenanceStore(f.jdbc);f.tx.write(()->{maintenance.suppress(f.profiles);maintenance.purgeMetadata();return null;});assertThat(f.count("shared_place_enrichment_snapshots")).isOne();
        if(reason.equals("REVOKED"))f.db.admin.sql("update pinpop.shared_place_enrichment_source_uses set revoked_at=clock_timestamp()").update();
        else if(reason.equals("RETENTION"))f.db.admin.sql("update pinpop.shared_place_enrichment_source_uses set display_until=clock_timestamp()-interval '1 second',retention_until=clock_timestamp()-interval '1 second'").update();
        else f.db.admin.sql("update pinpop.place_runtime_state set epoch=gen_random_uuid() where singleton").update();
        var fenced=new ArrayList<SharedEnrichmentTelemetry.TerminalObservation>();
        f.tx.write(()->{maintenance.suppress(f.profiles,fenced::add);maintenance.suppress(f.profiles,fenced::add);return null;});
        assertThat(fenced).singleElement().satisfies(event->{
            assertThat(event.reason()).isEqualTo("CAPABILITY_EXPIRED");
            assertThat(event.imageStatus()).isEqualTo("SKIPPED");
        });
        var terminal=f.store.findJob(repair.id(),false).orElseThrow();assertThat(terminal.terminalAt()).isNotNull();assertThat(terminal.imageStatus()).isEqualTo("SKIPPED");assertThat(f.tx.read(()->f.store.owns(repair))).isFalse();
        assertThat(f.store.calls(repair.id())).singleElement().satisfies(c->assertThat(c.state()).isEqualTo("UNKNOWN"));consume(repair.id());assertThat(naverGets).hasValue(0);assertThat(f.count("shared_place_enrichment_snapshots")).isZero();
        // Restore only this disposable fixture's epoch for subsequent tests.
        if(reason.equals("EPOCH"))f.db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch where singleton").param("epoch",f.epoch).update();
    }
    final Map<String,String> artifacts=new TreeMap<>();
    @Test void throwingDiagnosticsCannotChangeSuccessfulRepairOrLeakIntoLogsAndReceipts(){
        String sentinel="PRIVATE_URL_HTML_ADDRESS_NAME_CREDENTIAL_SENTINEL";
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        var logs=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();logs.start();logger.addAppender(logs);
        var events=new java.util.concurrent.CopyOnWriteArrayList<String>();
        var broken=org.mockito.Mockito.mock(SharedEnrichmentTelemetry.class,call->{events.add(call.getMethod().getName()+Arrays.toString(call.getArguments()));throw new IllegalStateException(sentinel);});
        try{
            var first=seedText("SKIPPED",false);scheduler.withTelemetry(broken);consumer.withTelemetry(broken);imageStage.withTelemetry(broken);
            var request=newRequest(first);assertThat(schedule(request).decision()).isEqualTo("SCHEDULED");consume(f.store.active(first.input().publicPlaceId()).orElseThrow().id());
            assertThat(read(first.input().publicPlaceId()).images()).hasSize(1);assertThat(read(first.input().publicPlaceId()).imageStatus()).isEqualTo("READY");
            assertThat(events).anyMatch(e->e.contains("REPAIR_ADMITTED")).anyMatch(e->e.contains("REPAIR_READY")).anyMatch(e->e.startsWith("imageBytes"));
            String receipts=f.db.admin.sql("select string_agg(receipt::text,'') from pinpop.private_shared_enrichment_receipts").query(String.class).single();
            String captured=events+receipts+logs.list.stream().map(e->e.getFormattedMessage()+Objects.toString(e.getThrowableProxy(),"")).toList();
            assertThat(captured).doesNotContain(sentinel,"https://images.example.org/first.png","window.__APOLLO_STATE__");
        }finally{logger.detachAppender(logs);logs.stop();}
    }
    @ParameterizedTest @ValueSource(strings={"CLAIM","DISPATCH","UPLOAD","PUBLISHED","ACK"})
    void repairCrashNeverReacquiresLostCandidatesOrResetsDeadlineAndPreservesPublishedImages(String crash){
        var first=seedText("SKIPPED",false);assertThat(schedule(newRequest(first)).decision()).isEqualTo("SCHEDULED");
        var pending=f.store.active(first.input().publicPlaceId()).orElseThrow();var repair=f.tx.write(()->f.store.claim(pending.id())).orElseThrow();
        String snapshot=f.db.admin.sql("select to_jsonb(s)::text from pinpop.shared_place_enrichment_snapshots s").query(String.class).single();
        if(!crash.equals("CLAIM")){
            var call=f.tx.write(()->f.store.reserve(repair,NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP)).orElseThrow();assertThat(f.tx.write(()->f.store.dispatch(repair,call.id()))).isTrue();
        }
        UUID image=UUID.randomUUID();boolean published=Set.of("PUBLISHED","ACK").contains(crash);
        if(Set.of("UPLOAD","PUBLISHED","ACK").contains(crash)){
            var run=f.tx.write(()->f.store.beginImages(repair)).orElseThrow();byte[] bytes="RIFF0000WEBPfixture".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            var asset=new com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentImageStore.Asset(image,run,f.profiles.getFirst(),"https://images.example.org","a".repeat(64),"b".repeat(64),240,240,bytes.length);
            assertThat(f.tx.write(()->f.store.reserveImage(repair,asset))).isTrue();String version=objects.put(image,bytes,Duration.ofSeconds(30));
            if(published){assertThat(f.tx.write(()->f.store.imageUploaded(repair,image,version))).isTrue();assertThat(f.tx.write(()->f.store.publishImages(repair,run,List.of(image),f.profiles))).isTrue();}
            if(crash.equals("ACK"))assertThat(f.tx.write(()->f.store.finishImages(repair,"READY"))).isTrue();
        }
        var request=new ConsumePlaceEnrichmentJobUseCase.Request(repair.id(),null,repair.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED);
        assertThat(consumer.consume(request).outcome()).isEqualTo(crash.equals("ACK")?ConsumePlaceEnrichmentJobUseCase.Outcome.ACK:ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);
        assertThat(f.store.findJob(repair.id(),false).orElseThrow().deadline()).isEqualTo(pending.deadline());assertThat(naverGets).hasValue(0);assertThat(imageGets).hasValue(0);
        if(!crash.equals("ACK")){
            f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '1300 seconds',processing_deadline=processing_deadline-interval '1300 seconds',lease_until=lease_until-interval '1300 seconds' where id=:id").param("id",repair.id()).update();
            int supervised=f.tx.write(()->f.store.supervise());assertThat(supervised).isOne();consume(repair.id());assertThat(f.tx.read(()->f.store.owns(repair))).isFalse();
            assertThat(f.store.calls(repair.id())).allSatisfy(call->{assertThat(call.state()).isEqualTo("UNKNOWN");assertThat(call.accounted()).isEqualByComparingTo(call.reserved());});
        }
        assertThat(naverGets).hasValue(0);assertThat(fullExecutions).hasValue(0);assertThat(read(first.input().publicPlaceId()).images()).hasSize(published?1:0);
        assertThat(f.db.admin.sql("select to_jsonb(s)::text from pinpop.shared_place_enrichment_snapshots s").query(String.class).single()).isEqualTo(snapshot);
        if(crash.equals("UPLOAD")){
            f.db.admin.sql("update pinpop.shared_place_enrichment_cleanup set due_at=clock_timestamp()-interval '1 second' where image_id=:id").param("id",image).update();
            var maintenance=new SharedEnrichmentMaintenanceStore(f.jdbc);var deletion=f.tx.write(maintenance::claim).getFirst();assertThat(deletion.image()).isEqualTo(image);
            assertThat(objects.deleteAllVersions(image,Duration.ofSeconds(5))).isTrue();f.tx.write(()->{maintenance.complete(deletion,true);return null;});assertThat(Files.exists(directory.resolve(image.toString()))).isFalse();
        }
        if(published)assertThat(Files.exists(directory.resolve(image.toString()))).isTrue();
    }
    @Test void committedPublicationAndReconciledDeadlineProduceIndependentObservations() throws Exception {
        var first=seedText("SKIPPED",false);
        assertThat(schedule(newRequest(first)).decision()).isEqualTo("SCHEDULED");
        var pending=f.store.active(first.input().publicPlaceId()).orElseThrow();
        var repair=f.tx.write(()->f.store.claim(pending.id())).orElseThrow();
        var run=f.tx.write(()->f.store.beginImages(repair)).orElseThrow();
        UUID image=UUID.randomUUID();
        var bytes="RIFF0000WEBPfixture".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        var asset=new com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentImageStore.Asset(
            image,run,f.profiles.getFirst(),"https://images.example.org","a".repeat(64),"b".repeat(64),240,240,bytes.length);
        assertThat(f.tx.write(()->f.store.reserveImage(repair,asset))).isTrue();
        String version=objects.put(image,bytes,Duration.ofSeconds(30));
        assertThat(f.tx.write(()->f.store.imageUploaded(repair,image,version))).isTrue();

        var observed=new ArrayList<com.pinpop.opsobservability.application.port.in.EnrichmentDiagnostic>();
        var runtime=org.mockito.Mockito.mock(com.pinpop.opsobservability.application.port.in.RuntimeTelemetry.class);
        org.mockito.Mockito.doAnswer(call->{observed.add(call.getArgument(0));return null;})
            .when(runtime).enrichmentDiagnostic(org.mockito.ArgumentMatchers.any());
        var registry=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        try {
            var constructor=Class.forName("com.pinpop.placeenrichment.bootstrap.neutral.SharedEnrichmentMetrics")
                .getDeclaredConstructor(io.micrometer.core.instrument.MeterRegistry.class,java.util.function.Supplier.class);
            constructor.setAccessible(true);
            var telemetry=(SharedEnrichmentTelemetry)constructor.newInstance(registry,
                (java.util.function.Supplier<com.pinpop.opsobservability.application.port.in.RuntimeTelemetry>)()->runtime);
            consumer.withTelemetry(telemetry);
            var timing="pinpop.shared.enrichment.stage.duration";
            assertThatThrownBy(()->f.tx.write(()->{
                var result=f.store.publishImagesObserved(repair,run,List.of(image),f.profiles);
                assertThat(result.saved()).isTrue();
                telemetry.imagesPublished(repair.requestedAt(),result.publishedAt());
                throw new IllegalStateException("rollback fixture");
            })).isInstanceOf(IllegalStateException.class).hasMessage("rollback fixture");
            assertThat(registry.find(timing).tag("phase","JOB_IMAGE_READY").timer()).isNull();
            f.tx.write(()->{
                var result=f.store.publishImagesObserved(repair,run,List.of(image),f.profiles);
                assertThat(result.saved()).isTrue();
                telemetry.imagesPublished(repair.requestedAt(),result.publishedAt());
                assertThat(registry.find(timing).tag("phase","JOB_IMAGE_READY").timer()).isNull();
                return true;
            });
            assertThat(registry.get(timing).tag("phase","JOB_IMAGE_READY").timer().count()).isEqualTo(1);
            assertThat(f.tx.write(()->f.store.publishImagesObserved(repair,run,List.of(image),f.profiles)).saved()).isFalse();
            assertThat(observed).isEmpty();
            f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '1300 seconds',processing_deadline=processing_deadline-interval '1300 seconds',lease_until=lease_until-interval '1300 seconds' where id=:id")
                .param("id",repair.id()).update();
            var hold=new ConsumePlaceEnrichmentJobUseCase.HoldState(repair.id(),repair.fence(),repair.token(),
                ConsumePlaceEnrichmentJobUseCase.HoldState.Kind.FINAL_WRITE,ConsumePlaceEnrichmentJobUseCase.SHARED);
            assertThat(consumer.reconcile(hold).status()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.HoldResolution.Status.ACK);
            assertThat(f.tx.write(()->f.store.supervise(job->telemetry.jobTerminal(SharedEnrichmentTelemetry.TerminalObservation.from(job))))).isZero();
            consume(repair.id());
            assertThat(observed).singleElement().satisfies(event->{
                assertThat(event.reason().name()).isEqualTo("DEADLINE");
                assertThat(event.imageStatus().name()).isEqualTo("FAILED");
                assertThat(event.textStatus().name()).isIn("READY","PARTIAL");
                assertThat(event.retryAfter()).isNotNull();
                assertThat(event.executionMillis()).isNull();
            });
            assertThat(registry.get("pinpop.shared.enrichment.terminals").tag("stage","IMAGE").tag("status","FAILED").counter().count()).isEqualTo(1);
            assertThat(registry.get(timing).tag("phase","JOB_TERMINAL").timer().count()).isEqualTo(1);
            assertThat(read(first.input().publicPlaceId()).images()).hasSize(1);
        }finally{registry.close();}
    }

    @Test void shutdownInterruptAfterUploadHoldsDeliveryWithoutPublicationOrFalseAck()throws Exception{
        var first=seedText("SKIPPED",false);assertThat(schedule(newRequest(first)).decision()).isEqualTo("SCHEDULED");var repair=f.store.active(first.input().publicPlaceId()).orElseThrow();
        interruptAfterPut.set(true);var request=new ConsumePlaceEnrichmentJobUseCase.Request(repair.id(),null,repair.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            var outcome=executor.submit(()->{try{return consumer.consume(request);}finally{Thread.interrupted();}}).get(20,TimeUnit.SECONDS);
            assertThat(outcome.outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);
        }
        assertThat(f.store.findJob(repair.id(),false).orElseThrow().terminalAt()).isNull();assertThat(read(first.input().publicPlaceId()).images()).isEmpty();
        assertThat(consumer.consume(request).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);assertThat(naverGets).hasValue(2);assertThat(imageGets).hasValue(1);
        org.mockito.Mockito.verifyNoInteractions(recommendation);
    }
    void export(Request original,String state)throws Exception{
        var service=org.mockito.Mockito.mock(com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.class);
        var content=read(original.publicPlaceId());var evaluated=f.store.now();
        org.mockito.Mockito.when(service.query(original.owner(),List.of(original.cardId()))).thenReturn(new com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.Batch(f.epoch,evaluated,List.of(new com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.Row(original.cardId(),content))));
        var beans=new org.springframework.beans.factory.support.DefaultListableBeanFactory();beans.registerSingleton("service",service);
        var controller=new com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController(beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.class),new org.springframework.mock.env.MockEnvironment().withProperty("PINPOP_NATIVE_API_PUBLIC_ORIGIN","https://api.example.test"),beans.getBeanProvider(com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase.class));
        var principal=org.mockito.Mockito.mock(com.pinpop.savedplacecard.application.port.in.query.imagesv1.PlaceImageBatch.Principal.class);org.mockito.Mockito.when(principal.userId()).thenReturn(original.owner());
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(principal,null,List.of());
        Path directory=Path.of("build/server-photo-reliability");Files.createDirectories(directory);
        for(String projection:List.of("SUMMARY","DETAIL")){
            var request=new org.springframework.mock.web.MockHttpServletRequest("POST",com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController.QUERY);request.addHeader("X-PinPop-Place-Contract","neutral-v2");request.addHeader("X-PinPop-Enrichment-Contract","shared-place-v2");request.setContentType("application/json");request.setContent(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(Map.of("cardIds",List.of(original.cardId()),"projection",projection)));
            var response=(org.springframework.http.ResponseEntity<byte[]>)controller.query(request,auth).getCallable().call();assertThat(response.getStatusCode().value()).isEqualTo(200);assertThat(response.getHeaders().getCacheControl()).contains("no-store");byte[] bytes=response.getBody();String name=state+"-"+projection.toLowerCase()+".json";Files.write(directory.resolve(name),bytes);artifacts.put(name,HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
        }
    }
    @Test void inventoryBatchRepairsFailedPhotosWithoutRemovingOldPhotosOrRerunningText() {
        var request=f.request(f.owner());
        UUID place=request.publicPlaceId();
        var tuple=f.identities.get(place);
        f.db.admin.sql("""
                insert into pinpop.naver_public_places(id,key_version,normalized_title,address_kind,normalized_full_address)
                values (:id,'naver-local-place.v1',:name,'ROAD',:address)
                """).param("id",place).param("name",tuple.title()).param("address",tuple.fullAddress()).update();
        assertThat(schedule(request).decision()).isEqualTo("SCHEDULED");
        var first=f.store.active(place).orElseThrow();
        consume(first.id());
        var oldPhoto=read(place).images().getFirst().id();
        var text=read(place).graph();
        // Exercise the state where publication survived but the latest attempt failed.
        f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set image_status='FAILED' where id=:id")
                .param("id",first.id()).update();
        ageTerminal(61);
        UUID actor=operator("support.manage");
        f.store.withReadDataSource(f.pool);
        var manager=new org.springframework.jdbc.support.JdbcTransactionManager(f.pool);
        var boundary=new com.pinpop.placeenrichment.bootstrap.neutral.OperatorEnrichmentTransactions(f.jdbc,manager);
        var ops=new com.pinpop.placeenrichment.application.service.operator.OperatorEnrichmentOperations(
                new JdbcOperatorEnrichmentStore(f.jdbc,f.store,boundary::checkBudget),boundary,f.store,config,f.inputs,f.quota,
                new OperatorAuthorityService(new JdbcOperatorAuthorityStore(f.jdbc)),Set.of(actor),()->true,
                com.pinpop.placeenrichment.api.OperatorEnrichmentController::pageBytes);
        var row=ops.detail(actor,place).current();
        assertThat(row.status().name()).isEqualTo("IMAGE_ONLY_FAILED");
        assertThat(row.expectedMode().name()).isEqualTo("PHOTO_REPAIR");
        assertThat(row.displayableImageCount()).isOne();
        var selection=new com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase.Selection(place,row.selectionVersion());
        var batch=ops.submit(actor,"ops-enrich-v1."+f.store.now().toEpochMilli()+"."+UUID.randomUUID(),List.of(selection));
        assertThat(batch.acceptance()).singleElement().satisfies(item->assertThat(item.status().name()).isEqualTo("ACCEPTED"));
        assertThat(ops.drain()).isOne();
        var repair=f.store.active(place).orElseThrow();
        assertThat(repair.photoRepair()).isTrue();
        assertThat(repair.deferredExecution()).isTrue();
        assertThat(read(place).images().getFirst().id()).isEqualTo(oldPhoto);
        consume(repair.id());
        assertThat(f.store.calls(repair.id())).isNotEmpty().allMatch(call->call.operation()==NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP);
        assertThat(read(place).graph()).isEqualTo(text);
        assertThat(read(place).images().getFirst().id()).isNotEqualTo(oldPhoto);
        assertThat(fullExecutions).hasValue(1);
    }

    @Test void operatorAdmissionUsesRealReceiptAndOutboxAndKeepsDescriptionOnSuccessAndFailure() throws Exception {
        var first = savedDescription();
        var second = savedDescription();
        var empty = savedDescription();
        var unselected = savedDescription();
        seedPublicObservation(first.publicPlaceId(), 0);
        seedPublicObservation(second.publicPlaceId(), 25);
        var labelReader = publicLabelReader();
        var publicLabel = labelReader.cold(f.epoch, first.publicPlaceId()).orElseThrow();
        assertThat(labelReader.current(f.epoch, publicLabel)).isFalse();
        assertThat(labelReader.cold(f.epoch, second.publicPlaceId())).isEmpty();
        var a = operator("support.manage");
        var b = operator("announcement.manage");
        var service = photoOperations(Set.of(a, b), config);
        var page = photoOperations(Set.of(a, b), config, labelReader).list(a, null);
        assertThat(page.items()).hasSize(4);
        for (var candidate : page.items()) {
            if (candidate.publicPlaceId().equals(first.publicPlaceId())) {
                assertThat(candidate.name()).isEqualTo(f.identities.get(first.publicPlaceId()).title());
                assertThat(candidate.address()).isEqualTo(f.identities.get(first.publicPlaceId()).fullAddress());
            } else {
                assertThat(candidate.name()).isNull();
                assertThat(candidate.address()).isNull();
            }
        }
        var firstSelection = select(page, first.publicPlaceId());
        var secondSelection = select(page, second.publicPlaceId());

        var aKey = key(0);
        var bKey = key(0);
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = threads.submit(() -> service.submit(a, aKey, List.of(firstSelection)));
            var two = threads.submit(() -> service.submit(b, bKey, List.of(firstSelection)));
            var statuses = List.of(one.get(10, TimeUnit.SECONDS).getFirst(), two.get(10, TimeUnit.SECONDS).getFirst());
            assertThat(statuses).extracting(OperatorPhotoRepairUseCase.Result::status).containsExactlyInAnyOrder("ACCEPTED", "SKIPPED");
            assertThat(statuses.stream().filter(row -> row.reason() != null).findFirst().orElseThrow().reason())
                    .isEqualTo(OperatorPhotoRepairUseCase.Reason.ALREADY_RUNNING);
            assertThat(service.submit(a, aKey, List.of(firstSelection))).isEqualTo(one.get());
        }
        assertThatThrownBy(() -> service.submit(a, aKey, List.of(secondSelection)))
                .isInstanceOfSatisfying(OperatorPhotoRepairUseCase.Rejected.class, error -> assertThat(error.failure()).isEqualTo(OperatorPhotoRepairUseCase.Failure.KEY_CONFLICT));
        assertThatThrownBy(() -> service.submit(a, key(86_400_001), List.of(firstSelection)))
                .isInstanceOfSatisfying(OperatorPhotoRepairUseCase.Rejected.class, error -> assertThat(error.failure()).isEqualTo(OperatorPhotoRepairUseCase.Failure.KEY_EXPIRED));
        assertThat(service.submit(b, key(0), List.of(secondSelection)).getFirst().status()).isEqualTo("ACCEPTED");
        var emptySelection = select(page, empty.publicPlaceId());
        assertThat(service.submit(b, key(0), List.of(emptySelection)).getFirst().status()).isEqualTo("ACCEPTED");
        assertThat(f.store.active(unselected.publicPlaceId())).isEmpty();

        var firstJob = f.store.active(first.publicPlaceId()).orElseThrow();
        var secondJob = f.store.active(second.publicPlaceId()).orElseThrow();
        var emptyJob = f.store.active(empty.publicPlaceId()).orElseThrow();
        assertThat(firstJob.photoRepair() && secondJob.photoRepair()).isTrue();
        var snapshots = f.db.admin.sql("select to_jsonb(s)::text from pinpop.shared_place_enrichment_snapshots s order by id")
                .query(String.class).list();
        assertThat(f.db.admin.sql("select count(*) from pinpop.shared_place_enrichment_outbox where job_id in (:ids)")
                .param("ids", List.of(firstJob.id(), secondJob.id(), emptyJob.id())).query(Integer.class).single()).isEqualTo(3);
        consume(firstJob.id());
        failImages.set(true);
        consume(secondJob.id());
        emptyImages.set(true);
        failImages.set(false);
        consume(emptyJob.id());
        assertThat(f.store.findJob(emptyJob.id(), false).orElseThrow().imageStatus()).isEqualTo("EMPTY");
        assertThat(read(first.publicPlaceId()).images()).hasSize(1);
        assertThat(read(second.publicPlaceId()).images()).isEmpty();
        assertThat(f.db.admin.sql("select to_jsonb(s)::text from pinpop.shared_place_enrichment_snapshots s order by id")
                .query(String.class).list()).isEqualTo(snapshots);
        assertThat(fullExecutions).hasValue(0);
        org.mockito.Mockito.verifyNoInteractions(recommendation);
        assertThat(f.count("private_shared_enrichment_receipts")).isEqualTo(4);
        assertThat(service.submit(b, key(0), List.of(firstSelection, secondSelection)))
                .extracting(OperatorPhotoRepairUseCase.Result::reason)
                .containsExactly(OperatorPhotoRepairUseCase.Reason.PHOTO_PRESENT, OperatorPhotoRepairUseCase.Reason.COOLDOWN);

        f.db.admin.sql("update pinpop.auth_operator_capabilities set revoked_at=clock_timestamp() where user_id=:actor")
                .param("actor", a).update();
        assertThatThrownBy(() -> service.submit(a, aKey, List.of(firstSelection)))
                .isInstanceOfSatisfying(OperatorPhotoRepairUseCase.Rejected.class, error -> assertThat(error.failure()).isEqualTo(OperatorPhotoRepairUseCase.Failure.FORBIDDEN));
        assertThatThrownBy(() -> service.list(a, null)).isInstanceOf(OperatorPhotoRepairUseCase.Rejected.class);
    }

    @Test void operatorAdmissionRollsBackOnReceiptFailureAndUsesExistingBudgetAndGlobalCeiling() {
        var first = savedDescription();
        var second = savedDescription();
        var actor = operator("support.manage");
        var service = photoOperations(Set.of(actor), config);
        var page = service.list(actor, null);
        var picks = List.of(select(page, first.publicPlaceId()), select(page, second.publicPlaceId()));
        var noBudget = new SharedEnrichmentConfiguration() {
            public boolean queryEnabled() { return true; }
            public boolean admissionEnabled() { return true; }
            public boolean workerEnabled() { return true; }
            public boolean imageCollectionEnabled() { return true; }
            public List<SharedEnrichmentSourceProfile> profiles() { return f.profiles; }
            public Optional<NeutralEnrichmentBudget> budget() { return Optional.empty(); }
        };
        assertThat(photoOperations(Set.of(actor), noBudget).submit(actor, key(0), picks))
                .extracting(OperatorPhotoRepairUseCase.Result::reason)
                .containsOnly(OperatorPhotoRepairUseCase.Reason.BUDGET_UNAVAILABLE);
        int oldJobs = f.count("shared_place_enrichment_jobs");
        int oldOutbox = f.count("shared_place_enrichment_outbox");
        f.db.admin.sql("alter table pinpop.operator_photo_repair_receipts add constraint reject_fixture check (false) not valid").update();
        try {
            assertThatThrownBy(() -> service.submit(actor, key(0), picks))
                    .isInstanceOfSatisfying(OperatorPhotoRepairUseCase.Rejected.class,
                            failure -> assertThat(failure.failure()).isEqualTo(OperatorPhotoRepairUseCase.Failure.UNAVAILABLE));
            assertThat(f.count("shared_place_enrichment_jobs")).isEqualTo(oldJobs);
            assertThat(f.count("shared_place_enrichment_outbox")).isEqualTo(oldOutbox);
        } finally {
            f.db.admin.sql("alter table pinpop.operator_photo_repair_receipts drop constraint reject_fixture").update();
        }
        f.history(f.owner(), 497, f.store.now());
        assertThat(service.submit(actor, key(0), picks))
                .extracting(OperatorPhotoRepairUseCase.Result::reason)
                .containsExactly(null, OperatorPhotoRepairUseCase.Reason.GLOBAL_CAPACITY);
    }

    @Test void operatorBatchKeepsAcceptedItemWhenTheTwentiethReadySlotIsFilled() {
        var first=savedDescription();var second=savedDescription();
        var actor=operator("support.manage");var service=photoOperations(Set.of(actor),config);
        var page=service.list(actor,null);
        var picks=List.of(select(page,first.publicPlaceId()),select(page,second.publicPlaceId()));
        for(int n=0;n<19;n++)assertThat(schedule(f.request(f.owner())).decision()).isEqualTo("SCHEDULED");
        int jobs=f.count("shared_place_enrichment_jobs");int outbox=f.count("shared_place_enrichment_outbox");
        String requestKey=key(0);
        var result=service.submit(actor,requestKey,picks);
        assertThat(result).extracting(OperatorPhotoRepairUseCase.Result::reason)
                .containsExactly(null,OperatorPhotoRepairUseCase.Reason.GLOBAL_CAPACITY);
        assertThat(f.count("shared_place_enrichment_jobs")).isEqualTo(jobs+1);
        assertThat(f.count("shared_place_enrichment_outbox")).isEqualTo(outbox+1);
        assertThat(service.submit(actor,requestKey,picks)).isEqualTo(result);
        assertThat(service.submit(actor,key(0),List.of(picks.get(1)))).extracting(OperatorPhotoRepairUseCase.Result::reason)
                .containsExactly(OperatorPhotoRepairUseCase.Reason.GLOBAL_CAPACITY);
        assertThat(f.count("shared_place_enrichment_jobs")).isEqualTo(jobs+1);
    }

    @Test void operatorCandidatePagingAndCleanupRemainBoundedAndDoNotCreateJobs() throws Exception {
        for (int i = 0; i < 52; i++) savedDescription();
        UUID actor = operator("announcement.manage");
        var service = photoOperations(Set.of(actor), config);
        var first = service.list(actor, null);
        var second = service.list(actor, first.nextCursor());
        assertThat(first.items()).hasSize(50);
        assertThat(second.items()).hasSize(2);
        assertThat(second.nextCursor()).isNull();
        assertThat(java.util.stream.Stream.concat(first.items().stream(), second.items().stream())
                .map(OperatorPhotoRepairUseCase.Candidate::publicPlaceId).toList()).doesNotHaveDuplicates();
        assertThat(f.db.admin.sql("select count(*) from pinpop.shared_place_enrichment_jobs where job_kind='PHOTO_REPAIR'")
                .query(Integer.class).single()).isZero();

        var store = new JdbcOperatorPhotoRepairStore(f.jdbc, f.store);
        var selection = first.items().stream()
                .map(candidate -> new OperatorPhotoRepairUseCase.Selection(candidate.publicPlaceId(), candidate.selectionVersion())).toList();
        var beanFactory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        beanFactory.registerSingleton("operatorPhotoRepair", service);
        var controller = new com.pinpop.placeenrichment.api.OperatorPhotoRepairController(
                beanFactory.getBeanProvider(OperatorPhotoRepairUseCase.class), () -> actor);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var submit = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        com.pinpop.placeenrichment.api.OperatorPhotoRepairController.ROUTE)
                .header("Idempotency-Key", key(0)).contentType("application/json")
                .content(mapper.writeValueAsBytes(Map.of("selections", selection)));
        var response = mvc.perform(submit)
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andReturn().getResponse();
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        var payload = mapper.readTree(response.getContentAsByteArray());
        var result = List.copyOf(Arrays.asList(mapper.treeToValue(payload.get("items"), StoredResult[].class)));
        assertThat(result).hasSize(50);
        assertThat(result.stream().filter(item->item.status().equals("ACCEPTED")).toList()).hasSize(4);
        assertThat(result.stream().filter(item->item.status().equals("SKIPPED")).toList())
                .hasSize(46).extracting(StoredResult::reason).containsOnly("GLOBAL_CAPACITY");
        assertThat(f.db.admin.sql("select count(*) from pinpop.shared_place_enrichment_jobs where job_kind='PHOTO_REPAIR' and admission_origin='OPERATOR'")
                .query(Integer.class).single()).isEqualTo(4);

        f.db.admin.sql("""
                update pinpop.shared_place_enrichment_source_uses u set revoked_at=clock_timestamp()
                from pinpop.shared_place_enrichment_jobs j
                where u.job_id=j.id and j.public_place_id in (:ids)
                """).param("ids", selection.stream().map(OperatorPhotoRepairUseCase.Selection::publicPlaceId).toList()).update();
        var sparse = service.list(actor, null);
        assertThat(sparse.items()).isEmpty();
        assertThat(sparse.nextCursor()).isEqualTo(first.nextCursor());
        assertThat(service.list(actor, sparse.nextCursor())).isEqualTo(second);
        for (int i = 0; i < 101; i++) {
            var now = Instant.now().minusSeconds(172_800);
            store.record(actor, key(172_800_000), "a".repeat(64), now, now.plusSeconds(86_400), result);
        }
        int firstDelete;
        int secondDelete;
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = threads.submit(() -> f.tx.write(store::deleteExpired));
            var two = threads.submit(() -> f.tx.write(store::deleteExpired));
            firstDelete = one.get(10, TimeUnit.SECONDS);
            secondDelete = two.get(10, TimeUnit.SECONDS);
        }
        assertThat(firstDelete + secondDelete + f.tx.write(store::deleteExpired)).isEqualTo(101);
        assertThat(firstDelete).isBetween(0, 100);
        assertThat(secondDelete).isBetween(0, 100);
        assertThat(f.count("operator_photo_repair_receipts")).isOne();
    }

    private OperatorPhotoRepair photoOperations(Set<UUID> allowlist, SharedEnrichmentConfiguration settings) {
        return photoOperations(allowlist, settings, f.inputs);
    }

    private OperatorPhotoRepair photoOperations(Set<UUID> allowlist, SharedEnrichmentConfiguration settings,
                                                ReadSharedPlaceInputUseCase inputs) {
        var store = new JdbcSharedEnrichmentStore(f.jdbc).withReadDataSource(f.pool);
        var manager = new org.springframework.jdbc.support.JdbcTransactionManager(f.pool);
        var read = new org.springframework.transaction.support.TransactionTemplate(manager);
        read.setReadOnly(true);
        read.setTimeout(2);
        read.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var write = new org.springframework.transaction.support.TransactionTemplate(manager);
        write.setTimeout(6);
        var transactions = new com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions() {
            public <T> T read(java.util.function.Supplier<T> action) { return read.execute(status -> action.get()); }
            public <T> T write(java.util.function.Supplier<T> action) { return write.execute(status -> action.get()); }
        };
        return new OperatorPhotoRepair(new JdbcOperatorPhotoRepairStore(f.jdbc, store), store, settings,
                inputs, f.quota, transactions, new OperatorAuthorityService(new JdbcOperatorAuthorityStore(f.jdbc)), allowlist);
    }

    private ReadSharedPlaceInputUseCase publicLabelReader() {
        var manager = new org.springframework.jdbc.support.JdbcTransactionManager(f.pool);
        var policyState = new JdbcSharedUsePolicyState(f.jdbc, manager);
        var policy = new SharedEnrichmentJsonCodec().writePolicy(policyState.current().active());
        var settings = new SharedEnrichmentSettings(new MockEnvironment()
                .withProperty("pinpop.shared-place-enrichment.policy", policy), policyState);
        return new SharedPlaceInputService(new JdbcSharedPlaceInputStore(f.jdbc),
                new SharedQueryInputPolicy(settings, false, policyState), Clock.systemUTC());
    }

    private void seedPublicObservation(UUID publicId, int ageHours) {
        UUID observation = UUID.randomUUID();
        var fields = List.of("name", "roadAddress", "libraryCategory", "categoryPolicyVersion",
                "observationDigest", "identityKey");
        var rights = NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL, fields);
        var observedAt = f.store.now().minusSeconds(ageHours * 3600L).atOffset(ZoneOffset.UTC);
        f.db.adminTx.executeWithoutResult(status -> {
            f.db.admin.sql("""
                insert into pinpop.naver_public_place_observations
                    (id,public_place_id,name,road_address,library_category,category_policy_version,
                    observation_digest,observed_at,rights_profile_id,rights_profile_digest,
                    effective_field_allowlist,valid_until,retention_deadline)
                select :id,p.id,p.normalized_title,p.normalized_full_address,'FOOD','saved-place-library-category.v2',
                    decode(repeat('ac',32),'hex'),:observed,:profile,decode(:digest,'hex'),
                    cast(:fields as text[]),:valid,:retention from pinpop.naver_public_places p where p.id=:place
                """).param("id", observation).param("place", publicId).param("observed", observedAt)
                    .param("profile", rights.rightsProfileId()).param("digest", rights.rightsProfileDigest())
                    .param("fields", "{" + String.join(",", rights.effectiveFieldAllowlist()) + "}")
                    .param("valid", rights.validUntil().atOffset(ZoneOffset.UTC))
                    .param("retention", rights.retentionDeadline().atOffset(ZoneOffset.UTC)).update();
            f.db.admin.sql("""
                update pinpop.naver_public_places set current_observation_id=:id,current_observed_at=:observed
                where id=:place
                """).param("id", observation).param("observed", observedAt).param("place", publicId).update();
        });
    }

    private UUID operator(String capability) {
        UUID actor = f.owner();
        f.db.admin.sql("insert into pinpop.auth_operator_capabilities values(:actor,:capability,clock_timestamp(),null)")
                .param("actor", actor).param("capability", capability).update();
        return actor;
    }

    private Request savedDescription() {
        var saved = f.db.seed(f.epoch);
        var request = f.request(saved.scope().ownerId());
        var tuple = f.identities.get(request.publicPlaceId());
        f.db.admin.sql("""
            insert into pinpop.naver_public_places(id,key_version,normalized_title,address_kind,normalized_full_address)
            values (:id,'naver-local-place.v1',:name,'ROAD',:address)
            """).param("id", request.publicPlaceId()).param("name", tuple.title()).param("address", tuple.fullAddress()).update();
        f.db.admin.sql("update pinpop.place_identities set public_place_id=:public where id=:place")
                .param("public", request.publicPlaceId()).param("place", saved.scope().ownerBindingId()).update();

        assertThat(schedule(request).decision()).isEqualTo("SCHEDULED");
        var pending = f.store.active(request.publicPlaceId()).orElseThrow();
        var claim = f.tx.write(() -> f.store.claim(pending.id())).orElseThrow();
        var g = f.graph();
        var description = new NeutralEnrichmentResult.Description("주차 공간이 있는 식당이에요.", List.of(g.citations().getFirst().id()));
        var text = new NeutralEnrichmentResult(g.status(), g.policyVersion(), g.researchedAt(), g.reason(),
                g.fields(), g.facts(), g.citations(), g.keywords(), g.conflicts(), g.warnings(), description);
        assertThat(f.tx.write(() -> f.store.publishText(claim, text, f.profiles,
                Map.of(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML, Set.of("parking"))))).isTrue();
        assertThat(f.tx.write(() -> f.store.finishImages(claim, "SKIPPED"))).isTrue();
        return request;
    }

    private static OperatorPhotoRepairUseCase.Selection select(OperatorPhotoRepairUseCase.Page page, UUID id) {
        return page.items().stream().filter(candidate -> candidate.publicPlaceId().equals(id)).findFirst()
                .map(candidate -> new OperatorPhotoRepairUseCase.Selection(id, candidate.selectionVersion())).orElseThrow();
    }

    private static String key(long ageMillis) {
        return "support-v1." + (System.currentTimeMillis() - ageMillis) + "." + UUID.randomUUID();
    }

    private byte[] page(String selected,String name){
        var json=tools.jackson.databind.json.JsonMapper.builder().build();
        var items=f.identities.values().stream().filter(t->name==null||t.title().equals(name)).map(t->{
            var row=new HashMap<>(Map.of("id",Long.toString(Integer.toUnsignedLong(t.publicId().value().hashCode())+100),"name",t.title(),"roadAddress",t.fullAddress()));
            if(!emptyImages.get()) row.put("imageUrl","https://images.example.org/first.png");
            return row;
        }).toList();
        Map<String,Object> root;
        if(selected==null)root=Map.of("placeList",Map.of("items",items));
        else {var base=items.stream().filter(i->i.get("id").equals(selected)).findFirst().orElseThrow();root=Map.of("placeDetail({\"input\":{\"id\":\""+selected+"\"}})",Map.of("base",base,"topPhotos",emptyImages.get()?List.of():List.of(Map.of("url","https://images.example.org/first.png"))));}
        return ("<script>window.__APOLLO_STATE__ = "+json.writeValueAsString(Map.of("ROOT_QUERY",root))+";</script>").getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
    private static void respond(com.sun.net.httpserver.HttpExchange exchange,byte[] bytes,String type)throws java.io.IOException{exchange.getResponseHeaders().set("Content-Type",type);exchange.sendResponseHeaders(200,bytes.length);try(var body=exchange.getResponseBody()){body.write(bytes);}exchange.close();}
}
