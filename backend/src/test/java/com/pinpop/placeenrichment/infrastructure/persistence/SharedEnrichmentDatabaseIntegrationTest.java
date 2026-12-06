package com.pinpop.placeenrichment.infrastructure.persistence;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.*;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.application.service.scheduling.ScheduleSharedEnrichmentService;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeenrichment.infrastructure.persistence.SharedEnrichmentPolicyTest.shared;
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SharedEnrichmentDatabaseIntegrationTest {
    // Attach before startup: adding a network to a live container can reassign its published port.
    final org.testcontainers.containers.Network network=org.testcontainers.containers.Network.newNetwork();
    final NeutralEnrichmentDatabaseFixture db=new NeutralEnrichmentDatabaseFixture(com.pinpop.savedplacecard.integration.MapVisitPostgresFixture.vectorImage());
    int publishedDatabasePort;
    JdbcSharedEnrichmentStore store;ScheduleSharedEnrichmentService scheduler;UUID epoch;boolean admissionEnabled=true;
    List<SharedEnrichmentSourceProfile> profiles=List.of(shared(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML));
    @BeforeAll void start()throws Exception{
        db.postgres.withNetwork(network).withNetworkAliases("postgres");
        db.start(34);publishedDatabasePort=db.postgres.getMappedPort(5432);
        db.flyway(48,"migrate");db.provision();store=new JdbcSharedEnrichmentStore(db.runtime);
        var initial=policy(true,true);db.adminTx.execute(st->{var state=new JdbcSharedUsePolicyState(db.admin);state.prepare(0,initial);state.activate(0,initial.digest());return null;});
        epoch=db.admin.sql("select epoch from pinpop.place_runtime_state where singleton").query(UUID.class).single();
        var config=new SharedEnrichmentConfiguration(){
            public boolean queryEnabled(){return true;}public boolean admissionEnabled(){return admissionEnabled;}public boolean workerEnabled(){return true;}public boolean imageCollectionEnabled(){return false;}
            public List<SharedEnrichmentSourceProfile> profiles(){return profiles;}
            public Optional<NeutralEnrichmentBudget> budget(){return Optional.of(NeutralEnrichmentDatabaseFixture.pins().budget());}
        };
        var authority=new ReadSharedPlaceInputUseCase(){
            public Optional<Input> cold(UUID epoch,UUID id){return Optional.of(input(id));}
            public boolean current(UUID epoch,Input value){return value!=null && value.permitted();}
        };
        scheduler=new ScheduleSharedEnrichmentService(store,config,authority,new JdbcNeutralEnrichmentAdmission(db.runtime));
    }
    @AfterEach void isolate(){
        admissionEnabled=true;profiles=List.of(shared(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML));
        db.admin.sql("update pinpop.shared_place_enrichment_policy_state set active_revision=0,active_policy=null,active_digest=null,pending_policy=null,pending_digest=null,input_revoked_before=null").update();
        db.admin.sql("truncate table pinpop.shared_place_enrichment_roots cascade").update();
        db.admin.sql("insert into pinpop.shared_place_enrichment_cleanup(id,image_id,object_key,due_at,supervised_at,cleaned_at) values('00000000-0000-4000-8000-000000000001',null,null,'2000-01-01Z','2000-01-01Z','2000-01-01Z') on conflict do nothing").update();
        var initial=policy(true,true);db.adminTx.execute(st->{var state=new JdbcSharedUsePolicyState(db.admin);state.prepare(0,initial);state.activate(0,initial.digest());return null;});
    }
    @AfterAll void stop(){try{db.close();}finally{network.close();}}
    private ReadSharedPlaceInputUseCase.Input input(UUID id){
        String suffix=names.get(id);var tuple=NaverPublicPlaceIdentity.fromProjection("합성 식당 "+suffix,"서울특별시 강남구 합성로 34",null);
        return new ReadSharedPlaceInputUseCase.Input(id,tuple.digest(),tuple.title(),tuple.fullAddress(),"ROAD",
            NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL,List.of("name","roadAddress")),
            new ReadSharedPlaceInputUseCase.QueryRights("e".repeat(64),store.now(),null,null));
    }
    final Map<UUID,String> names=new ConcurrentHashMap<>();
    private UUID place(){String name=UUID.randomUUID().toString();UUID id=NaverPublicPlaceIdentity.fromProjection("합성 식당 "+name,"서울특별시 강남구 합성로 34",null).publicId().value();names.put(id,name);return id;}
    private Request request(UUID id){UUID owner=UUID.randomUUID();db.admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:owner,'ACTIVE',clock_timestamp(),clock_timestamp())").param("owner",owner).update();return new Request(owner,epoch,UUID.randomUUID(),id,UUID.randomUUID(),"ac".repeat(32));}
    private Receipt schedule(Request r){db.admin.sql("update pinpop.shared_place_enrichment_cleanup set worker_admission_ready=true,supervised_at=clock_timestamp(),cleaned_at=clock_timestamp() where image_id is null").update();return db.tx.execute(s->scheduler.schedule(r));}
    @Test void concurrentOwnersShareExactlyOneDurableGenerationAndPendingImages()throws Exception{
        UUID id=place();var requests=List.of(request(id),request(id));
        try(var pool=Executors.newFixedThreadPool(2)){
            var gate=new CountDownLatch(1);var first=pool.submit(()->{gate.await();return schedule(requests.getFirst());});
            var second=pool.submit(()->{gate.await();return schedule(requests.getLast());});gate.countDown();
            var a=first.get(10,TimeUnit.SECONDS);var b=second.get(10,TimeUnit.SECONDS);
            assertThat(List.of(a.decision(),b.decision())).containsExactlyInAnyOrder("SCHEDULED","JOINED");
            assertThat(a.incarnationId()).isEqualTo(b.incarnationId());
            var job=store.active(id).orElseThrow();assertThat(job.imageStatus()).isEqualTo("PENDING");
            assertThat(db.admin.sql("select count(*) from pinpop.shared_place_enrichment_jobs where public_place_id=:id").param("id",id).query(Integer.class).single()).isEqualTo(1);
            assertThat(db.admin.sql("select count(*) from pinpop.shared_place_enrichment_outbox where job_id=:id").param("id",job.id()).query(Integer.class).single()).isEqualTo(1);
        }
    }
    @Test void newSharedJobsPinV3WhileAnExistingNullPinIsJoinedWithoutUpgrade(){
        var r=request(place());assertThat(schedule(r).decision()).isEqualTo("SCHEDULED");
        var job=store.active(r.publicPlaceId()).orElseThrow();assertThat(job.executionProfile()).isEqualTo(SharedJointExecution.PROFILE);
        // Simulate a persisted predecessor row; the standalone V35 upgrade fixture verifies real migration preservation.
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set execution_profile=null where id=:id").param("id",job.id()).update();
        var second=request(r.publicPlaceId());assertThat(schedule(second).decision()).isEqualTo("JOINED");
        assertThat(store.active(r.publicPlaceId()).orElseThrow().executionProfile()).isNull();
    }
    @Test void receiptReplayCannotRescheduleAndCrossCardReuseConflicts(){
        var r=request(place());var first=schedule(r);assertThat(schedule(r)).isEqualTo(first);
        assertThatThrownBy(()->schedule(new Request(r.owner(),r.epoch(),UUID.randomUUID(),r.publicPlaceId(),r.requestId(),r.bodyDigest()))).isInstanceOf(Conflict.class);
        db.admin.sql("delete from pinpop.private_shared_enrichment_receipts where owner_id=:owner").param("owner",r.owner()).update();
        assertThat(store.active(r.publicPlaceId())).isPresent();
    }
    @Test void admissionOffSkipsNewRefreshBeforeActiveJoinAndPreservesReceiptReplay(){
        assertAdmissionOffRefresh(false);
    }
    @Test void admissionOffSkipsNewRefreshBeforeFreshHitAndKeepsOwnedCacheReadable(){
        assertAdmissionOffRefresh(true);
    }
    private void assertAdmissionOffRefresh(boolean fresh){
        var original=request(place());var scheduled=schedule(original);
        if(fresh){
            var job=db.inTx(()->store.claim(store.active(original.publicPlaceId()).orElseThrow().id())).orElseThrow();
            assertThat(db.inTx(()->store.publishText(job,graph(0),profiles))).isTrue();
            assertThat(db.inTx(()->store.finishImages(job,"EMPTY"))).isTrue();
        }
        var before=store.root(epoch,original.publicPlaceId(),false).orElseThrow();
        admissionEnabled=false;
        assertThat(schedule(original)).isEqualTo(scheduled);
        var next=new Request(original.owner(),epoch,original.cardId(),original.publicPlaceId(),UUID.randomUUID(),original.bodyDigest());
        var skipped=schedule(next);
        assertThat(skipped.decision()).isEqualTo("SKIPPED");assertThat(skipped.reason()).isEqualTo("CAPABILITY_UNAVAILABLE");
        assertThat(db.admin.sql("select count(*) from pinpop.shared_place_enrichment_jobs where public_place_id=:id").param("id",original.publicPlaceId()).query(Integer.class).single()).isEqualTo(1);
        assertThat(store.root(epoch,original.publicPlaceId(),false).orElseThrow()).isEqualTo(before);
        if(fresh)assertThat(store.readBatch(epoch,List.of(original.publicPlaceId()))).containsKey(original.publicPlaceId());
        admissionEnabled=true;profiles=List.of(shared(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML));
        var replay=schedule(next);
        assertThat(JdbcSharedEnrichmentStore.writeReceipt(replay)).isEqualTo(JdbcSharedEnrichmentStore.writeReceipt(skipped));
        assertThat(replay.httpResult()).isEqualTo(HttpResult.GOOD);
    }
    @Test void sharedQuotaObservationSeparatesUserAndReadyCapacityWithoutChangingReceiptsOrAdmission(){
        var original=request(place());assertThat(schedule(original).decision()).isEqualTo("SCHEDULED");
        for(int i=0;i<9;i++)assertThat(schedule(new Request(original.owner(),epoch,UUID.randomUUID(),place(),UUID.randomUUID(),original.bodyDigest())).decision()).isEqualTo("SCHEDULED");
        var next=new Request(original.owner(),epoch,UUID.randomUUID(),place(),UUID.randomUUID(),original.bodyDigest());
        var userLimited=schedule(next);
        assertThat(userLimited.decision()).isEqualTo("SKIPPED");assertThat(userLimited.reason()).isEqualTo("CAPABILITY_UNAVAILABLE");
        assertThat(userLimited.httpResult()).isEqualTo(HttpResult.EXCLUDED);
        var replay=schedule(next);
        assertThat(replay.httpResult()).isEqualTo(HttpResult.GOOD);
        assertThat(JdbcSharedEnrichmentStore.writeReceipt(replay)).isEqualTo(JdbcSharedEnrichmentStore.writeReceipt(userLimited));
        assertThat(JdbcSharedEnrichmentStore.writeReceipt(userLimited)).doesNotContain("httpResult");
        for(int i=10;i<20;i++)assertThat(schedule(request(place())).decision()).isEqualTo("SCHEDULED");
        // Owner active10 and shared ready20 both fail; ready capacity takes precedence.
        var capacityLimited=schedule(new Request(original.owner(),epoch,UUID.randomUUID(),place(),UUID.randomUUID(),original.bodyDigest()));
        assertThat(capacityLimited.decision()).isEqualTo("SKIPPED");assertThat(capacityLimited.reason()).isEqualTo("CAPABILITY_UNAVAILABLE");
        assertThat(capacityLimited.httpResult()).isEqualTo(HttpResult.BAD);
        assertThat(db.admin.sql("select count(*) from pinpop.shared_place_enrichment_jobs").query(Integer.class).single()).isEqualTo(20);
    }
    @Test void durableUnknownConsumesBudgetAndDuplicateClaimCannotDispatchAgain(){
        var r=request(place());schedule(r);var job=store.active(r.publicPlaceId()).orElseThrow();
        var claim=db.tx.execute(s->store.claim(job.id())).orElseThrow();
        var duplicate=db.tx.execute(s->store.claim(job.id()));assertThat(duplicate).isEmpty();
        var reserved=db.tx.execute(s->store.reserve(claim,NeutralEnrichmentCall.Operation.TAVILY_SEARCH)).orElseThrow();
        assertThat(reserved.reserved()).isPositive();
        boolean dispatched=Boolean.TRUE.equals(db.tx.execute(s->store.dispatch(claim,reserved.id())));assertThat(dispatched).isTrue();
        var repeated=db.tx.execute(s->store.reserve(claim,NeutralEnrichmentCall.Operation.TAVILY_SEARCH));assertThat(repeated).isEmpty();
        assertThat(store.calls(job.id())).hasSize(1);
    }
    private com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Job budgetJob(){
        var r=request(place());schedule(r);var pending=store.active(r.publicPlaceId()).orElseThrow();
        var budget=NeutralEnrichmentDatabaseFixture.budget(new java.math.BigDecimal("0.10"),new java.math.BigDecimal("0.06"));
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set budget=cast(:budget as jsonb) where id=:id")
            .param("budget",new NeutralEnrichmentJsonCodec().writeBudget(budget)).param("id",pending.id()).update();
        return db.inTx(()->store.claim(pending.id())).orElseThrow();
    }
    private com.pinpop.placeenrichment.application.service.consumer.SharedEnrichmentCallControl control(com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Job job){
        var cfg=config();org.mockito.Mockito.when(cfg.workerEnabled()).thenReturn(true);org.mockito.Mockito.when(cfg.policyApplied()).thenReturn(true);
        var input=org.mockito.Mockito.mock(ReadSharedPlaceInputUseCase.class);org.mockito.Mockito.when(input.current(epoch,job.input())).thenReturn(true);
        var session=org.mockito.Mockito.mock(com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.Session.class);
        org.mockito.Mockito.when(session.available(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions tx=new com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions(){public <T>T read(java.util.function.Supplier<T> work){return db.inTx(work);}public <T>T write(java.util.function.Supplier<T> work){return db.inTx(work);}};
        return new com.pinpop.placeenrichment.application.service.consumer.SharedEnrichmentCallControl(job,store,store,tx,cfg,input,session,(revision,at,operation,observation)->Optional.empty(),java.time.Duration.ofSeconds(60));
    }
    private com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentCallAccess.Observation observation(NeutralEnrichmentCall.Outcome outcome){
        return new com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentCallAccess.Observation(outcome,1,outcome==NeutralEnrichmentCall.Outcome.UNKNOWN?null:1,null,null,null,null,null,0,0,0);
    }
    @Test void settledActualCostReleasesHeadroomForExtractionModelsAndRetriesWithoutChangingReservations(){
        var job=budgetJob();var control=control(job);
        for(var operation:List.of(NeutralEnrichmentCall.Operation.TAVILY_SEARCH,NeutralEnrichmentCall.Operation.TAVILY_EXTRACT_BASIC,NeutralEnrichmentCall.Operation.MODEL_WEB,NeutralEnrichmentCall.Operation.MODEL_WEB)){
            assertThat(control.available(operation)).as("available after settled actual for %s",operation).isTrue();
            var reserved=db.inTx(()->store.reserve(job,operation)).orElseThrow();
            assertThat(db.inTx(()->store.dispatch(job,reserved.id()))).isTrue();
            assertThat(db.inTx(()->store.complete(job,reserved.id(),observation(NeutralEnrichmentCall.Outcome.SUCCEEDED),new java.math.BigDecimal("0.01")))).isTrue();
        }
        assertThat(control.available(NeutralEnrichmentCall.Operation.MODEL_WEB)).isTrue();
        var exact=db.inTx(()->store.reserve(job,NeutralEnrichmentCall.Operation.MODEL_WEB)).orElseThrow();
        assertThat(store.calls(job.id()).stream().map(com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentWorkerStore.Call::accounted).reduce(java.math.BigDecimal.ZERO,java.math.BigDecimal::add)).isEqualByComparingTo("0.10");
        assertThat(control.available(NeutralEnrichmentCall.Operation.MODEL_WEB)).isFalse();
        assertThat(db.inTx(()->store.reserve(job,NeutralEnrichmentCall.Operation.MODEL_WEB))).isEmpty();
        assertThat(control.available(NeutralEnrichmentCall.Operation.TAVILY_SEARCH)).isFalse();
        assertThat(db.inTx(()->store.reserve(job,NeutralEnrichmentCall.Operation.TAVILY_SEARCH))).isEmpty();
        assertThat(store.calls(job.id())).allSatisfy(call->assertThat(call.reserved()).isEqualByComparingTo("0.06"));
    }
    @Test void unsettledAndUnpricedUnknownCallsKeepTheirFullReservationAcrossReload(){
        for(String state:List.of("RESERVED","DISPATCHED","UNKNOWN","UNPRICED")){
            var job=budgetJob();var reserved=db.inTx(()->store.reserve(job,NeutralEnrichmentCall.Operation.TAVILY_SEARCH)).orElseThrow();
            if(!state.equals("RESERVED"))assertThat(db.inTx(()->store.dispatch(job,reserved.id()))).isTrue();
            if(state.equals("UNKNOWN")||state.equals("UNPRICED"))assertThat(db.inTx(()->store.complete(job,reserved.id(),observation(state.equals("UNKNOWN")?NeutralEnrichmentCall.Outcome.UNKNOWN:NeutralEnrichmentCall.Outcome.SUCCEEDED),null))).isTrue();
            var restored=store.findJob(job.id(),false).orElseThrow();
            assertThat(store.calls(job.id()).getFirst().accounted()).as(state).isEqualByComparingTo("0.06");
            assertThat(control(restored).available(NeutralEnrichmentCall.Operation.MODEL_WEB)).as(state).isFalse();
            assertThat(db.inTx(()->store.reserve(restored,NeutralEnrichmentCall.Operation.MODEL_WEB))).isEmpty();
        }
    }
    @Test void settledZeroFailureAndExactBudgetBoundaryAgreeBetweenAvailabilityAndLockedReservation(){
        for(var outcome:List.of(NeutralEnrichmentCall.Outcome.SUCCEEDED,NeutralEnrichmentCall.Outcome.TRANSPORT_FAILED))for(String actual:List.of("0","0.01","0.04","0.040000000001")){
            var job=budgetJob();var reserved=db.inTx(()->store.reserve(job,NeutralEnrichmentCall.Operation.TAVILY_SEARCH)).orElseThrow();
            assertThat(db.inTx(()->store.dispatch(job,reserved.id()))).isTrue();
            assertThat(db.inTx(()->store.complete(job,reserved.id(),observation(outcome),new java.math.BigDecimal(actual)))).isTrue();
            boolean fits=new java.math.BigDecimal(actual).compareTo(new java.math.BigDecimal("0.04"))<=0;
            assertThat(control(job).available(NeutralEnrichmentCall.Operation.MODEL_MAP)).as("%s / %s",outcome,actual).isEqualTo(fits);
            assertThat(db.inTx(()->store.reserve(job,NeutralEnrichmentCall.Operation.MODEL_MAP)).isPresent()).isEqualTo(fits);
        }
    }
    @Test void migrationValidateAndRepeatAreStable(){db.flyway(35,"validate");db.flyway(35,"migrate");assertThat(store.ready()).isTrue();}

    private NeutralEnrichmentResult graph(int alternativeBytes){
        var now=store.now();UUID citation=UUID.randomUUID(),fact=UUID.randomUUID();
        var fields=new EnumMap<com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field,NeutralEnrichmentResult.FieldState>(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.class);
        NeutralEnrichmentResult.PRACTICAL.forEach(f->fields.put(f,NeutralEnrichmentResult.FieldState.unknown()));
        var parking=com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.PARKING;
        fields.put(parking,new NeutralEnrichmentResult.FieldState(NeutralEnrichmentResult.Applicability.APPLICABLE,NeutralEnrichmentResult.FieldStatus.PRESENT,List.of(fact)));
        var conflicts=alternativeBytes==0?List.<MapFirstSnapshot.Conflict>of():java.util.stream.IntStream.range(0,32).mapToObj(i->new MapFirstSnapshot.Conflict(parking,
            java.util.stream.IntStream.range(0,4).mapToObj(n->new MapFirstSnapshot.Alternative("x".repeat(alternativeBytes),List.of(citation))).toList(),null,"UNRESOLVED")).toList();
        return new NeutralEnrichmentResult(NeutralEnrichmentResult.Status.PARTIAL,NeutralEnrichmentResult.POLICY,now,NeutralEnrichmentResult.Reason.SOURCE_INCOMPLETE,fields,
            List.of(new MapFirstSnapshot.Fact(fact,parking,"주차 가능",List.of(citation))),
            List.of(new NeutralEnrichmentResult.Citation(citation,NeutralEnrichmentResult.SourceKind.NAVER_PLACE_OBSERVATION,NeutralEnrichmentResult.RetrievalMethod.NAVER_DIRECT_HTTP,"https://example.com","a".repeat(64),now,null)),
            List.of(new MapFirstSnapshot.Keyword(UUID.randomUUID(),"주차",List.of(citation))),conflicts,List.of(),null);
    }
    // Preserve this historical publication/retention matrix; V46 modes are exercised separately.
    private com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Job claimed(Request request){schedule(request);var id=store.active(request.publicPlaceId()).orElseThrow().id();db.admin.sql("update pinpop.shared_place_enrichment_jobs set photo_execution_policy=null,job_kind=null,reused_snapshot_id=null,processing_deadline=requested_at+interval '300 seconds' where id=:id").param("id",id).update();return db.inTx(()->store.claim(id)).orElseThrow();}
    private NeutralEnrichmentResult introductionGraph(){
        var value=graph(0);
        return new NeutralEnrichmentResult(value.status(),value.policyVersion(),value.researchedAt(),value.reason(),value.fields(),value.facts(),value.citations(),value.keywords(),value.conflicts(),value.warnings(),
            new NeutralEnrichmentResult.Description("야외 좌석이 있어요.",List.of(value.citations().getFirst().id())));
    }
    @Test void jointDescriptionPersistsActualFieldsAndReadsTheContributingJobPinAfterRefresh(){
        var r=request(place());var first=claimed(r);var value=introductionGraph();
        assertThat(first.executionProfile()).isEqualTo(SharedJointExecution.PROFILE);
        assertThat(db.inTx(()->store.publishText(first,value,profiles,Map.of(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML,Set.of("introduction"))))).isTrue();
        var material=store.readBatch(epoch,List.of(r.publicPlaceId())).get(r.publicPlaceId());
        assertThat(material.graph().result().description()).isEqualTo(value.description());
        assertThat(material.uses().values()).allSatisfy(use->{assertThat(use.joint()).isTrue();assertThat(use.fields()).containsExactlyInAnyOrder("parking","keywords","introduction");assertThat(use.profile().fieldAllowlist()).doesNotContain("introduction");});
        db.inTx(()->store.finishImages(first,"EMPTY"));stale(first.id());
        var next=claimed(new Request(r.owner(),epoch,r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest()));
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set execution_profile=null where id=:id").param("id",next.id()).update();
        var refreshing=store.readBatch(epoch,List.of(r.publicPlaceId())).get(r.publicPlaceId());
        assertThat(refreshing.latest().executionProfile()).isNull();
        assertThat(refreshing.uses().values()).allSatisfy(use->{assertThat(use.joint()).isTrue();assertThat(use.displayable(profiles,store.now())).isTrue();});
        db.admin.sql("update pinpop.shared_place_enrichment_source_uses set fields=ARRAY['invented'] where job_id=:id and purpose='GRAPH'").param("id",first.id()).update();
        assertThat(read(r.publicPlaceId(),config()).graph()).isNull();
    }
    @Test void jointDescriptionWithoutActualFieldMetadataCannotBecomeANameOnlySourceUse(){
        var r=request(place());var job=claimed(r);
        assertThat(db.inTx(()->store.publishText(job,introductionGraph(),profiles))).isTrue();
        var completed=store.findJob(job.id(),false).orElseThrow();assertThat(completed.textStatus()).isEqualTo("SKIPPED");
        assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().snapshot()).isNull();
        assertThat(db.admin.sql("select count(*) from pinpop.shared_place_enrichment_source_uses where job_id=:id").param("id",job.id()).query(Integer.class).single()).isZero();
    }
    @Test void jointDescriptionRechecksCurrentModelInputPermissionAtCommit(){
        var r=request(place());var job=claimed(r);var source=profiles.getFirst();
        var paused=new SharedEnrichmentSourceProfile(source.source(),new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,false,null,new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE,null,null)),source.images());
        assertThat(db.inTx(()->store.publishText(job,introductionGraph(),List.of(paused),Map.of(source.source(),Set.of("introduction"))))).isTrue();
        assertThat(store.findJob(job.id(),false).orElseThrow().textStatus()).isEqualTo("SKIPPED");
        assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().snapshot()).isNull();
    }
    @Test void compactGraphBoundarySurvivesPostgresCanonicalWhitespaceAndOversizePreservesPointer(){
        var r=request(place());var job=claimed(r);var legal=graph(3992);var codec=new SharedEnrichmentJsonCodec();
        String raw=codec.writeGraph(legal);assertThat(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThan(524288);
        assertThat(db.inTx(()->store.publishText(job,legal,profiles))).isTrue();
        String stored=db.admin.sql("select graph::text from pinpop.shared_place_enrichment_snapshots where job_id=:job").param("job",job.id()).query(String.class).single();
        assertThat(stored.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isGreaterThan(524288);
        assertThat(codec.readGraph(stored)).isEqualTo(legal);
        assertThat(db.inTx(()->store.finishImages(job,"EMPTY"))).isTrue();
        UUID pointer=store.root(epoch,r.publicPlaceId(),false).orElseThrow().snapshot();
        // Controlled clock boundary: keep the legal previous graph, make its freshness deadline past.
        db.admin.sql("update pinpop.shared_place_enrichment_snapshots set researched_at=researched_at-interval '91 days',fresh_until=researched_at-interval '1 day' where id=:id").param("id",pointer).update();
        db.admin.sql("update pinpop.shared_place_enrichment_roots set retry_after=retry_after-interval '91 days' where id=:root").param("root",job.rootId()).update();
        var next=new Request(r.owner(),r.epoch(),r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest());
        var second=claimed(next);
        assertThat(db.inTx(()->store.publishText(second,graph(4096),profiles))).isTrue();
        assertThat(db.inTx(()->store.finishImages(second,"EMPTY"))).isTrue();
        assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().snapshot()).isEqualTo(pointer);
        assertThat(db.admin.sql("select terminal_reason from pinpop.shared_place_enrichment_jobs where id=:id").param("id",second.id()).query(String.class).single()).isEqualTo("RESULT_TOO_LARGE");
    }
    @Test void engineAttemptExhaustionIsDurablyTerminalWithCooldown(){
        var r=request(place());var job=claimed(r);
        assertThat(db.inTx(()->store.publishText(job,NeutralEnrichmentResult.empty(NeutralEnrichmentResult.Status.FAILED,NeutralEnrichmentResult.Reason.ATTEMPT_EXHAUSTED,store.now()),profiles))).isTrue();
        assertThat(db.inTx(()->store.finishImages(job,"SKIPPED"))).isTrue();
        assertThat(store.active(r.publicPlaceId())).isEmpty();
        assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().retryAfter()).isEqualTo(store.findJob(job.id(),false).orElseThrow().terminalAt().plusSeconds(60));
    }
    @Test void localInputRetentionErasesTupleWithoutErasingIndependentSharedGraph(){
        // Keep the complete cache-hit fixture independent of photo repair readiness/cooldown.
        var r=request(place());var job=claimed(r);db.inTx(()->store.publishText(job,graph(0),profiles));photo(job);db.inTx(()->store.finishImages(job,"READY"));
        var before=store.root(epoch,r.publicPlaceId(),false).orElseThrow();
        db.admin.sql("update pinpop.shared_place_enrichment_roots set input_rights=jsonb_set(input_rights,'{query,retentionUntil}',to_jsonb('2020-01-01T00:00:00Z'::text)) where id=:id").param("id",before.id()).update();
        var cleanup=new SharedEnrichmentMaintenanceStore(db.runtime);db.inTx(()->{cleanup.suppress(profiles);return null;});
        var after=store.root(epoch,r.publicPlaceId(),false).orElseThrow();assertThat(after.input()).isNull();assertThat(after.snapshot()).isEqualTo(before.snapshot());
        assertThat(store.readBatch(epoch,List.of(r.publicPlaceId()))).containsKey(r.publicPlaceId());
        var receipt=schedule(new Request(r.owner(),epoch,r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest()));
        assertThat(receipt.reason()).isEqualTo("NEEDS_PLACE_RECONFIRMATION");
        var saved=schedule(new Request(r.owner(),epoch,r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest(),"SAVE"));
        assertThat(saved.decision()).isEqualTo("CACHE_HIT");assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().input()).isNotNull();
    }
    @Test void removalErasesPrivateRequestAndCardLinksButKeepsLeaderAndRefreshLimits(){
        var r=request(place());schedule(r);
        for(int n=0;n<5;n++)schedule(new Request(r.owner(),epoch,r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest()));
        var refresh=new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralImageOwnerStore(db.runtime);
        assertThat(db.inTx(()->refresh.admitSharedRefresh(r.owner(),epoch,UUID.randomUUID()))).isFalse();
        db.inTx(()->{store.removePrivateCardReceipts(r.owner(),r.cardId());return null;});
        assertThat(store.receipt(r)).isEmpty();
        assertThat(db.admin.sql("select count(*) from pinpop.private_shared_enrichment_receipts where owner_id=:owner and card_id is not null").param("owner",r.owner()).query(Integer.class).single()).isZero();
        assertThat(db.admin.sql("select count(*) from pinpop.private_shared_enrichment_receipts where owner_id=:owner and charged_leader").param("owner",r.owner()).query(Integer.class).single()).isEqualTo(1);
        assertThat(db.inTx(()->refresh.admitSharedRefresh(r.owner(),epoch,UUID.randomUUID()))).isFalse();
        assertThat(store.active(r.publicPlaceId())).isPresent();
    }
    @Test void sourceFreeFailedJobsArePurgedAfterSevenDaysWhileRootRemains(){
        var r=request(place());var job=claimed(r);db.inTx(()->store.publishText(job,NeutralEnrichmentResult.empty(NeutralEnrichmentResult.Status.FAILED,NeutralEnrichmentResult.Reason.DEADLINE,store.now()),profiles));db.inTx(()->store.finishImages(job,"FAILED"));
        db.admin.sql("delete from pinpop.private_shared_enrichment_receipts where job_id=:id").param("id",job.id()).update();
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '8 days',processing_deadline=processing_deadline-interval '8 days',terminal_at=terminal_at-interval '8 days' where id=:id").param("id",job.id()).update();
        var cleanup=new SharedEnrichmentMaintenanceStore(db.runtime);db.inTx(()->{cleanup.purgeMetadata();return null;});
        assertThat(store.findJob(job.id(),false)).isEmpty();assertThat(store.root(epoch,r.publicPlaceId(),false)).isPresent();
    }
    @Test void finiteImageReservationPublishesUntilPinnedMaxAgeAndThenSuppressesAndQueuesDeletion(){
        var base=policy(true,true);var naver=base.sources().getFirst();
        var finite=new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,true,null,new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.MAX_AGE,null,86400L));
        var source=new SharedEnrichmentSourceProfile(naver.source(),naver.information(),finite);
        var target=new SharedUsePolicy(base.localQueryInput(),List.of(source,base.sources().getLast()));
        db.adminTx.execute(st->{var registry=new JdbcSharedUsePolicyState(db.admin);registry.prepare(1,target);registry.activate(1,target.digest());return true;});
        profiles=List.of(source);
        var request=request(place());var job=claimed(request);
        assertThat(db.inTx(()->store.publishText(job,graph(0),profiles))).isTrue();
        UUID run=db.inTx(()->store.beginImages(job)).orElseThrow(),image=UUID.randomUUID();
        var asset=new com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentImageStore.Asset(image,run,source,"https://example.com","a".repeat(64),"b".repeat(64),640,480,20);
        assertThat(db.inTx(()->store.reserveImage(job,asset))).isTrue();
        assertThat(db.admin.sql("select a.display_until=s.used_at+interval '1 day' and a.retention_until=a.display_until and s.used_at>'2026-01-01Z' from pinpop.shared_place_image_assets a join pinpop.shared_place_enrichment_source_uses s on s.id=a.source_use_id where a.id=:id").param("id",image).query(Boolean.class).single()).isTrue();
        assertThat(db.inTx(()->store.imageUploaded(job,image,"synthetic-finite-version"))).isTrue();
        assertThat(db.inTx(()->store.publishImages(job,run,List.of(image),target.sources()))).isTrue();
        assertThat(db.inTx(()->store.finishImages(job,"READY"))).isTrue();
        assertThat(read(request.publicPlaceId(),config()).images()).hasSize(1);
        db.admin.sql("update pinpop.shared_place_enrichment_source_uses set used_at=date_trunc('second',clock_timestamp())-interval '1 day',display_until=date_trunc('second',clock_timestamp()),retention_until=date_trunc('second',clock_timestamp()) where id=(select source_use_id from pinpop.shared_place_image_assets where id=:id)").param("id",image).update();
        db.admin.sql("update pinpop.shared_place_image_assets set display_until=date_trunc('second',clock_timestamp()),retention_until=date_trunc('second',clock_timestamp()) where id=:id").param("id",image).update();
        db.admin.sql("update pinpop.shared_place_enrichment_cleanup set due_at=date_trunc('second',clock_timestamp()) where image_id=:id").param("id",image).update();
        assertThat(read(request.publicPlaceId(),config()).images()).isEmpty();
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '1 day',processing_deadline=processing_deadline-interval '1 day',terminal_at=terminal_at-interval '1 day' where id=:id").param("id",job.id()).update();
        var cleanup=new SharedEnrichmentMaintenanceStore(db.runtime);
        assertThat(db.inTx(cleanup::claim)).anyMatch(deletion->image.equals(deletion.image()));
    }
    @Test void dueCurrentImageRemainsUnhealthyAcrossLeasesAndClearsPointerOnlyAfterConfirmedDeletion(){
        var r=request(place());var job=claimed(r);db.inTx(()->store.publishText(job,graph(0),profiles));
        UUID run=db.inTx(()->store.beginImages(job)).orElseThrow(),image=UUID.randomUUID();
        var asset=new com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentImageStore.Asset(image,run,profiles.getFirst(),"https://example.com","a".repeat(64),"b".repeat(64),640,480,20);
        assertThat(db.inTx(()->store.reserveImage(job,asset))).isTrue();assertThat(db.inTx(()->store.imageUploaded(job,image,"synthetic-version-1"))).isTrue();
        assertThat(db.inTx(()->store.publishImages(job,run,List.of(image),profiles))).isTrue();db.inTx(()->store.finishImages(job,"READY"));
        var otherWorker=new SharedEnrichmentMaintenanceStore(db.runtime);
        var before=store.root(epoch,r.publicPlaceId(),false).orElseThrow();
        db.inTx(()->{otherWorker.suppress(List.of());return null;});
        assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().snapshot()).isEqualTo(before.snapshot());
        assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().imageRun()).isEqualTo(before.imageRun());
        assertThat(db.admin.sql("select due_at is null from pinpop.shared_place_enrichment_cleanup where image_id=:id").param("id",image).query(Boolean.class).single()).isTrue();
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '1300 seconds',processing_deadline=processing_deadline-interval '1300 seconds',lease_until=lease_until-interval '1300 seconds' where id=:id").param("id",job.id()).update();
        db.admin.sql("update pinpop.shared_place_enrichment_cleanup set due_at=clock_timestamp() where image_id=:id").param("id",image).update();
        var cleanup=new SharedEnrichmentMaintenanceStore(db.runtime);var deletion=db.inTx(cleanup::claim).getFirst();
        db.inTx(()->{cleanup.cleaned();return null;});assertThat(store.maintenanceHealthy()).isFalse();
        assertThat(db.inTx(cleanup::claim)).isEmpty();db.inTx(()->{cleanup.cleaned();return null;});assertThat(store.maintenanceHealthy()).isFalse();
        db.inTx(()->{cleanup.complete(deletion,true);cleanup.suppress(profiles);cleanup.cleaned();return null;});
        assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().imageRun()).isNull();
        assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().snapshot()).isNotNull();
    }
    @Test void emptyTextWithCollectionDisabledHasOneDayNegativeCache(){
        var r=request(place());var job=claimed(r);
        // A completed, successful provider observation with no usable facts has effective text EMPTY.
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set text_status='EMPTY' where id=:id").param("id",job.id()).update();
        assertThat(db.inTx(()->store.finishImages(job,"SKIPPED"))).isTrue();
        var terminal=store.findJob(job.id(),false).orElseThrow();
        assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().retryAfter()).isEqualTo(terminal.terminalAt().plusSeconds(86400));
        var next=schedule(new Request(r.owner(),epoch,r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest()));
        assertThat(next.decision()).isEqualTo("COOLDOWN");assertThat(store.active(r.publicPlaceId())).isEmpty();
    }
    @Test void suppressedPreviousGraphDoesNotSuppressAnAuthorizedCurrentGeneration(){
        var r=request(place());var first=claimed(r);db.inTx(()->store.publishText(first,graph(0),profiles));db.inTx(()->store.finishImages(first,"EMPTY"));
        db.admin.sql("update pinpop.shared_place_enrichment_source_uses set revoked_at=clock_timestamp() where job_id=:job").param("job",first.id()).update();
        // This matrix isolates current authority after the previous EMPTY cooldown has elapsed.
        db.admin.sql("update pinpop.shared_place_enrichment_roots set retry_after=clock_timestamp()-interval '1 second' where id=:root").param("root",first.rootId()).update();
        var receipt=schedule(new Request(r.owner(),epoch,r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest()));
        assertThat(receipt.decision()).isEqualTo("SCHEDULED");
        var config=org.mockito.Mockito.mock(SharedEnrichmentConfiguration.class);
        org.mockito.Mockito.when(config.queryEnabled()).thenReturn(true);org.mockito.Mockito.when(config.profiles()).thenReturn(profiles);
        var reader=new com.pinpop.placeenrichment.application.service.query.ReadSharedEnrichmentService(store,store,config,()->true);
        var value=db.inTx(()->reader.read(epoch,List.of(r.publicPlaceId()))).contents().get(r.publicPlaceId());
        assertThat(value.graph()).isNull();assertThat(value.cacheState()).isEqualTo("REFRESHING");
        assertThat(value.textStatus()).isEqualTo("PENDING");assertThat(value.imageStatus()).isEqualTo("PENDING");assertThat(value.processingDeadline()).isNotNull();
    }

    private UUID photo(com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Job job){
        UUID run=db.inTx(()->store.beginImages(job)).orElseThrow(),id=UUID.randomUUID();
        var asset=new com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentImageStore.Asset(id,run,profiles.getFirst(),"https://example.com","a".repeat(64),"b".repeat(64),640,480,20);
        assertThat(db.inTx(()->store.reserveImage(job,asset))).isTrue();assertThat(db.inTx(()->store.imageUploaded(job,id,"synthetic-version-"+id))).isTrue();assertThat(db.inTx(()->store.publishImages(job,run,List.of(id),profiles))).isTrue();return id;
    }
    private com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase.Content read(UUID id,SharedEnrichmentConfiguration config){return db.inTx(()->new com.pinpop.placeenrichment.application.service.query.ReadSharedEnrichmentService(store,store,config,()->true).read(epoch,List.of(id))).contents().get(id);}
    private SharedEnrichmentConfiguration config(){var config=org.mockito.Mockito.mock(SharedEnrichmentConfiguration.class);org.mockito.Mockito.when(config.queryEnabled()).thenReturn(true);org.mockito.Mockito.when(config.profiles()).thenReturn(profiles);return config;}
    private void stale(UUID job){
        db.admin.sql("update pinpop.shared_place_enrichment_snapshots set researched_at=researched_at-interval '91 days',fresh_until=fresh_until-interval '91 days' where job_id=:id").param("id",job).update();
        db.admin.sql("update pinpop.shared_place_image_assets set cache_collected_at=cache_collected_at-interval '91 days',cache_fresh_until=cache_fresh_until-interval '91 days' where job_id=:id").param("id",job).update();
        db.admin.sql("update pinpop.shared_place_enrichment_roots set retry_after=retry_after-interval '91 days' where id=(select root_id from pinpop.shared_place_enrichment_jobs where id=:id)").param("id",job).update();
    }
    @Test void photoFailureKeepsOldSetAndFreshNewTextPreventsFurtherPaidAdmission(){
        var r=request(place());var first=claimed(r);db.inTx(()->store.publishText(first,graph(0),profiles));UUID image=photo(first);db.inTx(()->store.finishImages(first,"READY"));stale(first.id());
        var old=store.readBatch(epoch,List.of(r.publicPlaceId())).get(r.publicPlaceId()).images().getFirst();
        var next=new Request(r.owner(),epoch,r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest());var second=claimed(next);db.inTx(()->store.publishText(second,graph(0),profiles));db.inTx(()->store.finishImages(second,"FAILED"));
        var current=read(r.publicPlaceId(),config());assertThat(current.cacheState()).isEqualTo("FRESH");assertThat(current.images()).extracting(com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase.Image::id).containsExactly(image);
        assertThat(current.displayUntil()).isNull();assertThat(current.textDisplayUntil()).isNull();assertThat(current.retryAfter()).isNotNull();
        assertThat(store.readBatch(epoch,List.of(r.publicPlaceId())).get(r.publicPlaceId()).images().getFirst().collectedAt()).isEqualTo(old.collectedAt());
        assertThat(schedule(new Request(r.owner(),epoch,r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest())).decision()).isEqualTo("CACHE_HIT");
        assertThat(db.admin.sql("select count(*) from pinpop.shared_place_enrichment_jobs where root_id=:id").param("id",first.rootId()).query(Integer.class).single()).isEqualTo(2);
    }
    @Test void emptyTextWithNewPhotosPreservesOldGraphAndEnforcesTheOneDayCooldown(){
        var r=request(place());var first=claimed(r);db.inTx(()->store.publishText(first,graph(0),profiles));photo(first);db.inTx(()->store.finishImages(first,"READY"));stale(first.id());var pointer=store.root(epoch,r.publicPlaceId(),false).orElseThrow().snapshot();
        var second=claimed(new Request(r.owner(),epoch,r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest()));db.inTx(()->store.publishText(second,NeutralEnrichmentResult.empty(NeutralEnrichmentResult.Status.FAILED,NeutralEnrichmentResult.Reason.SOURCE_INCOMPLETE,store.now()),profiles));db.admin.sql("update pinpop.shared_place_enrichment_jobs set text_status='EMPTY' where id=:id").param("id",second.id()).update();UUID newPhoto=photo(second);db.inTx(()->store.finishImages(second,"READY"));
        var current=read(r.publicPlaceId(),config());assertThat(current.cacheState()).isEqualTo("STALE");assertThat(current.graph()).isNotNull();assertThat(current.images().getFirst().id()).isEqualTo(newPhoto);assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().snapshot()).isEqualTo(pointer);
        assertThat(current.retryAfter()).isEqualTo(store.findJob(second.id(),false).orElseThrow().terminalAt().plusSeconds(86400));assertThat(schedule(new Request(r.owner(),epoch,r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest())).decision()).isEqualTo("COOLDOWN");
    }
    @Test void allSuccessesInOneGenerationUseExactlyTheFirstPublicationAnchor(){
        var r=request(place());var job=claimed(r);db.inTx(()->store.publishText(job,graph(0),profiles));UUID id=photo(job);db.inTx(()->store.finishImages(job,"READY"));
        var anchor=db.admin.sql("select cache_collected_at from pinpop.shared_place_enrichment_jobs where id=:id").param("id",job.id()).query(java.time.OffsetDateTime.class).single().toInstant();var m=store.readBatch(epoch,List.of(r.publicPlaceId())).get(r.publicPlaceId());assertThat(m.graph().collectedAt()).isEqualTo(anchor);assertThat(m.images().getFirst().collectedAt()).isEqualTo(anchor);assertThat(m.images().getFirst().freshUntil()).isEqualTo(anchor.plusSeconds(7776000));assertThat(db.admin.sql("select due_at is null from pinpop.shared_place_enrichment_cleanup where image_id=:id").param("id",id).query(Boolean.class).single()).isTrue();
    }
    private SharedUsePolicy policy(boolean enabled,boolean collect){
        var naver=shared(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML);var tavily=shared(EnrichmentSourceProfile.Source.TAVILY_WEB);var grant=new SharedEnrichmentSourceProfile.Grant(enabled?SharedEnrichmentSourceProfile.Use.ENABLED:SharedEnrichmentSourceProfile.Use.STOPPED,enabled&&collect,null,enabled?new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE,null,null):null);
        return new SharedUsePolicy(new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,false,null,new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE,null,null)),List.of(new SharedEnrichmentSourceProfile(naver.source(),grant,grant),tavily));
    }
    @Test void pendingStopImmediatelyFencesOldSnapshotsAndCannotBeRevertedByAStaleWriter(){
        var registry=new JdbcSharedUsePolicyState(db.admin);var original=policy(true,true);
        var r=request(place());var first=claimed(r);db.inTx(()->store.publishText(first,graph(0),profiles));photo(first);
        var stopped=policy(false,false);db.adminTx.execute(s->{registry.prepare(1,stopped);return null;});
        var env=new org.springframework.mock.env.MockEnvironment().withProperty("pinpop.shared-place-enrichment.enabled","true").withProperty("pinpop.shared-place-enrichment.policy",new SharedEnrichmentJsonCodec().writePolicy(original));var current=new com.pinpop.placeenrichment.bootstrap.neutral.SharedEnrichmentSettings(env,registry);
        assertThat(read(r.publicPlaceId(),current).graph()).isNull();assertThat(read(r.publicPlaceId(),current).images()).isEmpty();assertThat(current.policyApplied()).isFalse();
        assertThatThrownBy(()->db.adminTx.execute(s->{registry.prepare(0,original);return null;})).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->db.adminTx.execute(s->{registry.activate(1,stopped.digest());return null;})).isInstanceOf(IllegalStateException.class);
        assertThat(registry.read().pending()).isEqualTo(stopped);assertThat(registry.read().revision()).isEqualTo(1);
    }

    @Test void guardedReadsAndMutationUseOneConnectionEachAndPolicyApplyWaitsForReaders()throws Exception{
        try(var pool=new com.zaxxer.hikari.HikariDataSource()){
            pool.setJdbcUrl(db.postgres.getJdbcUrl());pool.setUsername("pinpop_auth_runtime");pool.setPassword("neutral-v31-fixture-runtime");pool.setMaximumPoolSize(5);pool.setMinimumIdle(0);pool.setConnectionTimeout(500);
            var jdbc=org.springframework.jdbc.core.simple.JdbcClient.create(pool);var manager=new org.springframework.jdbc.support.JdbcTransactionManager(pool);var tx=new org.springframework.transaction.support.TransactionTemplate(manager);
            var guarded=new JdbcSharedEnrichmentStore(jdbc).withReadDataSource(pool);var registry=new JdbcSharedUsePolicyState(jdbc,manager);var entered=new CountDownLatch(3);var release=new CountDownLatch(1);
            var readTx=new org.springframework.transaction.support.TransactionTemplate(manager);readTx.setReadOnly(true);readTx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);
            try(var threads=Executors.newFixedThreadPool(4)){
                Callable<Long> read=()->{try(var lease=guarded.beginRead()){return readTx.execute(st->{long revision=registry.current().revision();entered.countDown();await(release);assertThat(registry.current().revision()).isEqualTo(revision);return revision;});}};
                var first=threads.submit(read);var second=threads.submit(read);var write=threads.submit(()->tx.execute(st->{guarded.lockAdmission(null);long revision=registry.current().revision();entered.countDown();await(release);return revision;}));
                assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(3);
                var applying=threads.submit(()->db.adminTx.execute(st->{new JdbcSharedUsePolicyState(db.admin).prepare(1,policy(false,false));return true;}));
                assertThatThrownBy(()->applying.get(100,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();assertThat(first.get(5,TimeUnit.SECONDS)).isEqualTo(1);assertThat(second.get(5,TimeUnit.SECONDS)).isEqualTo(1);assertThat(write.get(5,TimeUnit.SECONDS)).isEqualTo(1);assertThat(applying.get(5,TimeUnit.SECONDS)).isTrue();
            }finally{release.countDown();}
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
            assertThatThrownBy(()->{try(var lease=guarded.beginRead()){readTx.execute(st->{registry.current();throw new IllegalStateException("synthetic rollback");});}}).isInstanceOf(IllegalStateException.class);
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isZero();
            db.adminTx.execute(st->{assertThat(db.admin.sql("select pg_try_advisory_xact_lock(hashtextextended('pinpop.shared-policy.v1',0))").query(Boolean.class).single()).isTrue();return true;});
        }
    }
    private static void await(CountDownLatch gate){try{if(!gate.await(5,TimeUnit.SECONDS))throw new AssertionError("latch deadline");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}}
    @Test void publicationAndStopAreSerializedAndReallowCannotResurrectOldSourceUses()throws Exception{
        var r=request(place());var job=claimed(r);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var registry=new JdbcSharedUsePolicyState(db.admin);
        try(var threads=Executors.newFixedThreadPool(2)){
            var publish=threads.submit(()->db.inTx(()->{store.findJob(job.id(),true).orElseThrow();entered.countDown();await(release);assertThat(store.publishText(job,graph(0),profiles)).isTrue();assertThat(store.finishImages(job,"EMPTY")).isTrue();return true;}));
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();var stop=threads.submit(()->db.adminTx.execute(st->{registry.prepare(1,policy(false,false));return true;}));
            assertThatThrownBy(()->stop.get(100,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);release.countDown();assertThat(publish.get(5,TimeUnit.SECONDS)).isTrue();assertThat(stop.get(5,TimeUnit.SECONDS)).isTrue();
        }finally{release.countDown();}
        db.adminTx.execute(st->{registry.activate(1,policy(false,false).digest());registry.prepare(2,policy(true,true));registry.activate(2,policy(true,true).digest());return true;});
        assertThat(read(r.publicPlaceId(),config()).graph()).isNull();assertThat(db.admin.sql("select bool_and(revoked_at is not null) from pinpop.shared_place_enrichment_source_uses where job_id=:id").param("id",job.id()).query(Boolean.class).single()).isTrue();
    }

    @Test void realLocalPreflightSettlesOriginalDeadlineUnknownAndDeletesFinitePhotosBeforeActivation()throws Exception{
        var r=request(place());var job=claimed(r);db.inTx(()->store.publishText(job,graph(0),profiles));UUID image=photo(job);var reservation=db.inTx(()->store.reserve(job,NeutralEnrichmentCall.Operation.TAVILY_SEARCH)).orElseThrow();db.inTx(()->store.dispatch(job,reservation.id()));
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '1300 seconds',processing_deadline=processing_deadline-interval '1300 seconds',lease_until=lease_until-interval '1300 seconds' where id=:id").param("id",job.id()).update();var original=store.findJob(job.id(),false).orElseThrow();
        var targetBase=policy(true,true);var naver=targetBase.sources().getFirst();var finite=new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,true,null,new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.MAX_AGE,null,60L));var target=new SharedUsePolicy(targetBase.localQueryInput(),List.of(new SharedEnrichmentSourceProfile(naver.source(),naver.information(),finite),targetBase.sources().getLast()));
        var directory=java.nio.file.Files.createTempDirectory("pinpop-shared-preflight-").toRealPath();var objects=new com.pinpop.placeimage.infrastructure.storage.LocalSharedImageObjectStore(directory,com.pinpop.placeimage.infrastructure.storage.SharedImageWorkloadCredentials.Role.WORKER_WRITE);byte[] webp=new byte[20];System.arraycopy("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII),0,webp,0,4);System.arraycopy("WEBP".getBytes(java.nio.charset.StandardCharsets.US_ASCII),0,webp,8,4);objects.put(image,webp,java.time.Duration.ofSeconds(2));
        try(var rabbit=new org.testcontainers.rabbitmq.RabbitMQContainer("rabbitmq:4.1.4-management").withNetwork(network).withNetworkAliases("rabbitmq").withEnv("RABBITMQ_DEFAULT_VHOST","/pinpop")){
            rabbit.start();
            var connections=new org.springframework.amqp.rabbit.connection.CachingConnectionFactory(rabbit.getHost(),rabbit.getAmqpPort());connections.setUsername(rabbit.getAdminUsername());connections.setPassword(rabbit.getAdminPassword());connections.setVirtualHost("/pinpop");
            try{var admin=new org.springframework.amqp.rabbit.core.RabbitAdmin(connections);for(var declaration:com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology.declarables().getDeclarables()){if(declaration instanceof org.springframework.amqp.core.Exchange e)admin.declareExchange(e);else if(declaration instanceof org.springframework.amqp.core.Queue q)admin.declareQueue(q);else if(declaration instanceof org.springframework.amqp.core.Binding b)admin.declareBinding(b);}
                try(var publisher=new com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentPublisher(connections)){assertThat(publisher.publish(com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishRequest.shared(job.id(),original.requestedAt()),com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.Route.PRIMARY).confirmed()).isTrue();}
                runLocal(network,directory,rabbit,target,1,"up");assertThat(store.findJob(job.id(),false).orElseThrow().deadline()).isEqualTo(original.deadline());assertThat(store.calls(job.id()).getFirst().state()).isEqualTo("UNKNOWN");assertThat(store.calls(job.id()).getFirst().accounted()).isEqualByComparingTo(reservation.reserved());assertThat(java.nio.file.Files.exists(directory.resolve(image.toString()))).isFalse();assertThat(new JdbcSharedUsePolicyState(db.admin).read().revision()).isEqualTo(2);
                try(var connection=connections.createConnection();var channel=connection.createChannel(false)){assertThat(channel.queueDeclarePassive(com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE).getMessageCount()).isZero();}
                runLocal(network,directory,rabbit,target,2,"down");assertThat(new JdbcSharedUsePolicyState(db.admin).read().revision()).isEqualTo(2);assertThat(store.findJob(job.id(),false)).isPresent();
            }finally{connections.destroy();}
        }finally{try(var paths=java.nio.file.Files.walk(directory)){for(var path:paths.sorted(java.util.Comparator.reverseOrder()).toList())java.nio.file.Files.deleteIfExists(path);}}
    }
    @Test void freshLocalPreflightAcceptsAbsentQueueAndResumesPendingWithoutResetOrQueueCreation()throws Exception{
        String ledger=db.admin.sql("select coalesce(jsonb_agg(to_jsonb(w) order by window_started_at),'[]'::jsonb)::text from pinpop.paid_extraction_budget_windows w").query(String.class).single();
        var target=policy(true,true);var directory=java.nio.file.Files.createTempDirectory("pinpop-shared-first-start-").toRealPath();
        try(var rabbit=new org.testcontainers.rabbitmq.RabbitMQContainer("rabbitmq:4.1.4-management").withNetwork(network).withNetworkAliases("rabbitmq").withEnv("RABBITMQ_DEFAULT_VHOST","/pinpop")){
            rabbit.start();
            for(boolean pending:List.of(false,true)){
                    db.admin.sql("update pinpop.shared_place_enrichment_policy_state set active_revision=0,active_policy=null,active_digest=null,pending_policy=null,pending_digest=null,input_revoked_before=null").update();
                    if(pending)db.adminTx.execute(st->{new JdbcSharedUsePolicyState(db.admin).prepare(0,target);return true;});
                    runLocal(network,directory,rabbit,target,0,"up");
                    assertThat(new JdbcSharedUsePolicyState(db.admin).read().revision()).isEqualTo(1);
                    runLocal(network,directory,rabbit,target,1,"up");runLocal(network,directory,rabbit,target,1,"down");
                    assertThat(new JdbcSharedUsePolicyState(db.admin).read().revision()).isEqualTo(1);
                    assertThat(db.admin.sql("select epoch from pinpop.place_runtime_state where singleton").query(UUID.class).single()).isEqualTo(epoch);
                    assertThat(db.admin.sql("select coalesce(jsonb_agg(to_jsonb(w) order by window_started_at),'[]'::jsonb)::text from pinpop.paid_extraction_budget_windows w").query(String.class).single()).isEqualTo(ledger);
                    assertThat(db.admin.sql("select count(*) from pinpop.shared_place_enrichment_jobs").query(Integer.class).single()).isZero();
                    assertThat(rabbit.execInContainer("rabbitmqctl","list_queues","-q","--no-table-headers","-p","/pinpop","name").getStdout().strip()).isEmpty();
            }
        }finally{try(var paths=java.nio.file.Files.walk(directory)){for(var path:paths.sorted(java.util.Comparator.reverseOrder()).toList())java.nio.file.Files.deleteIfExists(path);}}
    }
    private void assertDatabaseEndpoint(){
        var current=org.testcontainers.DockerClientFactory.instance().client().inspectContainerCmd(db.postgres.getContainerId()).exec();
        assertThat(current.getState().getRunning()).isTrue();
        assertThat(current.getState().getOOMKilled()).isFalse();
        assertThat(current.getNetworkSettings().getNetworks().values())
            .extracting(com.github.dockerjava.api.model.ContainerNetwork::getNetworkID).containsExactly(network.getId());
        assertThat(current.getNetworkSettings().getPorts().getBindings().get(com.github.dockerjava.api.model.ExposedPort.tcp(5432)))
            .isNotEmpty().extracting(com.github.dockerjava.api.model.Ports.Binding::getHostPortSpec)
            .containsOnly(Integer.toString(publishedDatabasePort));
        assertThat(db.admin.sql("select 1").query(Integer.class).single()).isEqualTo(1);
    }
    private void runLocal(org.testcontainers.containers.Network network,java.nio.file.Path directory,org.testcontainers.rabbitmq.RabbitMQContainer rabbit,SharedUsePolicy target,int expected,String command){
        assertDatabaseEndpoint();
        var runtime=new org.testcontainers.containers.GenericContainer<>("eclipse-temurin:21-jre-noble").withNetwork(network).withFileSystemBind(directory.toString(),"/images",org.testcontainers.containers.BindMode.READ_WRITE).withEnv("PINPOP_SHARED_LOCAL_DEVELOPER_ENABLED","true").withEnv("PINPOP_AUTH_DB_JDBC_URL","jdbc:postgresql://postgres:5432/pinpop").withEnv("PINPOP_AUTH_DB_USERNAME",db.postgres.getUsername()).withEnv("PINPOP_AUTH_DB_PASSWORD",db.postgres.getPassword()).withEnv("PINPOP_SHARED_PLACE_ENRICHMENT_POLICY",new SharedEnrichmentJsonCodec().writePolicy(target)).withEnv("PINPOP_SHARED_LOCAL_EXPECTED_REVISION",Integer.toString(expected)).withEnv("PINPOP_SHARED_IMAGE_STORAGE_MODE","LOCAL_VOLUME").withEnv("PINPOP_SHARED_LOCAL_IMAGE_DIRECTORY","/images").withEnv("PINPOP_RABBITMQ_USERNAME",rabbit.getAdminUsername()).withEnv("PINPOP_RABBITMQ_PASSWORD",rabbit.getAdminPassword());
        var paths=System.getProperty("pinpop.shared.local.runtime-classpath").split(java.io.File.pathSeparator);var classpath=new java.util.ArrayList<String>();for(int i=0;i<paths.length;i++){String destination="/runtime/"+i;runtime.withCopyFileToContainer(org.testcontainers.utility.MountableFile.forHostPath(java.nio.file.Path.of(paths[i]).toAbsolutePath()),destination);classpath.add(destination);}
        runtime.withCommand("java","-cp",String.join(":",classpath),"com.pinpop.placeenrichment.bootstrap.local.SharedLocalRuntime",command).withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(java.time.Duration.ofSeconds(90)));try(runtime){runtime.start();assertThat(runtime.getCurrentContainerInfo().getState().getExitCodeLong()).as(runtime.getLogs()).isZero();}
        assertDatabaseEndpoint();
    }

    @Test void unboundedReplacementRemovesRetiredGenerationAfterGraceButPreservesCurrentGraphAndImages(){
        var r=request(place());var first=claimed(r);db.inTx(()->store.publishText(first,graph(0),profiles));UUID oldImage=photo(first);db.inTx(()->store.finishImages(first,"READY"));stale(first.id());var next=claimed(new Request(r.owner(),epoch,r.cardId(),r.publicPlaceId(),UUID.randomUUID(),r.bodyDigest()));db.inTx(()->store.publishText(next,graph(0),profiles));UUID currentImage=photo(next);db.inTx(()->store.finishImages(next,"READY"));var pointer=store.root(epoch,r.publicPlaceId(),false).orElseThrow().snapshot();
        db.admin.sql("delete from pinpop.private_shared_enrichment_receipts where job_id=:job").param("job",first.id()).update();db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '8 days',processing_deadline=processing_deadline-interval '8 days',terminal_at=terminal_at-interval '8 days' where id=:job").param("job",first.id()).update();db.admin.sql("update pinpop.shared_place_image_assets set state='PURGED' where id=:id").param("id",oldImage).update();
        var cleanup=new SharedEnrichmentMaintenanceStore(db.runtime);db.inTx(()->{cleanup.suppress(profiles);cleanup.purgeMetadata();return true;});
        assertThat(store.findJob(first.id(),false)).isEmpty();assertThat(store.root(epoch,r.publicPlaceId(),false).orElseThrow().snapshot()).isEqualTo(pointer);var current=store.readBatch(epoch,List.of(r.publicPlaceId())).get(r.publicPlaceId());assertThat(current.graph()).isNotNull();assertThat(current.images().getFirst().id()).isEqualTo(currentImage);
    }

    @Test void missingOrMismatchedReplicaPolicyFailsReadButActiveAndPendingReadersSeeSuppression(){
        var original=policy(true,true);var registry=new JdbcSharedUsePolicyState(db.admin);var env=new org.springframework.mock.env.MockEnvironment().withProperty("pinpop.shared-place-enrichment.enabled","true");var settings=new com.pinpop.placeenrichment.bootstrap.neutral.SharedEnrichmentSettings(env,registry);assertThat(settings.readPolicyMismatch()).isTrue();env.setProperty("pinpop.shared-place-enrichment.policy","{}");assertThat(settings.readPolicyMismatch()).isTrue();env.setProperty("pinpop.shared-place-enrichment.policy",new SharedEnrichmentJsonCodec().writePolicy(policy(false,false)));assertThat(settings.readPolicyMismatch()).isTrue();env.setProperty("pinpop.shared-place-enrichment.policy",new SharedEnrichmentJsonCodec().writePolicy(original));assertThat(settings.readPolicyMismatch()).isFalse();
        db.adminTx.execute(st->{registry.prepare(1,policy(false,false));return true;});assertThat(settings.readPolicyMismatch()).isFalse();env.setProperty("pinpop.shared-place-enrichment.policy",new SharedEnrichmentJsonCodec().writePolicy(policy(false,false)));assertThat(settings.readPolicyMismatch()).isFalse();assertThat(settings.profiles().stream().filter(p->p.source()==EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML).findFirst().orElseThrow().information().use()).isEqualTo(SharedEnrichmentSourceProfile.Use.STOPPED);
    }

}
