package com.pinpop.modelinference.application.service;

import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.modelinference.application.port.in.CancellationSignal;
import com.pinpop.modelinference.application.port.out.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.*;
import java.net.URI;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class SharedPermitBudgetTest {
    static long seconds(long value){return Duration.ofSeconds(value).toNanos();}
    static AdmissionLease request(BoundedProviderConcurrencyCoordinator coordinator,long deadline){
        var lease=((AdmissionResult.Granted)coordinator.acquireRequest(new RequestAdmissionCommand(
            ProviderRoute.PLACE_ENRICHMENT,deadline,()->false))).lease();
        try(var source=((StageAdmissionResult.Granted)coordinator.acquireStage(new StageAdmissionCommand(
                lease,ProviderStage.TAVILY,deadline,()->false))).lease()){source.recordDispatch(1);}
        return lease;
    }
    static RunStructuredPromptCommand command(AdmissionLease lease,SharedPermitBudget policy,CancellationSignal cancellation){
        var session=((ModelInferenceReadiness.Ready)new ModelInferenceReadinessService(()->new ModelProviderResolution.Resolved(
            new ModelProviderSnapshot("local-fixture",URI.create("http://127.0.0.1:1"),Duration.ofSeconds(15)))).check()).session();
        return new RunStructuredPromptCommand("shared",session,new StructuredPromptProfile("place-naver-direct","v1","gemini-3.5-flash-lite","abc","hello",1024),
            new StructuredPromptInput("synthetic"),Duration.ofSeconds(30),cancellation,lease,ModelOutputObserver.NONE,null,
            RunStructuredPromptCommand.RecoveryPolicy.NONE,null,ModelDispatchObserver.NONE,()->true,policy);
    }
    @ParameterizedTest @ValueSource(longs={65,240})
    void queuedGeminiGetsThirtySecondsAfterGrantClampedToTheOriginalStage(long parent)throws Exception{
        var now=new AtomicLong();var checked=new AtomicInteger();var queued=new CountDownLatch(1);var authorized=new AtomicInteger();
        var transport=new RecordingModelTransport(call->{
            assertThat(call.remainingBudget()).isEqualTo(Duration.ofSeconds(Math.min(30,parent-50)));
            assertThat(authorized).hasValue(1);
            return new ModelTransportResult.Succeeded("{}",new ModelTokenUsage(1L,1L,2L,0L));
        });
        try(var concurrency=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{},now::get);
            var threads=Executors.newVirtualThreadPerTaskExecutor();
            var first=request(concurrency,seconds(240));var second=request(concurrency,seconds(240));var waiting=request(concurrency,seconds(parent))){
            try(var a=((StageAdmissionResult.Granted)concurrency.acquireStage(new StageAdmissionCommand(first,ProviderStage.GEMINI,seconds(240),()->false))).lease();
                var b=((StageAdmissionResult.Granted)concurrency.acquireStage(new StageAdmissionCommand(second,ProviderStage.GEMINI,seconds(240),()->false))).lease()){
                var policy=new SharedPermitBudget(seconds(parent),authorized::incrementAndGet,()->{throw new AssertionError("not a timeout");});
                var result=threads.submit(()->new StructuredPromptService(Optional.of(transport),concurrency,now::get).run(command(waiting,policy,()->{
                    if(checked.incrementAndGet()>=3)queued.countDown();return false;
                })));
                assertThat(queued.await(2,TimeUnit.SECONDS)).isTrue();assertThat(result.isDone()).isFalse();assertThat(authorized).hasValue(0);
                now.set(seconds(50));a.close();
                assertThat(result.get(2,TimeUnit.SECONDS)).isInstanceOf(RunStructuredPromptResult.Succeeded.class);
            }
        }
    }
    @Test void onlyTypedStageTimeoutInvokesTransactionalZeroCallAuthority(){
        for(var outcome:List.of(AdmissionOutcome.DEADLINE_EXCEEDED,AdmissionOutcome.QUEUE_FULL,AdmissionOutcome.CANCELLED,AdmissionOutcome.SHUTTING_DOWN)){
            var coordinator=org.mockito.Mockito.mock(ProviderConcurrencyCoordinator.class);
            org.mockito.Mockito.when(coordinator.acquireStage(org.mockito.ArgumentMatchers.any())).thenReturn(new StageAdmissionResult.Rejected(outcome));
            try(var actual=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{},()->0L);
                var lease=request(actual,seconds(240))){
                var settled=new AtomicInteger();var dispatch=new AtomicInteger();var marker=new IllegalStateException("transaction-rejected");
                var policy=new SharedPermitBudget(seconds(240),dispatch::incrementAndGet,()->{settled.incrementAndGet();throw marker;});
                var transport=new RecordingModelTransport(call->{throw new AssertionError("zero physical calls");});
                var service=new StructuredPromptService(Optional.of(transport),coordinator,()->0L);
                if(outcome==AdmissionOutcome.DEADLINE_EXCEEDED)assertThatThrownBy(()->service.run(command(lease,policy,()->false))).isSameAs(marker);
                else assertThat(service.run(command(lease,policy,()->false))).isInstanceOf(RunStructuredPromptResult.Failed.class);
                assertThat(settled).hasValue(outcome==AdmissionOutcome.DEADLINE_EXCEEDED?1:0);assertThat(dispatch).hasValue(0);assertThat(transport.requests()).isEmpty();
            }
        }
    }
    @Test void failedDispatchTransactionEscapesProviderMappingWithNoPhysicalCall(){
        try(var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{},()->0L);
            var lease=request(coordinator,seconds(240))){
            var original=new IllegalStateException("fenced");var sends=new AtomicInteger();
            var transport=new RecordingModelTransport(call->{sends.incrementAndGet();return new ModelTransportResult.Succeeded("{}",new ModelTokenUsage(1L,1L,2L,0L));});
            var policy=new SharedPermitBudget(seconds(240),()->{throw original;},()->{});
            assertThatThrownBy(()->new StructuredPromptService(Optional.of(transport),coordinator,()->0L).run(command(lease,policy,()->false)))
                .isInstanceOfSatisfying(SharedPermitBudget.DispatchDenied.class,rejected->assertThat(rejected.rejection()).isSameAs(original));
            assertThat(sends).hasValue(0);
        }
    }
}
