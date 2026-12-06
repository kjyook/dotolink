package com.pinpop.extractionjob.application.service;

import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.*;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.placeresolution.application.port.in.SourcePipelineObserver.*;
import com.pinpop.placeresolution.application.port.in.SourcePipelineObserver.Stage;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ExtractionPipelineTimingTest {
    @Test void fourInterleavedAttemptsKeepTheirOwnOriginAndFirstPhysicalDispatch() throws Exception {
        var events=new CopyOnWriteArrayList<PipelineTiming>();var barrier=new CyclicBarrier(4);
        try(var executor=Executors.newFixedThreadPool(4)) {
            var futures=new ArrayList<Future<?>>();
            for(int i=0;i<4;i++) {
                final long origin=(i+1)*1_000_000_000L;
                futures.add(executor.submit(()->{
                    var clock=new AtomicLong(origin);var timing=timing(UUID.randomUUID(),UUID.randomUUID(),origin,clock,events);
                    clock.set(origin+2_000_000);timing.stage(Stage.DIRECT_START);barrier.await();
                    clock.set(origin+3_000_000);timing.stage(Stage.DIRECT_END);barrier.await();
                    clock.set(origin+5_000_000);timing.geminiRequestStarted(1);
                    clock.set(origin+9_000_000);timing.geminiRequestStarted(2);barrier.await();
                    clock.set(origin+10_000_000);timing.finish(()->false);
                    timing.geminiRequestStarted(1);timing.stage(Stage.APIFY_START);timing.finish(()->false);
                    return null;
                }));
            }
            for(var f:futures)f.get(10,TimeUnit.SECONDS);
        }
        assertThat(events).hasSize(24);
        var jobs=events.stream().map(PipelineTiming::jobId).distinct().toList();assertThat(jobs).hasSize(4);
        for(var job:jobs) {
            var own=events.stream().filter(e->e.jobId().equals(job)).toList();
            assertThat(own.stream().map(PipelineTiming::attemptId).distinct()).hasSize(1);
            var direct=own.stream().filter(e->e.stage()==TimingStage.DIRECT_END).findFirst().orElseThrow();
            assertThat(direct.durationMillis()).isEqualTo(1L);
            var dispatches=own.stream().filter(e->e.stage()==TimingStage.GEMINI_REQUEST_START).toList();
            assertThat(dispatches).extracting(PipelineTiming::geminiOrdinal).containsExactly(1,2);
            assertThat(dispatches).extracting(PipelineTiming::pipelineToGeminiMillis).containsExactly(5L,9L);
            var end=own.getLast();assertThat(end.stage()).isEqualTo(TimingStage.PRE_MODEL_END);
            assertThat(end.pipelineToGeminiMillis()).isEqualTo(5L);
            assertThat(end.geminiOrdinal()).isEqualTo(1);
            assertThat(end.disposition()).isEqualTo(TimingDisposition.DISPATCHED);
        }
    }
    @Test void cacheReuseAndKnownNoSendNeverInventAZeroMillisecondModelRequest() {
        for(var decision:List.of(CacheDecision.HIT,CacheDecision.COALESCED_REUSE)) {
            var events=new ArrayList<PipelineTiming>();var clock=new AtomicLong();
            var timing=timing(UUID.randomUUID(),UUID.randomUUID(),0,clock,events);
            timing.cacheDecision(CacheDecision.MISS);clock.set(2_000_000);timing.cacheDecision(decision);
            timing.finish(()->false);var end=events.getLast();
            assertThat(end.geminiDispatch()).isEqualTo(GeminiDispatch.NOT_STARTED);
            assertThat(end.pipelineToGeminiMillis()).isNull();assertThat(end.geminiOrdinal()).isNull();
            assertThat(end.cacheDecision()).isEqualTo(TimingCacheDecision.valueOf(decision.name()));
            assertThat(end.disposition()).isEqualTo(decision==CacheDecision.HIT?TimingDisposition.CACHE_HIT:TimingDisposition.COALESCED_REUSE);
        }
        for(var reason:List.of(Disposition.SOURCE_FAILED,Disposition.PRE_DISPATCH_REJECTED,Disposition.CANCELLED)) {
            var events=new ArrayList<PipelineTiming>();var timing=timing(UUID.randomUUID(),UUID.randomUUID(),0,new AtomicLong(),events);
            timing.noDispatch(reason);timing.finish(()->false);
            assertThat(events.getLast().geminiDispatch()).isEqualTo(GeminiDispatch.NOT_STARTED);
            assertThat(events.getLast().disposition()).isEqualTo(TimingDisposition.valueOf(reason.name()));
        }
        var unknown=new ArrayList<PipelineTiming>();timing(UUID.randomUUID(),UUID.randomUUID(),0,new AtomicLong(),unknown).finish(()->false);
        assertThat(unknown.getLast().geminiDispatch()).isEqualTo(GeminiDispatch.NOT_OBSERVED);
    }
    @Test void redeliveryUsesANewAttemptAndNeverResetsThePriorAttempt() {
        var job=UUID.randomUUID();var events=new ArrayList<PipelineTiming>();var clock=new AtomicLong();
        var first=timing(job,UUID.randomUUID(),0,clock,events);first.noDispatch(Disposition.SOURCE_FAILED);first.finish(()->false);
        var next=timing(job,UUID.randomUUID(),0,clock,events);next.cacheDecision(CacheDecision.HIT);next.finish(()->false);
        assertThat(events.stream().map(PipelineTiming::attemptId).distinct()).hasSize(2);
        assertThat(events.stream().filter(e->e.stage()==TimingStage.PRE_MODEL_END)).extracting(PipelineTiming::disposition).containsExactly(TimingDisposition.SOURCE_FAILED,TimingDisposition.CACHE_HIT);
    }
    @Test void duplicateCallbacksAreBoundedAndTerminalSummaryKeepsItsReservedEvent() {
        var events=new ArrayList<PipelineTiming>();var timing=timing(UUID.randomUUID(),UUID.randomUUID(),0,new AtomicLong(),events);
        for(int i=0;i<100;i++) {
            for(var stage:Stage.values())timing.stage(stage);
            for(var cache:CacheDecision.values())timing.cacheDecision(cache);
            timing.geminiRequestStarted(1);timing.geminiRequestStarted(2);timing.geminiRequestStarted(3);
        }
        timing.finish(()->false);assertThat(events).hasSizeLessThanOrEqualTo(16);
        assertThat(events.stream().filter(e->e.stage()==TimingStage.PRE_MODEL_END)).hasSize(1);
        assertThat(events.stream().filter(e->e.stage()==TimingStage.GEMINI_REQUEST_START)).hasSize(2);
    }
    @Test void clockFailureIsUnavailableAndLargeIntervalsAreSaturated() {
        var events=new ArrayList<PipelineTiming>();var clock=new AtomicLong();
        var timing=timing(UUID.randomUUID(),UUID.randomUUID(),0,clock,events);
        clock.set(Long.MAX_VALUE);timing.stage(Stage.DIRECT_START);
        assertThat(events.getLast().elapsedFromPipelineMillis()).isEqualTo(PipelineTiming.MAX_MILLIS);
        assertThat(events.getLast().saturated()).isTrue();
        clock.set(-1);timing.stage(Stage.DIRECT_END);assertThat(events.getLast().elapsedFromPipelineMillis()).isNull();assertThat(events.getLast().durationMillis()).isNull();
        var unavailable=new ExtractionPipelineTiming(UUID.randomUUID(),UUID.randomUUID(),ExtractionResultProfile.NAVER_V1,0,sink(events),()->{throw new IllegalStateException("private-sentinel");});
        unavailable.geminiRequestStarted(1);unavailable.finish(()->{throw new IllegalStateException();});
        var end=events.getLast();assertThat(end.geminiDispatch()).isEqualTo(GeminiDispatch.DISPATCHED);
        assertThat(end.pipelineToGeminiMillis()).isNull();assertThat(end.elapsedFromPipelineMillis()).isNull();
    }
    @Test void brokenSinkCannotPreventCloseOrReplayAnObservation() {
        var calls=new AtomicInteger();var sink=new ExtractionJobObservation(){
            public void record(ExtractionJobObservation.Stage s,ExtractionResultProfile p,Outcome o,long n) { }
            public void pipelineTiming(PipelineTiming event){calls.incrementAndGet();throw new IllegalStateException("private-sentinel");}
        };
        var timing=new ExtractionPipelineTiming(UUID.randomUUID(),UUID.randomUUID(),ExtractionResultProfile.NAVER_V1,0,sink,()->1_000_000);
        assertThatCode(()->{timing.geminiRequestStarted(1);timing.finish(()->false);timing.finish(()->true);timing.geminiRequestStarted(2);}).doesNotThrowAnyException();
        assertThat(calls).hasValue(3);
    }
    private static ExtractionPipelineTiming timing(UUID job,UUID attempt,long origin,AtomicLong clock,List<PipelineTiming> events) {
        return new ExtractionPipelineTiming(job,attempt,ExtractionResultProfile.NAVER_V1,origin,sink(events),clock::get);
    }
    private static ExtractionJobObservation sink(List<PipelineTiming> events) {return new ExtractionJobObservation(){
        public void record(ExtractionJobObservation.Stage stage,ExtractionResultProfile profile,Outcome outcome,long elapsed) { }
        public void pipelineTiming(PipelineTiming event){events.add(event);}
    };}
}
