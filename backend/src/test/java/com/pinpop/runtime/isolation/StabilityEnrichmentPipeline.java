package com.pinpop.runtime.isolation;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentUsageCostPort;
import com.pinpop.placeenrichment.application.service.consumer.*;
import com.pinpop.placeenrichment.bootstrap.worker.NeutralEnrichmentWorkerAdapter;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** DB intents/admission/ledger/publication and real consumer, under a four-delivery executor. */
final class StabilityEnrichmentPipeline {
    final StabilityPipelineDatabase database;
    final StabilityProviderRuntime providers;
    final ConsumeSharedEnrichmentService consumer;
    final AtomicInteger active=new AtomicInteger(),maxActive=new AtomicInteger();

    StabilityEnrichmentPipeline(StabilityPipelineDatabase database,StabilityProviderRuntime providers,SharedPlaceImageWorkerUseCase images){
        this.database=database;this.providers=providers;
        var execution=new NeutralEnrichmentWorkerAdapter(providers.naver.legacy,providers.naver.adapter,null,null,
                providers.model,providers.modelReadiness,providers.coordinator);
        var stage=new SharedEnrichmentImageStageService(database.store,database.store,database.store,database.config,database.tx,database.inputs,images);
        consumer=new ConsumeSharedEnrichmentService(database.store,database.store,database.config,database.tx,database.inputs,execution,
                NeutralEnrichmentUsageCostPort.unknown(),stage);
    }

