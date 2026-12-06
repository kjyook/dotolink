package com.pinpop.extractionjob.benchmark.comparison;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.sql.DataSource;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Test-only bridge, excluded from comparison.jar and fixture.jar. */
public final class ComparisonRuntimeTestSupport {
    private static ExtractionJobWorkerStore.Lease lease(UUID id){Instant now=Instant.now();return new ExtractionJobWorkerStore.Lease(id,UUID.randomUUID(),"https://www.instagram.com/p/Fixture/",1,UUID.randomUUID(),now.plusSeconds(900),now.plusSeconds(3600),ExtractionResultProfile.NAVER_V1,now.minusSeconds(1),now,UUID.randomUUID());}
    private static ComparisonInvocation.Token claimed(ComparisonInvocation inv,int seq){UUID id=UUID.randomUUID();var t=inv.begin(id);inv.claimed(lease(id),seq);return t;}
    public static void independentParallelVersions()throws Exception{
        var inv=new ComparisonInvocation();var checking=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()){
            var first=threads.submit(()->{
                var t=claimed(inv,0);var original=mock(AdmissionLease.class);
                when(original.isActive()).thenAnswer(call->{checking.countDown();assertTrue(release.await(3,TimeUnit.SECONDS));return false;});
                inv.coordinatorBegin(t);inv.coordinatorEnd(t,original,false);inv.terminal(t.jobId,1,true);
                assertNotNull(inv.returned(t,RunExtractionJobUseCase.Outcome.ACK,0));inv.ended(t);
            });
            assertTrue(checking.await(3,TimeUnit.SECONDS));
            try{var second=threads.submit(()->{
                var t=claimed(inv,1);inv.coordinatorBegin(t);inv.coordinatorEnd(t,null,false);
                var http=inv.httpIntent();inv.httpOperation(http,1,1,"naver-local");inv.httpSettled(http);
                inv.dbEnqueued(t);inv.dbFinished(t);inv.terminal(t.jobId,1,true);
                assertNotNull(inv.returned(t,RunExtractionJobUseCase.Outcome.ACK,1));inv.ended(t);
            });second.get(3,TimeUnit.SECONDS);}finally{release.countDown();}
            first.get(3,TimeUnit.SECONDS);assertFalse(inv.failed());
        }finally{release.countDown();}
    }
    public static void cancelledFutureRetainsActualTail()throws Exception{
        var inv=new ComparisonInvocation();var token=claimed(inv,0);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var cache=new JdbcSourceContextCacheAdapter(mock(DataSource.class))){
            ComparisonObservedExecutor.install(cache,inv);var f=JdbcSourceContextCacheAdapter.class.getDeclaredField("checkoutExecutor");f.setAccessible(true);var executor=(ExecutorService)f.get(cache);
            var future=executor.submit(()->{entered.countDown();while(release.getCount()>0){try{release.await();}catch(InterruptedException ignored){/* simulate a real JDBC close tail */}};});
            try{assertTrue(entered.await(3,TimeUnit.SECONDS));assertTrue(future.cancel(true));assertTrue(future.isDone());assertEquals(1,inv.databaseTasks());}
            finally{release.countDown();}
            await(()->inv.databaseTasks()==0);inv.terminal(token.jobId,1,true);assertNotNull(inv.returned(token,RunExtractionJobUseCase.Outcome.ACK,0));inv.ended(token);assertFalse(inv.failed());
        }finally{release.countDown();}
    }
    public static void nestedTasksKeepOriginalToken()throws Exception{
        var inv=new ComparisonInvocation();var token=claimed(inv,0);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var cache=new JdbcSourceContextCacheAdapter(mock(DataSource.class))){
            ComparisonObservedExecutor.install(cache,inv);var f=JdbcSourceContextCacheAdapter.class.getDeclaredField("checkoutExecutor");f.setAccessible(true);var executor=(ExecutorService)f.get(cache);
            var outer=executor.submit(()->{assertSame(token,inv.currentThread());executor.submit(()->{assertSame(token,inv.currentThread());entered.countDown();try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException();}});try{entered.await();release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException();}});
            try{assertTrue(entered.await(3,TimeUnit.SECONDS));assertEquals(2,inv.databaseTasks());}finally{release.countDown();}
            outer.get(3,TimeUnit.SECONDS);await(()->inv.databaseTasks()==0);inv.terminal(token.jobId,1,true);assertNotNull(inv.returned(token,RunExtractionJobUseCase.Outcome.ACK,0));inv.ended(token);
        }finally{release.countDown();}
    }
    public static void activeOriginalLeaseFailsClosed(){
        var inv=new ComparisonInvocation();var token=claimed(inv,0);var original=mock(AdmissionLease.class);when(original.isActive()).thenReturn(true);
        inv.coordinatorBegin(token);inv.coordinatorEnd(token,original,false);inv.terminal(token.jobId,1,true);
        assertThrows(IllegalStateException.class,()->inv.returned(token,RunExtractionJobUseCase.Outcome.ACK,0));assertTrue(inv.failed());
    }
    public static void naverActivationUsesOriginalLease(){
        var inv=new ComparisonInvocation();var token=claimed(inv,0);var original=mock(ProviderConcurrencyCoordinator.class);var lease=mock(AdmissionLease.class);
        var command=new RequestAdmissionCommand(ProviderRoute.PLACE_RESOLUTION,System.nanoTime()+TimeUnit.SECONDS.toNanos(3),()->false);
        when(original.acquireRequest(command)).thenReturn(new AdmissionResult.Granted(lease));var observed=new ComparisonCoordinatorObservation(original,inv);
        assertSame(lease,((AdmissionResult.Granted)observed.acquireRequest(command)).lease());
        observed.activateNaverDiscovery(lease,NaverDiscoveryMode.SOURCE);verify(original).activateNaverDiscovery(same(lease),eq(NaverDiscoveryMode.SOURCE));
        inv.terminal(token.jobId,1,true);assertNotNull(inv.returned(token,RunExtractionJobUseCase.Outcome.ACK,0));inv.ended(token);
    }
    public static void realNaverCoordinatorStages(){
        var inv=new ComparisonInvocation();var token=claimed(inv,0);
        try(var real=new com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator(com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{})){
            var observed=new ComparisonCoordinatorObservation(real,inv);long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            var request=((AdmissionResult.Granted)observed.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PLACE_RESOLUTION,deadline,()->false))).lease();
            try(var stage=((StageAdmissionResult.Granted)observed.acquireStage(new StageAdmissionCommand(request,ProviderStage.APIFY,deadline,()->false))).lease()){
                stage.recordDispatch(1);observed.recordCleanupTerminal(request,"SUCCEEDED","NONE");
            }
            observed.recordStageBypass(new StageBypassCommand(request,ProviderStage.GEMINI,StageBypassReason.VALIDATED_SOURCE_CONTEXT_CACHE));
            observed.activateNaverDiscovery(request,NaverDiscoveryMode.SOURCE);
            for(var kind:List.of(ProviderStage.NAVER_LOCAL,ProviderStage.NAVER_SERP_DISCOVERY))try(var stage=((StageAdmissionResult.Granted)observed.acquireStage(new StageAdmissionCommand(request,kind,deadline,()->false))).lease()){stage.recordDispatch(1);}
            request.close();inv.terminal(token.jobId,1,true);var drain=inv.returned(token,RunExtractionJobUseCase.Outcome.ACK,0);assertNotNull(drain);
            assertEquals(Set.of("APIFY","NAVER_LOCAL","NAVER_SERP_DISCOVERY"),drain.stageAdmission().keySet());
            for(var timing:drain.stageAdmission().values()){
                assertEquals(1,timing.get("attempts"));assertEquals(1,timing.get("granted"));assertEquals(0,timing.get("rejected"));assertEquals(0,timing.get("threw"));
                assertTrue((Double)timing.get("elapsedMs")>=0);assertEquals(timing.get("elapsedMs"),timing.get("maxMs"));
            }
            inv.ended(token);
        }
    }
    public static void originalFlightsRemainOwnedUntilDefiniteSettlement(){
        var inv=new ComparisonInvocation();var token=claimed(inv,0);
        var original=mock(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.class);
        var key=new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey(new byte[32],new byte[32]);
        var handle=new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Handle(key,UUID.randomUUID(),1);
        when(original.claim(same(key),eq(true),anyLong(),anyLong())).thenReturn(new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Leader(handle));
        var observed=new ComparisonFlights(original,inv);assertSame(handle,((com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Leader)observed.claim(key,true,5,50)).handle());assertEquals(1,token.pendingFlights);
        var clone=new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Handle(key,handle.leader(),1);
        assertThrows(IllegalStateException.class,()->observed.settle(clone,com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.State.COMPLETED,50));
        when(original.settle(same(handle),eq(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.State.UNKNOWN),anyLong())).thenReturn(true);
        assertTrue(observed.settle(handle,com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.State.UNKNOWN,50));assertEquals(1,token.pendingFlights);
        when(original.settle(same(handle),eq(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.State.COMPLETED),anyLong())).thenReturn(true);
        assertTrue(observed.settle(handle,com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.State.COMPLETED,50));assertEquals(0,token.pendingFlights);
        assertTrue(observed.settle(handle,com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.State.COMPLETED,50));assertEquals(0,token.pendingFlights);
        inv.terminal(token.jobId,1,true);assertNotNull(inv.returned(token,RunExtractionJobUseCase.Outcome.ACK,0));inv.ended(token);
    }
    public static void saturatedJobCannotBlockAnotherJobsCleanup()throws Exception{
        var inv=new ComparisonInvocation();var first=claimed(inv,0);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        var json=new tools.jackson.databind.ObjectMapper();
        var admission=new ComparisonHttpAdmission((type,fields,key,timeout,cleanup)->{
            if(((Integer)fields.get("jobSeq"))==1){entered.countDown();assertTrue(release.await(2,TimeUnit.SECONDS));}
            return json.createObjectNode().put("opId",UUID.randomUUID().toString()).put("holdId","fixture").put("remainingMs",2000);
        },(type,fields)->{},()->inv.currentThread().jobSeq,()->inv.currentThread().lastOpSeq+1,()->false,inv);
        var create=java.net.http.HttpRequest.newBuilder(java.net.URI.create("https://api.apify.com/v2/acts/fixture/runs")).timeout(Duration.ofSeconds(3)).POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build();
        var cleanup=java.net.http.HttpRequest.newBuilder(java.net.URI.create("https://api.apify.com/v2/actor-runs/fixture")).timeout(Duration.ofSeconds(1)).DELETE().build();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            var blocked=executor.submit(()->{var token=claimed(inv,1);try(var grant=admission.acquire(ComparisonHttpAdmission.Operation.CREATE,create)){}inv.terminal(token.jobId,1,true);assertNotNull(inv.returned(token,RunExtractionJobUseCase.Outcome.ACK,1));inv.ended(token);return true;});
            try{assertTrue(entered.await(2,TimeUnit.SECONDS));try(var grant=admission.acquire(ComparisonHttpAdmission.Operation.DELETE_RUN,cleanup)){}assertEquals(1,first.lastOpSeq);}
            finally{release.countDown();}
            assertTrue(blocked.get(2,TimeUnit.SECONDS));inv.terminal(first.jobId,1,true);assertNotNull(inv.returned(first,RunExtractionJobUseCase.Outcome.ACK,1));inv.ended(first);
        }finally{release.countDown();}
    }
    public static void unclaimedDeadlineKeepsKnownTerminal(){
        var inv=new ComparisonInvocation();UUID id=UUID.randomUUID(),owner=UUID.randomUUID();var token=inv.begin(id);
        var events=new ArrayList<String>();var fields=new ArrayList<Map<String,?>>();
        var signals=new ComparisonJobSignals((type,value)->{events.add(type);fields.add(new LinkedHashMap<>(value));},ignored->new ComparisonJobSignals.Identity(0,owner,ExtractionResultProfile.NAVER_V1),com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.NO_OP,inv,
            ignored->new ComparisonDirectory.Terminal("FAILED","PROCESSING_DEADLINE_EXCEEDED",0,true));
        signals.committed(id,ExtractionResultProfile.NAVER_V1,com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.Outcome.FAILED,1000000);
        signals.executionReturned(token,RunExtractionJobUseCase.Outcome.ACK);
        assertFalse(signals.failed());assertFalse(inv.failed());assertEquals(List.of("JOB_TERMINAL"),events);
        assertEquals("PROCESSING_DEADLINE_EXCEEDED",fields.getFirst().get("failureCode"));assertEquals(false,fields.getFirst().get("budgetReserved"));assertNull(fields.getFirst().get("serviceMs"));
    }
    public static void naverFailureCategories(java.nio.file.Path directory)throws Exception{
        for(var provider:List.of("naver-local","tavily")){
            var dir=java.nio.file.Files.createDirectory(directory.toRealPath().resolve(provider));java.nio.file.Files.setPosixFilePermissions(dir,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            var details=new ComparisonDetailedDiagnostics(dir,1,"a".repeat(64),2);details.execute(0,ExtractionResultProfile.NAVER_V1);
            details.failure(0,com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerFailure.PREPARATION_EXCEPTION,com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerPhase.PREPARATION,com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerCause.INVALID_STATE,provider);
            assertFalse(details.failed());String bytes=java.nio.file.Files.readString(dir.resolve("worker-diagnostics-1.json"));assertTrue(bytes.contains(provider));assertFalse(bytes.contains("caption"));
        }
    }
    private static void await(java.util.function.BooleanSupplier condition)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(!condition.getAsBoolean()&&System.nanoTime()<end)Thread.sleep(5);assertTrue(condition.getAsBoolean());}
    private ComparisonRuntimeTestSupport(){}
}