    Map<String,Object> campaign(int count,StabilityExtractionPipeline extraction,java.util.function.BooleanSupplier imageOcrContention)throws Exception{
        maxActive.set(0);extraction.maxActive.set(0);extraction.ocrOutcomes.clear();extraction.maxCropCount.set(0);
        int beforeOcrModel=providers.ocrCalls.get(),beforeEnrichmentModel=providers.enrichmentModelCalls.get();var startBarrier=new CyclicBarrier(8);
        var acceptedNanos=new HashMap<UUID,Long>();var beganNanos=new ConcurrentHashMap<UUID,Long>();var endedNanos=new ConcurrentHashMap<UUID,Long>();
        List<StabilityPipelineDatabase.Saved> saved=new ArrayList<>();
        for(int group=0;group<count/10;group++){UUID owner=database.owner();for(int i=0;i<10;i++){long accepted=System.nanoTime();var value=database.save(owner,count*100+group*10+i);saved.add(value);acceptedNanos.put(value.place(),accepted);}}
        Set<UUID> places=saved.stream().map(StabilityPipelineDatabase.Saved::place).collect(java.util.stream.Collectors.toSet());
        List<UUID> extractionJobs=new ArrayList<>();for(int i=0;i<4;i++)extractionJobs.add(extraction.admit());
        int beforeOcr=extraction.ocrAttempts.get(),beforeCompleted=extraction.completed.get();
        var delivered=new HashSet<UUID>();var running=new LinkedHashMap<UUID,Future<?>>();var finished=new ArrayList<UUID>();
        long started=System.nanoTime(),deadline=started+TimeUnit.MINUTES.toNanos(10);
        int maxReady=0;boolean workerOverlap=false,resourceContention=false;
        try(var workers=Executors.newFixedThreadPool(4);var extractionWorkers=Executors.newFixedThreadPool(4)){
            var extractionCalls=extractionJobs.stream().map(id->extractionWorkers.submit(()->extraction.run(id,startBarrier))).toList();
            while(finished.size()<count){
                if(System.nanoTime()>=deadline)throw new AssertionError("actual pipeline burst deadline");
                workerOverlap|=active.get()==4&&extraction.active.get()==4;
                resourceContention|=extraction.active.get()>0&&active.get()>0&&imageOcrContention.getAsBoolean();
                database.heartbeat();
                // Advance only the fixture's dispatch clock; never fabricate job completion or
                // alter first acceptance / execution deadline. Production admission still owns all caps.
                database.admin.sql("UPDATE pinpop.private_enrichment_intents SET next_check_at=clock_timestamp() WHERE state IN ('WAITING','DEFERRED_CAPACITY','ADMITTED')").update();
                for(int i=0;i<4;i++)database.intentService.tick();
                int ready=(int)database.scalar("SELECT count(*) FROM pinpop.shared_place_enrichment_jobs WHERE terminal_at IS NULL");
                maxReady=Math.max(maxReady,ready);require(ready<=20,"durable ready cap");
                for(var entry:new ArrayList<>(running.entrySet()))if(entry.getValue().isDone()){
                    entry.getValue().get();running.remove(entry.getKey());finished.add(entry.getKey());
                }
                if(running.size()<4){
                    var jobs=database.admin.sql("SELECT id FROM pinpop.shared_place_enrichment_jobs WHERE terminal_at IS NULL AND public_place_id IN (:places) ORDER BY requested_at,id")
                            .param("places",places).query(UUID.class).list();
                    for(UUID id:jobs)if(!delivered.contains(id)&&running.size()<4){
                        boolean initial=delivered.size()<4;delivered.add(id);running.put(id,workers.submit(()->{
                            maxActive.accumulateAndGet(active.incrementAndGet(),Math::max);
                            try{StabilityExtractionPipeline.await(initial?startBarrier:null);beganNanos.put(id,System.nanoTime());consumeDelivery(id);endedNanos.put(id,System.nanoTime());}
                            finally{active.decrementAndGet();}
                        }));
                    }
                }
                Thread.sleep(25);
            }
            for(var result:extractionCalls)result.get(120,TimeUnit.SECONDS);
        }
        if(providers.failure.get()!=null)throw new AssertionError("loopback provider failure",providers.failure.get());
        require(extraction.completed.get()-beforeCompleted==4&&extraction.ocrAttempts.get()-beforeOcr==4,"four actual extraction/OCR pipelines");
        require(maxActive.get()==4&&extraction.maxActive.get()==4&&workerOverlap&&resourceContention,"actual competing Worker/resource concurrency");
        require(extraction.ocrOutcomes.getOrDefault(com.pinpop.extractionocr.application.port.in.RecognizeImageText.Status.SUCCESS,new AtomicInteger()).get()>=1
                && extraction.ocrOutcomes.entrySet().stream().allMatch(e->Set.of(com.pinpop.extractionocr.application.port.in.RecognizeImageText.Status.SUCCESS,com.pinpop.extractionocr.application.port.in.RecognizeImageText.Status.BUSY).contains(e.getKey()))
                && providers.ocrCalls.get()>beforeOcrModel,"actual dense OCR and OCR model under contention: "+extraction.ocrOutcomes);
        List<Long> queue=new ArrayList<>(),execution=new ArrayList<>(),endToEnd=new ArrayList<>();
        for(UUID id:finished){
            var job=database.store.findJob(id,false).orElseThrow();
            require(job.terminalAt()!=null&&Set.of("READY","PARTIAL").contains(job.textStatus())&&job.imageStatus().equals("READY"),"actual terminal statuses: "+job.textStatus()+"/"+job.imageStatus());
            // Monotonic observations surround actual save/consumer calls; persisted job times
            // have whole-second precision and cannot resolve a subsecond initial queue wait.
            long accepted=acceptedNanos.get(job.input().publicPlaceId()),began=beganNanos.get(id),ended=endedNanos.get(id);
            queue.add(TimeUnit.NANOSECONDS.toMillis(began-accepted));
            execution.add(TimeUnit.NANOSECONDS.toMillis(ended-began));
            endToEnd.add(TimeUnit.NANOSECONDS.toMillis(ended-accepted));
        }
        long ledgerModelCalls=0;
        for(UUID id:finished)for(var call:database.store.calls(id))if(call.operation().model()){
            require(call.observation()!=null&&call.observation().actualCallCount()!=null,"settled model call count");
            ledgerModelCalls+=call.observation().actualCallCount();
        }
        require(ledgerModelCalls==providers.enrichmentModelCalls.get()-beforeEnrichmentModel,"actual model HTTP versus ledger count");
        long published=published(places);require(published==count,"actual published image membership");
        var endpoints=providers.endpointSnapshot();int ocrAttempts=extraction.ocrAttempts.get();long attempts=database.scalar("SELECT count(*) FROM pinpop.shared_place_enrichment_attempts");
        for(UUID id:finished)consume(id);
        for(UUID id:extractionJobs)extraction.replay(id);
        require(endpoints.equals(providers.endpointSnapshot())&&ocrAttempts==extraction.ocrAttempts.get()&&attempts==database.scalar("SELECT count(*) FROM pinpop.shared_place_enrichment_attempts")&&published==published(places),"terminal replay duplicated dispatch/publication");
        long unknown=database.scalar("SELECT count(*) FROM pinpop.shared_place_enrichment_attempts WHERE state IN ('RESERVED','DISPATCHED','UNKNOWN')");
        require(unknown==0,"unsettled successful attempts");
        return Map.ofEntries(Map.entry("case","burst-"+count),Map.entry("submitted",count),Map.entry("completed",finished.size()),
                Map.entry("maxConsumers",maxActive.get()),Map.entry("maxReady",maxReady),Map.entry("extractionSubmitted",4),Map.entry("extractionCompleted",4),Map.entry("extractionOcrAttempts",4),
                Map.entry("publishedImages",published),Map.entry("workerOverlap",workerOverlap),Map.entry("resourceContention",resourceContention),
                Map.entry("ocrOutcomes",extraction.ocrOutcomes.entrySet().stream().collect(java.util.stream.Collectors.toMap(e->e.getKey().name(),e->e.getValue().get()))),Map.entry("ocrModelCalls",providers.ocrCalls.get()-beforeOcrModel),Map.entry("queueMs",percentiles(queue)),Map.entry("executionMs",percentiles(execution)),Map.entry("endToEndMs",percentiles(endToEnd)),
                Map.entry("duplicatePaidDispatchAfterReplay",0),Map.entry("duplicatePublicationAfterReplay",0));
    }
    void consume(UUID id){
        maxActive.accumulateAndGet(active.incrementAndGet(),Math::max);
        try{consumeDelivery(id);}finally{active.decrementAndGet();}
    }
    void consumeDelivery(UUID id){
            var job=database.store.findJob(id,false).orElseThrow();
            var result=consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(id,null,job.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED));
            require(result.outcome()==ConsumePlaceEnrichmentJobUseCase.Outcome.ACK,"actual enrichment delivery: "+result.outcome());
    }
    Map<String,Object> fencedImage(com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity capacity,
                                  java.util.function.BooleanSupplier codecWaiting)throws Exception {
        var saved=database.save(database.owner(),9000);
        var job=admitOne(saved.place());
        var held=capacity.acquire(com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity.Kind.OCR,
                System.nanoTime()+TimeUnit.SECONDS.toNanos(20),()->true);
        try(var executor=Executors.newSingleThreadExecutor()){
            var request=new ConsumePlaceEnrichmentJobUseCase.Request(job.id(),null,job.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED);
            var result=executor.submit(()->consumer.consume(request));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
            while(!codecWaiting.getAsBoolean()){
                if(result.isDone())throw new AssertionError("fence fixture never reached actual codec wait: "+result.get().outcome());
                require(System.nanoTime()<deadline,"fence fixture codec wait");Thread.sleep(10);
            }
            database.admin.sql("UPDATE pinpop.shared_place_enrichment_jobs SET fence=fence+1 WHERE id=:id").param("id",job.id()).update();
            held.close();
            require(result.get(10,TimeUnit.SECONDS).outcome()==ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE,"lost fence preserves uncertain delivery");
        }finally{held.close();}
        require(published(Set.of(saved.place()))==0&&database.admin.sql("SELECT count(*) FROM pinpop.shared_place_image_assets WHERE job_id=:id").param("id",job.id()).query(Long.class).single()==0,"late publication after lost fence");
        var endpoints=providers.endpointSnapshot();
        // Exercise the real supervisor after advancing this isolated fixture's whole first-start
        // tuple. No SQL terminal status or result is fabricated.
        database.admin.sql("""
            UPDATE pinpop.shared_place_enrichment_jobs SET requested_at=requested_at-interval '1300 seconds',
              processing_deadline=processing_deadline-interval '1300 seconds',execution_started_at=execution_started_at-interval '1300 seconds',
              execution_deadline=execution_deadline-interval '1300 seconds',lease_until=lease_until-interval '1300 seconds' WHERE id=:id
            """).param("id",job.id()).update();
        require(database.tx.write(()->database.store.supervise())>=1,"actual supervisor terminalization");
        consume(job.id());require(providers.endpointSnapshot().equals(endpoints),"supervised replay dispatch");
        var recovery=database.save(database.owner(),9001);var next=admitOne(recovery.place());consume(next.id());
        require(published(Set.of(recovery.place()))==1,"real pipeline recovery after fence loss");
        return Map.of("case","actual-db-fence-and-recovery","latePublishedImages",0,"unexpectedPaidReplay",0,"recoveryPublishedImages",1);
    }
    private com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Job admitOne(UUID place)throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while(true){database.heartbeat();database.intentService.tick();var job=database.store.active(place);if(job.isPresent())return job.get();
            require(System.nanoTime()<deadline,"actual single intent admission");Thread.sleep(25);}
    }
    long published(Set<UUID> places){return database.admin.sql("""
        SELECT count(*) FROM pinpop.shared_place_enrichment_roots r JOIN pinpop.shared_place_image_runs run ON run.id=r.current_image_run_id
        JOIN pinpop.shared_place_image_memberships m ON m.run_id=run.id JOIN pinpop.shared_place_image_assets a ON a.id=m.image_id AND a.run_id=m.run_id
        WHERE r.public_place_id IN (:places) AND run.state='READY' AND a.state='UPLOADED'
        """).param("places",places).query(Long.class).single();}
    static Map<String,Long> percentiles(List<Long> values){var sorted=values.stream().sorted().toList();require(!sorted.isEmpty()&&sorted.getFirst()>=0,"measured durations");
        return Map.of("count",(long)sorted.size(),"p50",sorted.get((int)Math.ceil(sorted.size()*.5)-1),"p95",sorted.get((int)Math.ceil(sorted.size()*.95)-1),"max",sorted.getLast());}
    static void require(boolean condition,String message){if(!condition)throw new AssertionError(message);}
}
